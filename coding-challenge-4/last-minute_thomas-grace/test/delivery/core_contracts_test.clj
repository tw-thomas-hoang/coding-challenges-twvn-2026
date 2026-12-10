(ns delivery.core-contracts-test
  (:require [clojure.test :refer [deftest is testing]]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.pricing :as pricing]
            [delivery.core.stores :as stores]
            [delivery.core.temporal :as temporal]
            [delivery.shell.data :as data]))

(def ^:private rules (data/load-rules "../data"))

(deftest instrumented-unit-contracts-reject-cross-unit-math-test
  (testing "grams cannot be added to VND or passed as road kilometres"
    (is (thrown? clojure.lang.ExceptionInfo
                 (pricing/compute-total (domain/weight-grams 1500) (domain/money-vnd 500))))
    (is (thrown? clojure.lang.ExceptionInfo
                 (pricing/choose-vehicle rules :lane/local (domain/money-vnd 35) true))))
  (testing "checked domain values cannot overflow their long representation"
    (is (thrown? clojure.lang.ExceptionInfo
                 (domain/weight-grams (inc (bigint Long/MAX_VALUE)))))
    (is (thrown? clojure.lang.ExceptionInfo (domain/hub-key :vehicle/motorbike "")))))

(deftest protocol-stores-preserve-order-and-replay-test
  (let [seen (atom {})
        loads (atom {})
        state {:seen (reify stores/DedupStore
                       (first-reply [_ id] (get @seen id))
                       (remember-reply! [_ id reply] (swap! seen assoc id reply) reply))
               :hub-load (reify stores/CapacityStore
                           (used-weight [_ key] (get @loads key domain/zero-weight))
                           (record-weight! [_ key weight] (swap! loads assoc key weight) weight))}
        order (fn [id weight]
                {:order_id id :created_at "2025-06-28" :weight_g weight
                 :from {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}
                 :to {:province "Hồ Chí Minh" :district "Quận 7" :ward "Tân Phong"}})
        raw [(order "first" 30000) (order "second" 30000)
             (assoc (order "first" 999999) :from {:province "Atlantis"})
             (order "heavy" 60001) (order "next-day" 1)]
        [first-q second-q duplicate rejected next-day]
        (mapv #(dispatch/dispatch-stream-fast! rules state (norm/parse-order %) identity) raw)
        hub (domain/hub-key :vehicle/motorbike "hồ chí minh")]
    (is (= "2025-06-28" (:pickup_date first-q) (:pickup_date second-q)))
    (is (= (assoc first-q :duplicate true) duplicate))
    (is (= "TOO_HEAVY" (:reason rejected)))
    (is (= "2025-06-29" (:pickup_date next-day)))
    (is (= (domain/weight-grams 60000)
           (get @loads [hub (temporal/parse-date "2025-06-28")])))
    (is (= (domain/weight-grams 1)
           (get @loads [hub (temporal/parse-date "2025-06-29")])))))

(deftest expected-rejections-remain-values-under-instrumentation-test
  (let [raw {:order_id "bad" :created_at "2025-07-07" :weight_g 0 :length_cm 10
             :from {:province "Hồ Chí Minh" :district "Quận 1" :ward "missing"}
             :to {:province "Hồ Chí Minh" :ward "missing"}}
        result (pricing/evaluate-order rules (norm/parse-order raw) true)]
    (is (= :result/rejected (:kind result)))
    (is (= "BAD_WEIGHT" (get-in result [:quote :reason])))
    (is (= "weight_pos_whole" (get-in result [:trace :fired_check])))
    (is (= {:weight_g 0} (get-in result [:trace :detail])))))
