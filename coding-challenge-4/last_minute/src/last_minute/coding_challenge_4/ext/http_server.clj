(ns last-minute.coding-challenge-4.ext.http-server
  "Post-baseline loopback JDK HttpServer adapter for volatile capacity holds and stateless
  quote previews, with a concurrent last-room demo and sequential preview-per-hold/book timings.
  Uses the project JSON and data-loading libraries; never touches ./run.sh stdin/stdout."
  (:require [clojure.string :as str]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [com.sun.net.httpserver HttpExchange HttpHandler HttpServer]
           [java.net InetSocketAddress URI URLDecoder]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.charset StandardCharsets]
           [java.util.concurrent ConcurrentHashMap CountDownLatch Executors]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))
(def ^:private write-mapper (jsonista/object-mapper {:encode-key-fn name}))

(defn- send-json! [^HttpExchange ex ^long status body-map]
  (let [^bytes payload (.getBytes ^String (jsonista/write-value-as-string body-map write-mapper)
                                  StandardCharsets/UTF_8)]
    (.set (.getResponseHeaders ex) "Content-Type" "application/json; charset=utf-8")
    (.sendResponseHeaders ex status (long (alength payload)))
    (with-open [os (.getResponseBody ex)]
      (.write os payload))))

(defn- read-body-json [^HttpExchange ex]
  (with-open [is (.getRequestBody ex)]
    (let [s (slurp is :encoding "UTF-8")]
      (if (str/blank? s) {} (jsonista/read-value s read-mapper)))))

