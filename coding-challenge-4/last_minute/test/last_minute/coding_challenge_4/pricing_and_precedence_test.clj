(ns last-minute.coding-challenge-4.pricing-and-precedence-test
  "Descriptive boundary tests for AC-01 lanes, AC-02 volume and base fee blocks,
  AC-03 three independent roundings with non-round fees, AC-04 validation precedence,
  and AC-06 merger-day address mapping."
  (:require [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.shell.data :as data]
            [last-minute.coding-challenge-4.shell.stream :as stream])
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
    (is (= 2 (pricing/volumetric-weight-g {:length-cm 1 :width-cm 1 :height-cm 6}))))

  (testing "2.2: exact volume survives an overflowing product"
    (is (= 3689348814741910323
           (pricing/volumetric-weight-g {:length-cm Long/MAX_VALUE :width-cm 2 :height-cm 1}))))

  (testing "2.2: ceiling division does not overflow at product + 4"
    (is (= 1844674407370955162
           (pricing/volumetric-weight-g {:length-cm Long/MAX_VALUE :width-cm 1 :height-cm 1})))))

(deftest oversized-measurements-retain-validity-and-brief-rejection-order
  (let [huge (biginteger "9223372036854775808")
        base {:order_id "measurement-contract" :created_at "2025-06-30" :weight_g 1500
              :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
              :to {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}}
        overflow-dims {:length_cm Long/MAX_VALUE :width_cm 2 :height_cm 1}]
    (doseq [[label changes reason]
            [["2.7/2.3: positive whole weight above long is TOO_HEAVY"
              {:weight_g huge} :reason/too-heavy]
             ["2.7/2.3: exact .0 weight above long is also TOO_HEAVY"
              {:weight_g 9223372036854775808.0M} :reason/too-heavy]
             ["2.7/2.3: positive whole dimensions above long are valid"
              {:length_cm huge :width_cm 1 :height_cm 1} :reason/too-heavy]
             ["2.2: partial dimensions beat TOO_HEAVY for valid huge weight"
              {:weight_g huge :length_cm 1} :reason/bad-dimensions]
             ["2.7: a huge fractional weight remains BAD_WEIGHT"
              {:weight_g 9223372036854775808.1M} :reason/bad-weight]
             ["2.4: mapping failure beats TOO_HEAVY"
              {:created_at "2025-07-07" :weight_g huge
               :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "NoSuchWard"}}
              :reason/unknown-ward]
             ["2.5: missing route beats TOO_HEAVY"
              {:created_at "2025-09-08" :weight_g huge
               :from {:province "An Giang" :ward "Phú Quốc"}
               :to {:province "Hồ Chí Minh" :ward "Sài Gòn"}}
              :reason/no-route]
             ["2.2: missing fuel board beats overflowing volume"
              (assoc overflow-dims :created_at "2025-06-25") :reason/no-price-board]
             ["2.2: genuinely invalid weight beats overflowing volume"
              (assoc overflow-dims :weight_g 0) :reason/bad-weight]
             ["2.2/2.3: valid final volume above long is TOO_HEAVY"
              {:length_cm Long/MAX_VALUE :width_cm Long/MAX_VALUE :height_cm 1}
              :reason/too-heavy]]]
      (testing label
        (let [order (norm/parse-order
                     (stream/read-json-line (jsonista/write-value-as-string (merge base changes))))]
          (is (= {:status :rejected :reason reason}
                 (select-keys (pricing/evaluate-order sample-rules order) [:status :reason]))))))))

(deftest dimension-above-long-can-produce-a-quotable-bounded-weight
  (let [boards (mapv (fn [day]
                       (assoc-in (temporal/board-on-or-before (:capacity-index sample-rules) day)
                                 [:truck-g "nam"] 2000000000000000000))
                     [(LocalDate/parse "2025-06-01") (LocalDate/parse "2025-07-01")])
        rules (-> sample-rules
                  (assoc-in [:fees :first-block-g] Long/MAX_VALUE)
                  (assoc :capacity-index (temporal/make-board-index boards)))
        raw {:order_id "large-dimension-fits" :created_at "2025-06-30" :weight_g 1500
             :length_cm 9223372036854775808.0M :width_cm 1 :height_cm 1
             :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
             :to {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}}
        order (norm/parse-order (stream/read-json-line (jsonista/write-value-as-string raw)))]
    ;; The large first block keeps fees small while exercising oversized dimensions.
    (is (= {:order_id "large-dimension-fits" :status "quoted" :lane "SAME_REGION"
            :chargeable_g 1844674407370955162 :base 30000 :surcharge 900 :total 31000
            :distance_km nil :pickup_date "2025-06-30" :promised_date "2025-07-02"
            :duplicate false :reason nil}
           (dispatch/dispatch-order! rules (dispatch/make-stream-state rules) order)))))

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

(deftest unicode-space-only-districts-follow-merger-validation-rules
  (let [new-addr {:province "Hồ Chí Minh" :ward "Sài Gòn"}
        old-addr {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}
        quote-once (fn [day weight from to]
                     (let [order (norm/parse-order {:order_id "spacing" :created_at day
                                                    :weight_g weight :from from :to to})]
                       (first (dispatch/quote-orders-pure sample-rules [order]))))
        post-merger (quote-once "2025-07-01" 1500 new-addr new-addr)]
    (is (= "quoted" (:status post-merger)))
    (doseq [spacing [" " "\u00a0" "\u2003" "\u00a0\t\u202f"]]
      (let [addr (assoc new-addr :district spacing)]
        (is (= "MISSING_DISTRICT" (:reason (quote-once "2025-06-30" 0 addr old-addr))))
        (is (= post-merger (quote-once "2025-07-01" 1500 addr new-addr)))))
    (is (= post-merger (quote-once "2025-07-01" 1500
                                   {:province "TP.\u00a0Hồ Chí Minh"
                                    :district "Q\u20031" :ward "Bến\u202fNghé"}
                                   new-addr)))
    (is (= "UNKNOWN_WARD" (:reason (quote-once "2025-07-01" 1500
                                               (assoc new-addr :district "Q.") new-addr))))))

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

(deftest space-before-prefix-dot-preserves-pricing-in-both-address-eras
  (let [old {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}
        spaced-province (assoc old :province "TP . Hồ Chí Minh")
        spaced-district (assoc old :district "Q . 1")
        merged {:province "TP . Hồ Chí Minh" :ward "Sài Gòn"}
        quote-one (fn [day from to]
                    (first
                     (dispatch/quote-orders-pure
                      sample-rules
                      [(norm/parse-order {:order_id "spaced-prefix" :created_at day
                                          :weight_g 1500 :from from :to to})])))]
    (doseq [[day from to] [["2025-06-30" spaced-province old]
                           ["2025-06-30" spaced-district old]
                           ["2025-07-01" spaced-district merged]
                           ["2025-07-01" spaced-province merged]]]
      (testing (str day " " from " -> " to)
        (is (= {:status "quoted" :reason nil :lane "LOCAL"
                :base 18000 :surcharge 540 :total 19000
                :pickup_date day :promised_date day}
               (select-keys (quote-one day from to)
                            [:status :reason :lane :base :surcharge :total
                             :pickup_date :promised_date])))))))
