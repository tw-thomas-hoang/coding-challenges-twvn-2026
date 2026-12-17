(ns scale-ownership.c2
  "Counterexample probes for C2: hub-first partitioning breaks duplicate replay, pre-merger
  province partitioning overbooks merged hubs, and uncoordinated HTTP replicas overbook."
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

(defn- make-order [id addr day weight-g]
  (norm/parse-order {:order_id id :created_at day :weight_g weight-g :from addr :to addr}))

(defn- post-hold [handler body]
  (let [bs (.getBytes (json/write-value-as-string body) "UTF-8")
        r  (handler {:request-method :post :uri "/holds"
                     :headers {"content-type" "application/json"}
                     :body (ByteArrayInputStream. bs)})
        b  (json/read-value (:body r) mapper)]
    [(:status r) (or (:status b) (:error b))]))

(defn -main [& _]
  (let [rules (sdata/load-rules "../data")
        bd    {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
        hn    {:ward "Hàng Bạc" :district "Hoàn Kiếm" :province "Hà Nội"}
        hcm   {:ward "Sài Gòn" :province "Hồ Chí Minh"}
        d0630 (LocalDate/parse "2025-06-30")
        d0701 (LocalDate/parse "2025-07-01")]
    ;; 2a: Hub-keyed partition fails to deduplicate a changed-hub retry.
    (let [p-bd (dispatch/make-stream-state rules)
          p-hn (dispatch/make-stream-state rules)
          q1   (dispatch/dispatch-order! rules p-bd (make-order "dup-1" bd "2025-06-30" 15000))
          q2   (dispatch/dispatch-order! rules p-hn (make-order "dup-1" hn "2025-06-30" 15000))
          sw   (dispatch/make-stream-state rules)
          sq1  (dispatch/dispatch-order! rules sw (make-order "dup-1" bd "2025-06-30" 15000))
          sq2  (dispatch/dispatch-order! rules sw (make-order "dup-1" hn "2025-06-30" 15000))]
      (println "C2-HUB-DUP"
               (pr-str {:hub-partition {:dups [(:duplicate q1) (:duplicate q2)]
                                        :statuses [(:status q1) (:status q2)]
                                        :booked-bd-hn [(ds/used-weight (:capacity-book p-bd) :motorbike "bình dương" d0630)
                                                       (ds/used-weight (:capacity-book p-hn) :motorbike "hà nội" d0630)]}
                        :single-writer {:dups [(:duplicate sq1) (:duplicate sq2)]
                                        :exact-replay? (= sq2 (assoc sq1 :duplicate true))
                                        :booked-hn (ds/used-weight (:capacity-book sw) :motorbike "hà nội" d0630)}})))

    ;; 2b: Pre-merger province partition overbooks HCMC 2025-07-01 (80,000 g cap).
    (let [m-bd  (dispatch/make-stream-state rules)
          m-hcm (dispatch/make-stream-state rules)
          _     (dispatch/dispatch-order! rules m-bd (make-order "bd-1" bd "2025-06-30" 15000))
          mbd2  (dispatch/dispatch-order! rules m-bd (make-order "bd-2" bd "2025-06-30" 15000))
          mhcm1 (dispatch/dispatch-order! rules m-hcm (make-order "hcmc-1" hcm "2025-07-01" 80000))
          sw    (dispatch/make-stream-state rules)
          _     (dispatch/dispatch-order! rules sw (make-order "bd-1" bd "2025-06-30" 15000))
          sbd2  (dispatch/dispatch-order! rules sw (make-order "bd-2" bd "2025-06-30" 15000))
          shcm1 (dispatch/dispatch-order! rules sw (make-order "hcmc-1" hcm "2025-07-01" 80000))]
      (println "C2-MERGER-SPLIT"
               (pr-str {:split-pickups [(:pickup_date mbd2) (:pickup_date mhcm1)]
                        :split-hcm-07-01-g (+ (ds/used-weight (:capacity-book m-bd) :motorbike "hồ chí minh" d0701)
                                              (ds/used-weight (:capacity-book m-hcm) :motorbike "hồ chí minh" d0701))
                        :hcm-07-01-cap-g (pricing/daily-capacity-g rules :vehicle/motorbike "hồ chí minh" d0701)
                        :single-writer-pickups [(:pickup_date sbd2) (:pickup_date shcm1)]})))

    ;; 2c: Two real HTTP handlers without ownership table vs with validated assignment table.
    (let [slot    {:vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-06-01" :weight_g 60000}
          r1-free (http/make-handler rules {:clock-fn (constantly 1000)})
          r2-free (http/make-handler rules {:clock-fn (constantly 1000)})
          table   {:replicas ["r1" "r2"]
                   :hubs (mapv (fn [[v h]] {:vehicle v :hub h :replica (if (= h "hồ chí minh") "r1" "r2")})
                               (http/registry-hub-keys rules))}
          r1-own  (http/make-handler rules {:clock-fn (constantly 1000) :assignment table :replica-id "r1"})
          r2-own  (http/make-handler rules {:clock-fn (constantly 1000) :assignment table :replica-id "r2"})]
      (println "C2-HTTP-OWNERSHIP"
               (pr-str {:uncoordinated [(post-hold r1-free (assoc slot :hold_id "a"))
                                        (post-hold r2-free (assoc slot :hold_id "b"))]
                        :owned         [(post-hold r1-own  (assoc slot :hold_id "a"))
                                        (post-hold r2-own  (assoc slot :hold_id "b"))]}))))
  (shutdown-agents))