(defn- parse-query [^String q]
  (if (str/blank? q)
    {}
    (into {}
          (keep (fn [pair]
                  (let [[k v] (str/split pair #"=" 2)]
                    (when k
                      (let [^String s (or v "")]
                        [(keyword k) (URLDecoder/decode s StandardCharsets/UTF_8)]))))
                (str/split q #"&")))))

(defn- hub-atom [^ConcurrentHashMap hub-atoms hub-key]
  (or (.get hub-atoms hub-key)
      (let [fresh (atom (hold/empty-hub-state))]
        (or (.putIfAbsent hub-atoms hub-key fresh) fresh))))

(defn- parse-vehicle [s]
  (get domain/wire->vehicle s))

(defn- hub-capacity-g ^long [rules vehicle norm-hub ^String day-str]
  (pricing/daily-capacity-g rules vehicle norm-hub (temporal/parse-date day-str)))

(defn- swap-command!
  "Applies a pure hold command inside swap! and returns its result map.
  Uses a request-private atom so swap! retries safely overwrite only the local result;
  never add I/O or shared side effects inside a swap! callback."
  [hub-a policy cap-g cmd]
  (let [res-atom (atom nil)]
    (swap! hub-a (fn [st]
                   (let [[next-st r] (hold/apply-command st policy cap-g cmd)]
                     (reset! res-atom r)
                     next-st)))
    @res-atom))

(defn start-server!
  "Starts a loopback HttpServer using `rules`, `port` (0 for ephemeral), and `policy`,
  returning {:server HttpServer :port int :hub-atoms ConcurrentHashMap}.
  Keeps volatile in-memory state per [vehicle hub]; does not persist acknowledgements or
  authenticate accounts. Trusted-demo scope: requires well-formed requests with caller-supplied
  epoch seconds, does not enforce HTTP methods, and quote previews do not inspect holds."
  [rules {:keys [port policy] :or {port 0 policy hold/default-policy}}]
  (let [hub-atoms (ConcurrentHashMap.)
        route-resolver (routes/make-route-resolver (:adjacency rules))
        server (HttpServer/create (InetSocketAddress. "127.0.0.1" (int port)) 256)]
    (.setExecutor server (Executors/newVirtualThreadPerTaskExecutor))

    (.createContext
     server "/holds"
     (reify HttpHandler
       (handle [_ ex]
         (let [path (.getPath (.getRequestURI ex))
               body (read-body-json ex)
               vehicle (parse-vehicle (:vehicle body))]
           (if (nil? vehicle)
             (send-json! ex 400 {:error "invalid_vehicle" :expected ["motorbike" "truck"]})
             (let [norm-hub (norm/normalize-name (:hub body))
                   day (:day body)
                   now-s (long (:now_epoch_s body))
                   cap-g (hub-capacity-g rules vehicle norm-hub day)
                   a (hub-atom hub-atoms [vehicle norm-hub])]
               (cond
                 (= path "/holds")
                 (if-let [wg (norm/parse-pos-whole (:weight_g body))]
                   (let [r (swap-command! a policy cap-g
                                          {:op :request-hold
                                           :hold-id (:hold_id body)
                                           :account-id (or (:account_id body) "anon")
                                           :day day
                                           :weight-g wg
                                           :now-epoch-s now-s})]
                     (if (= :held (:status r))
                       (send-json! ex 201 {:status "held" :hold_id (:hold-id r) :expires_at (:expires-at r)})
                       (send-json! ex 409 {:status (name (:status r)) :hold_id (:hold-id r)})))
                   (send-json! ex 400 {:error "invalid_weight_g" :message "weight_g must be a positive whole number"}))

                 (= path "/holds/book")
                 (let [r (swap-command! a policy cap-g
                                        {:op :book-hold :hold-id (:hold_id body) :now-epoch-s now-s})]
                   (if (= :booked (:status r))
                     (send-json! ex 200 {:status "booked" :hold_id (:hold-id r)})
                     (send-json! ex 409 {:status (name (:status r)) :hold_id (:hold-id r)})))

                 (= path "/holds/release")
                 (let [r (swap-command! a policy cap-g
                                        {:op :release-hold :hold-id (:hold_id body) :now-epoch-s now-s})]
                   (send-json! ex 200 {:status (name (:status r)) :hold_id (:hold-id r)}))

                 :else
                 (send-json! ex 404 {:error "not_found"}))))))))

    (.createContext
     server "/hub-state"
     (reify HttpHandler
       (handle [_ ex]
         (let [q (parse-query (.getRawQuery (.getRequestURI ex)))
               vehicle (parse-vehicle (:vehicle q))]
           (if (nil? vehicle)
             (send-json! ex 400 {:error "invalid_vehicle" :expected ["motorbike" "truck"]})
             (let [norm-hub (norm/normalize-name (:hub q))
                   day (:day q)
                   now-s (parse-long (:now_epoch_s q))
                   cap-g (hub-capacity-g rules vehicle norm-hub day)
                   eff-cap-g (hold/effective-cap-g policy cap-g)
                   st @(hub-atom hub-atoms [vehicle norm-hub])
                   conf (hold/confirmed-weight-g st day)
                   held (hold/active-held-weight-g st day now-s)]
               (send-json! ex 200 {:hub norm-hub
                                   :day day
                                   :capacity_g cap-g
                                   :effective_capacity_g eff-cap-g
                                   :confirmed_g conf
                                   :active_held_g held
                                   :remaining_g (- eff-cap-g conf held)})))))))

    ;; Stateless price preview: uses baseline evaluate-order with shared route-resolver.
    ;; Does not inspect hold state or return pickup/promised dates.
    (.createContext
     server "/quote-preview"
     (reify HttpHandler
       (handle [_ ex]
         (let [body (read-body-json ex)
               order (norm/parse-order body)
               eval-res (pricing/evaluate-order rules order route-resolver)]
           (if (= :rejected (:status eval-res))
             (send-json! ex 200 {:status "rejected"
                                 :order_id (:order-id order)
                                 :reason (get domain/reason->wire (:reason eval-res))})
             (send-json! ex 200 {:status "preview"
                                 :order_id (:order-id order)
                                 :lane (get domain/lane->wire (:lane eval-res))
                                 :total (:vnd (:total eval-res))}))))))

    (.start server)
    {:server server
     :port (.getPort (.getAddress server))
     :hub-atoms hub-atoms}))

(defn stop-server!
  "Stops `server` immediately (delay 0) for the handle returned by start-server!."
  [{:keys [^HttpServer server]}]
  (.stop server 0))

(defn- post-json [^HttpClient client ^String url m]
  (let [req (-> (HttpRequest/newBuilder (URI/create url))
                (.header "Content-Type" "application/json")
                (.POST (HttpRequest$BodyPublishers/ofString (jsonista/write-value-as-string m write-mapper)))
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body (jsonista/read-value (.body resp) read-mapper)}))

(defn- get-json [^HttpClient client ^String url]
  (let [req (-> (HttpRequest/newBuilder (URI/create url))
                (.GET)
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body (jsonista/read-value (.body resp) read-mapper)}))

(defn run-demo!
  "Loads `rules` from `data-dir`, runs a 16-shop concurrent last-room race and sequential
  stateless preview-per-hold/book timings, prints results, and stops the server in finally.
  Ratios count previews per two-write hold+book pair; does not assert read freshness."
  [data-dir]
  (let [rules (data/load-rules data-dir)
        srv (start-server! rules {:port 0})
        base-url (str "http://127.0.0.1:" (:port srv))
        client (HttpClient/newHttpClient)
        t0 1751241600]
    (try
      (println (str "=== Capacity-hold HTTP demo (ephemeral port " (:port srv)
                    ", Java " (System/getProperty "java.version") " virtual threads) ==="))
      ;; 1. Last-room race (16 concurrent shops -> 1 winner, 15 conflicts, 0 oversell)
      (let [latch (CountDownLatch. 1)
            futs (mapv (fn [i]
                         (future
                           (.await latch)
                           (post-json client (str base-url "/holds")
                                      {:hold_id (str "demo-race-" i)
                                       :account_id (str "shop-" i)
                                       :vehicle "motorbike"
                                       :hub "Bình Dương"
                                       :day "2025-06-30"
                                       :weight_g 20000
                                       :now_epoch_s t0})))
                       (range 16))
            _ (.countDown latch)
            results (mapv deref futs)
            winners (count (filter #(= 201 (:status %)) results))
            conflicts (count (filter #(= 409 (:status %)) results))
            st (:body (get-json client (str base-url "/hub-state?vehicle=motorbike&hub=B%C3%ACnh%20D%C6%B0%C6%A1ng&day=2025-06-30&now_epoch_s=" t0)))]
        (println (format "1. Last-room race (16 concurrent 20 kg holds on 20 kg hub): %d winner (201), %d conflicts (409), remaining_g=%d"
                         winners conflicts (:remaining_g st))))

      ;; 2. Sequential stateless previews per hold+book pair (1:1, 10:1, 100:1)
      (println "2. Sequential workload timing (stateless previews per hold+book pair; each pair is 2 writes):")
      (doseq [ratio [1 10 100]]
        (let [pairs 20
              reads (* pairs ratio)
              sample-preview {:order_id "prev-1" :created_at "2025-06-30" :weight_g 1500
                              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                              :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}}
              ok-writes (atom 0)
              t-start (System/nanoTime)
              _ (dotimes [w pairs]
                  (let [hid (str "rw-" ratio "-" w)
                        h-res (post-json client (str base-url "/holds")
                                         {:hold_id hid :account_id (str "acct-" (mod w 5))
                                          :vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-07-01"
                                          :weight_g 1000 :now_epoch_s (+ t0 w)})
                        b-res (post-json client (str base-url "/holds/book")
                                         {:hold_id hid :vehicle "motorbike" :hub "Hồ Chí Minh"
                                          :day "2025-07-01" :now_epoch_s (+ t0 w 1)})]
                    (when (= 201 (:status h-res)) (swap! ok-writes inc))
                    (when (= 200 (:status b-res)) (swap! ok-writes inc))
                    (dotimes [_ ratio]
                      (post-json client (str base-url "/quote-preview") sample-preview))))
              elapsed-ms (/ (- (System/nanoTime) t-start) 1e6)
              total-reqs (+ (* 2 pairs) reads)]
          (println (format "   %3d previews/pair -> %4d total requests (%d/%d ok writes, %4d previews) in %.1f ms (%.0f req/s)"
                           ratio total-reqs @ok-writes (* 2 pairs) reads elapsed-ms (/ total-reqs (/ elapsed-ms 1000.0))))))
      (println "=== Demo complete ===")
      (finally
        (stop-server! srv)))))

(defn -main
  "Runs `demo` (optional `arg1` data-dir, shuts down agent pools) or `serve` (optional
  `arg1` port default 8080, `arg2` data-dir default ../data, blocks). Exits 2 on other modes."
  [& [mode arg1 arg2]]
  (case mode
    "demo" (do (run-demo! (or arg1 "../data"))
               (shutdown-agents))
    "serve" (let [port (parse-long (or arg1 "8080"))
                  data-dir (or arg2 "../data")
                  rules (data/load-rules data-dir)
                  srv (start-server! rules {:port port})]
              (println (str "Capacity-hold HTTP server listening on http://127.0.0.1:" (:port srv)))
              @(promise))
    (do
      (binding [*out* *err*]
        (println "Usage: clojure -M -m last-minute.coding-challenge-4.ext.http-server [demo [data-dir] | serve [port] [data-dir]]"))
      (System/exit 2))))
