(ns last-minute.coding-challenge-4.pricing-and-precedence-test
  "Descriptive boundary tests for AC-01 lanes, AC-02 volume and base fee blocks,
  AC-03 three independent roundings with non-round fees, AC-04 validation precedence,
  and AC-06 merger-day address mapping."
  (:require [clojure.test :refer [deftest is testing]]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.time LocalDate]))

(def ^:private sample-rules (data/load-rules "../data"))

(deftest volumetric-weight-rounds-up-to-nearest-gram-for-all-remainders
  (testing "exact multiple of 5 does not round up"
    (is (= 2400 (pricing/volumetric-weight-g {:length-cm 30 :width-cm 20 :height-cm 20}))))

  (testing "remainders 1 through 4 after dividing by 5 each round up by 1 gram"
    (is (= 1 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 1})))
    (is (= 1 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 2})))
    (is (= 1 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 3})))
    (is (= 1 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 4})))
    (is (= 1 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 5})))
    (is (= 2 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 6})))))

(deftest base-fee-counts-started-blocks-surcharge-floors-and-total-rounds-half-up
  (let [non-round-fees {:first-block-g 1000
                        :extra-block-g 500
                        :lanes {:lane/local {:first-block 15111 :per-extra-block 3333 :vehicle :vehicle/motorbike :transit-days 0}}
                        :fuel {:vehicle/motorbike {:type :petrol :reference-price 20000}}
                        :surcharge-percent-per-step 3
                        :cap-percent 15}]
    (testing "base fee charges first block up to 1000 g and each started 500 g block above"
      (is (= 15111 (:vnd (pricing/compute-base-fee non-round-fees :lane/local (domain/weight-grams 1000)))))
      (is (= 18444 (:vnd (pricing/compute-base-fee non-round-fees :lane/local (domain/weight-grams 1001)))))
      (is (= 18444 (:vnd (pricing/compute-base-fee non-round-fees :lane/local (domain/weight-grams 1500)))))
      (is (= 25110 (:vnd (pricing/compute-base-fee non-round-fees :lane/local (domain/weight-grams 2200))))))

    (testing "fuel surcharge rounds down to 1 VND, stays zero below reference, and caps at cap_percent"
      (let [base (domain/money-vnd 15111)]
        (is (= 0 (:vnd (pricing/compute-fuel-surcharge non-round-fees :vehicle/motorbike {:petrol 19999} base))))
        (is (= 0 (:vnd (pricing/compute-fuel-surcharge non-round-fees :vehicle/motorbike {:petrol 20999} base))))
        ;; 1 step = 3% of 15,111 = 453.33 -> floored to 453
        (is (= 453 (:vnd (pricing/compute-fuel-surcharge non-round-fees :vehicle/motorbike {:petrol 21000} base))))
        ;; 6 steps would be 18%, capped at 15% of 15,111 = 2266.65 -> floored to 2266
        (is (= 2266 (:vnd (pricing/compute-fuel-surcharge non-round-fees :vehicle/motorbike {:petrol 26000} base))))))

    (testing "total rounds half-up to nearest 1,000 VND around exact 499, 500, and 501 boundaries"
      (is (= 36000 (:vnd (pricing/compute-total (domain/money-vnd 36000) (domain/money-vnd 499)))))
      (is (= 37000 (:vnd (pricing/compute-total (domain/money-vnd 36000) (domain/money-vnd 500)))))
      (is (= 37000 (:vnd (pricing/compute-total (domain/money-vnd 36000) (domain/money-vnd 501))))))))

(deftest cross-unit-mixup-in-pricing-fails-loudly
  (testing "passing WeightGrams where MoneyVnd is expected fails contract checks"
    (is (thrown? Throwable (apply pricing/compute-total [(domain/money-vnd 35000) (domain/weight-grams 1500)])))))

