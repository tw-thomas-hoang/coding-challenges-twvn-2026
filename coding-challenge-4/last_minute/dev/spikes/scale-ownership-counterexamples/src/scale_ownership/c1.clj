(ns scale-ownership.c1
  "Counterexample probes for C1: immutability alone does not prevent lost updates or
  preserve arrival order across concurrent callers."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.dispatch-state :as ds]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as sdata])
  (:import [java.io ByteArrayInputStream]
           [java.time LocalDate]
           [java.util.concurrent CountDownLatch Executors Future TimeUnit]))

(set! *warn-on-reflection* true)

(def ^:private mapper (json/object-mapper {:decode-key-fn true}))
(def ^:private slot {:vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-06-01" :weight_g 60000})

(defn- await! [^CountDownLatch latch]
  (when-not (.await latch 5 TimeUnit/SECONDS)
    (throw (ex-info "Probe barrier timed out" {}))))

(defn- post-hold [handler id]
  (let [bs (.getBytes (json/write-value-as-string (assoc slot :hold_id id :account_id id)) "UTF-8")
        r  (handler {:request-method :post :uri "/holds"
                     :headers {"content-type" "application/json"}
                     :body (ByteArrayInputStream. bs)})
        b  (json/read-value (:body r) mapper)]
    [(:status r) (:status b)]))

(defn -main [& _]
  (let [rules (sdata/load-rules "../data")
        base  {:created_at "2025-06-30" :weight_g 1000
               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
               :to   {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}}
        day   (LocalDate/parse "2025-06-30")
        ;; 1a: Judged baseline uses mutable HashMapCapacityBook (not immutable).
        losses (atom 0)]
    (dotimes [_ 20]
      (let [st     (dispatch/make-stream-state rules)
            pool   (Executors/newFixedThreadPool 4)
            latch  (CountDownLatch. 1)
            futs   (mapv (fn [i]
                           (.submit pool ^Callable
                                    (fn []
                                      (await! latch)
                                      (dispatch/dispatch-order!
                                       rules st (norm/parse-order (assoc base :order_id (str "o-" i)))))))
                         (range 20))
            failed (atom false)]
        (.countDown latch)
        (try
          (doseq [^Future f futs]
            (try (.get f)
                 (catch Exception _ (reset! failed true))))
          (finally (.shutdown pool)))
        (when (or @failed (not= 20000 (ds/used-weight (:capacity-book st) :motorbike "bình dương" day)))
          (swap! losses inc))))
    (println "C1-MUTABLE-HASHMAP" (pr-str {:trials 20 :trials-with-lost-update-or-error @losses}))

    ;; 1b: 100% immutable hub map published with reset! (no CAS) -> lost update.
    (let [a    (atom (hold/empty-hub-state))
          old  @a
          both (CountDownLatch. 2)
          cmd  (fn [id] {:op :request-hold :hold-id id :account-id id
                         :day "2025-06-01" :weight-g 60000 :now-epoch-s 1000})
          ans  (mapv deref
                     (mapv (fn [id]
                             (future
                               (let [[nst res] (hold/apply-command @a hold/default-policy 60000 (cmd id))]
                                 (.countDown both) (await! both)
                                 (reset! a nst)
                                 (:status res))))
                           ["A" "B"]))]
      (println "C1-IMMUTABLE-RESET"
               (pr-str {:answers ans
                        :acknowledged-g (* 60000 (count (filter #{:held} ans)))
                        :stored-active-g (hold/active-held-weight-g @a "2025-06-01" 1000)
                        :old-snapshot-holds (count (:holds old))
                        :new-deref-holds (count (:holds @a))})))

    ;; 1c: Real HTTP handler (swap!) prevents oversell, yet does not enforce external intake order.
    (let [h     (http/make-handler rules {:clock-fn (constantly 1000)})
          start (CountDownLatch. 1)
          futs  (mapv (fn [id] (future (await! start) (post-hold h id))) ["A" "B"])]
      (.countDown start)
      (println "C1-REAL-HANDLER-SWAP" (pr-str {:answers (frequencies (mapv deref futs))})))
    (let [h         (http/make-handler rules {:clock-fn (constantly 1000)})
          arrived-a (CountDownLatch. 1)
          b-done    (CountDownLatch. 1)
          fa        (future (.countDown arrived-a) (await! b-done) (post-hold h "A"))
          fb        (future (await! arrived-a) (let [r (post-hold h "B")] (.countDown b-done) r))]
      (println "C1-CONTROLLED-ORDER"
               (pr-str {:intake-order ["A" "B"] :answers-in-intake-order [@fa @fb]}))))
  (shutdown-agents))
