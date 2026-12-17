(ns scale-ownership.c3
  "In-process counterexample models for C3: swapping mutable maps for a database or broker
  requires atomic capacity+seen commits and takeover fencing."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.dispatch-state :as ds]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as sdata])
  (:import [java.io ByteArrayInputStream]
           [java.time LocalDate]))

(set! *warn-on-reflection* true)

(def ^:private mapper (json/object-mapper {:decode-key-fn true}))

(defn- post-json [handler uri body]
  (let [bs (.getBytes (json/write-value-as-string body) "UTF-8")
        r  (handler {:request-method :post :uri uri
                     :headers {"content-type" "application/json"}
                     :body (ByteArrayInputStream. bs)})
        b  (json/read-value (:body r) mapper)]
    [(:status r) (or (:status b) (:error b))]))

(defn -main [& _]
  (let [rules (sdata/load-rules "../data")]
    ;; 3a: Injected write failure between record-weight! and remember-first! on real dispatch-order!.
    (let [cap    (ds/make-capacity-book)
          real-s (ds/make-seen-orders)
          fail?  (atom true)
          flaky  (reify ds/SeenOrders
                   (lookup-first [_ id] (ds/lookup-first real-s id))
                   (remember-first! [_ id res]
                     (if @fail?
                       (do (reset! fail? false)
                           (throw (ex-info "Simulated crash after record-weight!" {:id id})))
                       (ds/remember-first! real-s id res))))
          st     (dispatch/make-stream-state rules cap flaky)
          order  (norm/parse-order {:order_id "crash-1" :created_at "2025-06-30" :weight_g 10000
                                    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                                    :to   {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
          err    (try (dispatch/dispatch-order! rules st order) nil (catch Exception e (ex-message e)))
          retry  (dispatch/dispatch-order! rules st order)]
      (println "C3-STORAGE-FAULT"
               (pr-str {:first-error err
                        :retry-duplicate? (:duplicate retry)
                        :booked-g (ds/used-weight cap :motorbike "bình dương" (LocalDate/parse "2025-06-30"))
                        :expected-g 10000})))

    ;; 3b: Unfenced takeover across two real HTTP handlers with stale vs new assignment tables,
    ;; paired with an in-process monotonic fencing-epoch store model.
    (let [mk-table (fn [owner]
                     {:replicas ["r1" "r2"]
                      :hubs (mapv (fn [[v h]] {:vehicle v :hub h :replica (if (= h "hồ chí minh") owner "r2")})
                                  (http/registry-hub-keys rules))})
          stale-r1 (http/make-handler rules {:clock-fn (constantly 1000) :assignment (mk-table "r1") :replica-id "r1"})
          new-r2   (http/make-handler rules {:clock-fn (constantly 1000) :assignment (mk-table "r2") :replica-id "r2"})
          slot     {:vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-06-01"}
          req-g    60000
          h1       (post-json stale-r1 "/holds" (assoc slot :hold_id "a" :weight_g req-g))
          h2       (post-json new-r2   "/holds" (assoc slot :hold_id "b" :weight_g req-g))
          b1       (post-json stale-r1 "/holds/book" (assoc slot :hold_id "a"))
          b2       (post-json new-r2   "/holds/book" (assoc slot :hold_id "b"))
          ack-g    (reduce + (map (fn [b w] (if (= [200 "booked"] b) w 0)) [b1 b2] [req-g req-g]))
          cap-g    (pricing/daily-capacity-g rules :vehicle/motorbike "hồ chí minh" (LocalDate/parse "2025-06-01"))]
      (println "C3-UNFENCED-TAKEOVER"
               (pr-str {:holds [h1 h2] :books [b1 b2] :acknowledged-g ack-g :hub-cap-g cap-g})))

    (let [store  (atom {:epoch 1 :used-g 0 :cap-g 60000})
          write! (fn [writer-epoch delta-g]
                   (let [res (atom nil)]
                     (swap! store
                            (fn [{:keys [epoch used-g cap-g] :as s}]
                              (cond
                                (< (long writer-epoch) (long epoch)) (do (reset! res :rejected-stale-epoch) s)
                                (> (+ (long used-g) (long delta-g)) (long cap-g)) (do (reset! res :rejected-no-capacity) s)
                                :else (do (reset! res :committed)
                                          (-> s
                                              (assoc :epoch (max (long epoch) (long writer-epoch)))
                                              (update :used-g + delta-g))))))
                     @res))
          r-new   (write! 3 40000)
          ;; 10,000 g would fit in the remaining 20,000 g cap, so rejection isolates the monotonic epoch fence.
          r-stale (write! 2 10000)]
      (println "C3-FENCED-EPOCH-MODEL"
               (pr-str {:new-owner r-new :older-owner r-stale
                        :stored-epoch (:epoch @store) :final-used-g (:used-g @store) :cap-g 60000}))))
  (shutdown-agents))