(deftest validation-precedence-follows-exact-brief-order-and-checks-from-before-to
  (testing "NO_PRICE_BOARD beats UNKNOWN_PROVINCE, MISSING_DISTRICT, BAD_WEIGHT, and BAD_DIMENSIONS"
    (let [ord (norm/parse-order {:order_id "p1" :created_at "2025-06-01" :weight_g -1 :length_cm 10
                                 :from {:province "Atlantis"} :to {:province "Atlantis"}})]
      (is (= :reason/no-price-board (:reason (pricing/evaluate-order sample-rules ord))))))

  (testing "UNKNOWN_PROVINCE checks both addresses before MISSING_DISTRICT or BAD_WEIGHT"
    (let [ord (norm/parse-order {:order_id "p2" :created_at "2025-06-30" :weight_g 0
                                 :from {:province "Hà Nội"} :to {:province "Atlantis"}})]
      (is (= :reason/unknown-province (:reason (pricing/evaluate-order sample-rules ord))))))

  (testing "MISSING_DISTRICT fires before BAD_WEIGHT on pre-merger orders only"
    (let [pre (norm/parse-order {:order_id "p3" :created_at "2025-06-30" :weight_g 0
                                 :from {:province "Hà Nội" :district "Hoàn Kiếm"} :to {:province "Hà Nội"}})
          post (norm/parse-order {:order_id "p4" :created_at "2025-07-01" :weight_g 0
                                  :from {:province "Hà Nội" :ward "Hoàn Kiếm"} :to {:province "Hà Nội" :ward "Hoàn Kiếm"}})]
      (is (= :reason/missing-district (:reason (pricing/evaluate-order sample-rules pre))))
      (is (= :reason/bad-weight (:reason (pricing/evaluate-order sample-rules post))))))

  (testing "BAD_WEIGHT beats BAD_DIMENSIONS, and BAD_DIMENSIONS beats mapping checks"
    (let [bad-w (norm/parse-order {:order_id "p5" :created_at "2025-07-01" :weight_g 0 :length_cm 10
                                   :from {:province "Hà Nội" :ward "Nope"} :to {:province "Hà Nội" :ward "Nope"}})
          bad-d (norm/parse-order {:order_id "p6" :created_at "2025-07-01" :weight_g 1000 :length_cm 10
                                   :from {:province "Hà Nội" :ward "Nope"} :to {:province "Hà Nội" :ward "Nope"}})]
      (is (= :reason/bad-weight (:reason (pricing/evaluate-order sample-rules bad-w))))
      (is (= :reason/bad-dimensions (:reason (pricing/evaluate-order sample-rules bad-d))))))

  (testing "post-merger mapping checks from before to for UNKNOWN_WARD and UNKNOWN_NEW_ADDRESS"
    (let [from-old-bad (norm/parse-order {:order_id "p7" :created_at "2025-07-07" :weight_g 1000
                                          :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "NoSuchWard"}
                                          :to {:province "Hồ Chí Minh" :ward "NoSuchNewWard"}})
          from-new-bad (norm/parse-order {:order_id "p8" :created_at "2025-07-07" :weight_g 1000
                                          :from {:province "Hồ Chí Minh" :ward "NoSuchNewWard"}
                                          :to {:province "Bình Dương" :district "Thủ Dầu Một" :ward "NoSuchWard"}})]
      (is (= :reason/unknown-ward (:reason (pricing/evaluate-order sample-rules from-old-bad))))
      (is (= :reason/unknown-new-address (:reason (pricing/evaluate-order sample-rules from-new-bad)))))))

(deftest shifted-merger-date-is-read-from-rules-never-hardcoded
  (let [shifted-rules (assoc sample-rules :merger-date (LocalDate/parse "2025-08-01"))
        ord (norm/parse-order {:order_id "s1" :created_at "2025-07-15" :weight_g 1500
                               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                               :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}})
        res (pricing/evaluate-order shifted-rules ord)]
    (is (= :quoted (:status res)))
    ;; On 2025-07-15 under shifted merger 2025-08-01, order is still pre-merger SAME_REGION (truck)
    (is (= :lane/same-region (:lane res)))
    (is (= :vehicle/truck (:vehicle res)))))
