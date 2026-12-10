(ns last-minute.coding-challenge-4.ext.http-ring
  "Prototype Ring handler for the capacity-hold demo: reitit routes, Muuntaja (Jsonista) JSON,
  malli request coercion. Server-agnostic; run it on Jetty or http-kit via the adapter namespaces.
  Same hold semantics as ext.http-server; only the HTTP adapter differs."
  (:require [muuntaja.core :as m]
            [reitit.coercion :as coercion]
            [reitit.coercion.malli :as rcm]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as rrc]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream InputStream]
           [java.util.concurrent ConcurrentHashMap]))

(set! *warn-on-reflection* true)

(def max-body-bytes
  "Request bodies above this size get 413; the demo's largest real body is under 1 KiB."
  (* 64 1024))

(def ^:private muuntaja-instance
  (m/create (assoc-in m/default-options [:formats "application/json" :decoder-opts]
                      {:decode-key-fn true :bigdecimals true})))

(defn- json-error [status error extra]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"}
   :body (slurp (m/encode muuntaja-instance "application/json" (merge {:error error} extra)))})

(defn- wrap-max-body
  "Buffers at most `max-body-bytes` of the request body; answers 413 beyond that."
  [handler]
  (fn [{:keys [^InputStream body] :as req}]
    (if (nil? body)
      (handler req)
      (let [buf (byte-array 8192)
            out (ByteArrayOutputStream.)
            too-large? (loop []
                         (let [n (.read body buf)]
                           (cond (neg? n) false
                                 (> (+ (.size out) n) (long max-body-bytes)) true
                                 :else (do (.write out buf 0 n) (recur)))))]
        (if too-large?
          (json-error 413 "payload_too_large" {:max_bytes max-body-bytes})
          (handler (assoc req :body (ByteArrayInputStream. (.toByteArray out)))))))))

(def ^:private exception-middleware
  (exception/create-exception-middleware
   {:muuntaja/decode (fn [_ _] (json-error 400 "malformed_json" {}))
    ::coercion/request-coercion
    (fn [e _]
      (json-error 400 "invalid_request"
                  {:fields (-> e ex-data coercion/encode-error :humanized)}))
    ::exception/default (fn [_ _] (json-error 500 "internal_error" {}))}))

(def ^:private day-schema [:re #"^\d{4}-\d{2}-\d{2}$"])

(def ^:private hold-body
  [:map
   [:hold_id :string]
   [:vehicle :string]
   [:hub :string]
   [:day day-schema]
   [:now_epoch_s :int]
   [:account_id {:optional true} :string]
   [:weight_g {:optional true} any?]])

(defn- hub-atom [^ConcurrentHashMap hub-atoms hub-key]
  (or (.get hub-atoms hub-key)
      (let [fresh (atom (hold/empty-hub-state))]
        (or (.putIfAbsent hub-atoms hub-key fresh) fresh))))

(defn- swap-command!
  "Applies a pure hold command inside swap! via a request-private result atom."
  [hub-a policy cap-g cmd]
  (let [res-atom (atom nil)]
    (swap! hub-a (fn [st]
                   (let [[next-st r] (hold/apply-command st policy cap-g cmd)]
                     (reset! res-atom r)
                     next-st)))
    @res-atom))

(def ^:private invalid-vehicle
  {:status 400 :body {:error "invalid_vehicle" :expected ["motorbike" "truck"]}})

(defn- with-hub
  "Resolves vehicle, normalized hub, capacity and the hub atom, then calls `f`."
  [rules hub-atoms {:keys [vehicle hub day]} f]
  (if-let [v (get domain/wire->vehicle vehicle)]
    (let [norm-hub (norm/normalize-name hub)
          cap-g (pricing/daily-capacity-g rules v norm-hub (temporal/parse-date day))]
      (f norm-hub cap-g (hub-atom hub-atoms [v norm-hub])))
    invalid-vehicle))

(defn make-handler
  "Returns a Ring handler over `rules` with volatile per-[vehicle hub] hold state."
  [rules {:keys [policy] :or {policy hold/default-policy}}]
  (let [hub-atoms (ConcurrentHashMap.)
        route-resolver (routes/make-route-resolver (:adjacency rules))
        command (fn [{:keys [hold_id now_epoch_s] :as b} op ok-status ok-code]
                  (with-hub rules hub-atoms b
                    (fn [_ cap-g a]
                      (let [r (swap-command! a policy cap-g {:op op :hold-id hold_id :now-epoch-s now_epoch_s})]
                        {:status (if (= ok-status (:status r)) 200 ok-code)
                         :body {:status (name (:status r)) :hold_id (:hold-id r)}}))))]
    (ring/ring-handler
     (ring/router
      [["/holds"
        {:post {:parameters {:body hold-body}
                :handler
                (fn [{{b :body} :parameters}]
                  (with-hub rules hub-atoms b
                    (fn [_ cap-g a]
                      (if-let [wg (norm/parse-pos-whole (:weight_g b))]
                        (let [r (swap-command! a policy cap-g
                                               {:op :request-hold :hold-id (:hold_id b)
                                                :account-id (or (:account_id b) "anon")
                                                :day (:day b) :weight-g wg :now-epoch-s (:now_epoch_s b)})]
                          (if (= :held (:status r))
                            {:status 201 :body {:status "held" :hold_id (:hold-id r) :expires_at (:expires-at r)}}
                            {:status 409 :body {:status (name (:status r)) :hold_id (:hold-id r)}}))
                        {:status 400 :body {:error "invalid_weight_g"
                                            :message "weight_g must be a positive whole number"}}))))}}]
       ["/holds/book"
        {:post {:parameters {:body hold-body}
                :handler (fn [req] (command (-> req :parameters :body) :book-hold :booked 409))}}]
       ["/holds/release"
        {:post {:parameters {:body hold-body}
                :handler (fn [req] (command (-> req :parameters :body) :release-hold :released 200))}}]
       ["/hub-state"
        {:get {:parameters {:query [:map [:vehicle :string] [:hub :string] [:day day-schema]
                                    [:now_epoch_s :int]]}
               :handler
               (fn [{{q :query} :parameters}]
                 (with-hub rules hub-atoms q
                   (fn [norm-hub cap-g a]
                     (let [eff (hold/effective-cap-g policy cap-g)
                           st @a
                           conf (hold/confirmed-weight-g st (:day q))
                           held (hold/active-held-weight-g st (:day q) (:now_epoch_s q))]
                       {:status 200
                        :body {:hub norm-hub :day (:day q) :capacity_g cap-g :effective_capacity_g eff
                               :confirmed_g conf :active_held_g held :remaining_g (- eff conf held)}}))))}}]
       ["/quote-preview"
        {:post {:parameters {:body [:map [:order_id :string] [:created_at day-schema]]}
                :handler
                (fn [{raw :body-params}]
                  (let [order (norm/parse-order raw)
                        r (pricing/evaluate-order rules order route-resolver)]
                    {:status 200
                     :body (if (= :rejected (:status r))
                             {:status "rejected" :order_id (:order-id order)
                              :reason (get domain/reason->wire (:reason r))}
                             {:status "preview" :order_id (:order-id order)
                              :lane (get domain/lane->wire (:lane r)) :total (:vnd (:total r))})}))}}]]
      {:data {:coercion rcm/coercion
              :muuntaja muuntaja-instance
              :middleware [parameters/parameters-middleware
                           muuntaja/format-negotiate-middleware
                           muuntaja/format-response-middleware
                           exception-middleware
                           muuntaja/format-request-middleware
                           rrc/coerce-request-middleware]}})
     (ring/create-default-handler
      {:not-found (constantly (json-error 404 "not_found" {}))
       :method-not-allowed (constantly (json-error 405 "method_not_allowed" {}))
       :not-acceptable (constantly (json-error 406 "not_acceptable" {}))})
     {:middleware [wrap-max-body]})))
