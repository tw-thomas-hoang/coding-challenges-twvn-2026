(ns delivery.normalize-and-input-test
  (:require [clojure.test :refer [deftest is testing]]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.pricing :as pricing]
            [delivery.shell.data :as data]
            [delivery.shell.stream :as stream])
  (:import [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]))

(def ^:private rules (data/load-rules "../data"))

(deftest normalize-name-rules-test
  (testing "Unicode NFC vs NFD decomposition produces identical normalized names"
    (let [nfc (Normalizer/normalize "Hồ Chí Minh" Normalizer$Form/NFC)
          nfd (Normalizer/normalize "Hồ Chí Minh" Normalizer$Form/NFD)]
      (is (not= nfc nfd))
      (is (= (norm/normalize-name nfc) (norm/normalize-name nfd)))
      (is (= (norm/normalize-name (str "Thành phố " nfd))
             (norm/normalize-name (str "TP. " nfc))))))

  (testing "Prefixes, dots, spacing, and case match Section 2.2 examples"
    (is (= "1" (norm/normalize-name "Quận 1")))
    (is (= "1" (norm/normalize-name "Q.1")))
    (is (= "1" (norm/normalize-name "Q. 1")))
    (is (= "1" (norm/normalize-name "  q   1  ")))
    (is (= "hồ chí minh" (norm/normalize-name "TP. Hồ Chí Minh")))
    (is (= "hồ chí minh" (norm/normalize-name "Thành   phố   Hồ Chí Minh")))
    (is (= "bình dương" (norm/normalize-name "Tỉnh Bình Dương")))
    (is (= "bến nghé" (norm/normalize-name "P. Bến Nghé")))
    (is (= "thủ đức" (norm/normalize-name "Thủ Đức")))
    (is (not= (norm/normalize-name "HCM") (norm/normalize-name "Hồ Chí Minh")))))

(deftest domain-checked-constructors-and-enum-wire-names-test
  (testing "Checked constructors accept nonnegative whole values; zero is legal (no volumetric weight, empty hub load, same depot)"
    (is (= 0 (:grams (domain/weight-grams 0))))
    (is (= 0 (:vnd (domain/money-vnd 0))))
    (is (= 0 (:km (domain/distance-km 0))))
    (is (thrown? clojure.lang.ExceptionInfo (domain/weight-grams -1)))
    (is (thrown? clojure.lang.ExceptionInfo (domain/money-vnd -1)))
    (is (thrown? clojure.lang.ExceptionInfo (domain/distance-km -1)))
    (is (thrown? clojure.lang.ExceptionInfo (domain/weight-grams 1.5))))
  (testing "hub-key checks the vehicle enum and carries the normalized hub name"
    (is (= :vehicle/motorbike (:vehicle (domain/hub-key :vehicle/motorbike "hồ chí minh"))))
    (is (= "hồ chí minh" (:hub-name (domain/hub-key :vehicle/truck "hồ chí minh"))))
    (is (thrown? clojure.lang.ExceptionInfo (domain/hub-key :vehicle/boat "hồ chí minh"))))
  (testing "Enum parse/name pairs round-trip every contract wire value"
    (doseq [lane ["LOCAL" "SAME_PROVINCE" "SAME_REGION" "CROSS_REGION"]]
      (is (= lane (domain/lane-name (domain/parse-lane lane)))))
    (doseq [vehicle ["motorbike" "truck"]]
      (is (= vehicle (domain/vehicle-name (domain/parse-vehicle vehicle)))))
    (doseq [reason ["NO_PRICE_BOARD" "UNKNOWN_PROVINCE" "MISSING_DISTRICT" "BAD_WEIGHT"
                    "BAD_DIMENSIONS" "UNKNOWN_WARD" "UNKNOWN_NEW_ADDRESS" "NO_ROUTE" "TOO_HEAVY"]]
      (is (= reason (domain/reason-name (domain/parse-reason reason)))))
    (doseq [status ["quoted" "rejected"]]
      (is (= status (domain/status-name (domain/parse-status status)))))
    (doseq [fuel ["petrol" "diesel"]]
      (is (= fuel (domain/fuel-name (domain/parse-fuel fuel)))))
    (is (= :lane/same-region (domain/parse-lane "SAME_REGION")))
    (is (= :reason/bad-weight (domain/parse-reason "BAD_WEIGHT")))
    (is (= :fuel/diesel (domain/parse-fuel "diesel"))))
  (testing "Unknown wire names fail loudly instead of guessing"
    (is (thrown? clojure.lang.ExceptionInfo (domain/parse-lane "SAME REGION")))
    (is (thrown? clojure.lang.ExceptionInfo (domain/reason-name :reason/typo)))
    (is (thrown? clojure.lang.ExceptionInfo (domain/parse-vehicle "boat")))
    (is (thrown? clojure.lang.ExceptionInfo (domain/parse-status "lost")))
    (is (thrown? clojure.lang.ExceptionInfo (domain/parse-fuel "kerosene")))))

(deftest parse-order-boundary-test
  (let [parse-raw (fn [m]
                    (norm/parse-order
                     (merge {:order_id "po-1"
                             :created_at "2025-06-30"
                             :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Tỉnh Bình Dương"}
                             :to {:ward "Bến Nghé" :district "Q.1" :province "Hồ Chí Minh"}}
                            m)))]
    (testing "Every scalar parses once: names normalize, created_at becomes a LocalDate, raw is retained"
      (let [parsed (parse-raw {})]
        (is (= "po-1" (:order-id parsed)))
        (is (= (LocalDate/parse "2025-06-30") (:created-at parsed)))
        (is (= "bình dương" (get-in parsed [:from :province])))
        (is (= "thủ dầu một" (get-in parsed [:from :district])))
        (is (= "Thủ Dầu Một" (get-in parsed [:from :district-raw])))
        (is (= "phú cường" (get-in parsed [:from :ward])))
        (is (= "1" (get-in parsed [:to :district])))
        (is (= "Tỉnh Bình Dương" (get-in parsed [:raw :from :province])))))
    (testing "Weight parses into WeightGrams or nil when it is not a positive whole number"
      (is (= (domain/weight-grams 1500) (:weight (parse-raw {:weight_g 1500}))))
      (is (= (domain/weight-grams 1500) (:weight (parse-raw {:weight_g 1500.0}))))
      (is (nil? (:weight (parse-raw {:weight_g 0}))))
      (is (nil? (:weight (parse-raw {:weight_g -100}))))
      (is (nil? (:weight (parse-raw {:weight_g "1500"}))))
      (is (nil? (:weight (parse-raw {:weight_g true}))))
      (is (nil? (:weight (parse-raw {:weight_g nil}))))
      (is (nil? (:weight (parse-raw {})))))
    (testing "Dimensions parse into the longs triple, nil when absent, or the explicit :dims/invalid failure"
      (is (nil? (:dims (parse-raw {}))))
      (is (nil? (:dims (parse-raw {:length_cm nil :width_cm nil :height_cm nil}))))
      (is (= {:length 30 :width 20 :height 20} (:dims (parse-raw {:length_cm 30 :width_cm 20 :height_cm 20}))))
      (is (= {:length 10 :width 20 :height 30} (:dims (parse-raw {:length_cm 10.0 :width_cm 20 :height_cm 30}))))
      (is (= :dims/invalid (:dims (parse-raw {:length_cm 10}))))
      (is (= :dims/invalid (:dims (parse-raw {:length_cm 10 :width_cm 20 :height_cm nil}))))
      (is (= :dims/invalid (:dims (parse-raw {:length_cm 10 :width_cm 20 :height_cm 1.5}))))
      (is (= :dims/invalid (:dims (parse-raw {:length_cm "30" :width_cm 20 :height_cm 20})))))))

(deftest whole-number-json-matrix-test
  (let [eval-json (fn [extra]
                    (let [raw (str "{\"order_id\":\"w-1\",\"created_at\":\"2025-06-30\","
                                   "\"from\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"},"
                                   "\"to\":{\"ward\":\"Bến Thành\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}"
                                   (when (seq extra) (str "," extra)) "}")
                          ord (norm/parse-order (stream/read-json-line raw))]
                      (pricing/evaluate-order rules ord false)))]
    (testing "Valid positive whole numbers (including 1500.0)"
      (is (= :result/priced (:kind (eval-json "\"weight_g\":1500"))))
      (is (= (domain/weight-grams 1500) (:chargeable-g (eval-json "\"weight_g\":1500"))))
      (is (= :result/priced (:kind (eval-json "\"weight_g\":1500.0"))))
      (is (= (domain/weight-grams 1500) (:chargeable-g (eval-json "\"weight_g\":1500.0")))))

    (testing "Invalid weights return BAD_WEIGHT (including IEEE-754 boundary 1500.0000000000000001)"
      (doseq [bad ["\"weight_g\":0"
                   "\"weight_g\":-100"
                   "\"weight_g\":1.5"
                   "\"weight_g\":1500.0000000000000001"
                   "\"weight_g\":\"1500\""
                   "\"weight_g\":true"
                   "\"weight_g\":null"
                   ""]]
        (let [res (eval-json bad)]
          (is (= :result/rejected (:kind res)) (str "Expected rejection for: " bad))
          (is (= "BAD_WEIGHT" (get-in res [:quote :reason])) (str "Expected BAD_WEIGHT for: " bad)))))

    (testing "Dimension boundary matrix (null counts as missing; partial gives BAD_DIMENSIONS)"
      (is (= :result/priced (:kind (eval-json "\"weight_g\":1000,\"length_cm\":null,\"width_cm\":null,\"height_cm\":null"))))
      (is (= "BAD_DIMENSIONS" (get-in (eval-json "\"weight_g\":1000,\"length_cm\":10") [:quote :reason])))
      (is (= "BAD_DIMENSIONS" (get-in (eval-json "\"weight_g\":1000,\"length_cm\":10,\"width_cm\":20,\"height_cm\":null") [:quote :reason])))
      (is (= "BAD_DIMENSIONS" (get-in (eval-json "\"weight_g\":1000,\"length_cm\":10,\"width_cm\":20,\"height_cm\":1.5") [:quote :reason])))
      (is (= "BAD_DIMENSIONS" (get-in (eval-json "\"weight_g\":1000,\"length_cm\":10,\"width_cm\":20,\"height_cm\":\"30\"") [:quote :reason])))
      (is (= "BAD_DIMENSIONS" (get-in (eval-json "\"weight_g\":1000,\"length_cm\":10,\"width_cm\":20,\"height_cm\":10.0000000000000001") [:quote :reason]))))))

(deftest error-precedence-order-test
  (testing "1. NO_PRICE_BOARD beats UNKNOWN_PROVINCE, MISSING_DISTRICT, BAD_WEIGHT"
    (let [ord (norm/parse-order {:order_id "p-1" :created_at "2025-01-01" :weight_g -5
                                 :from {:province "Atlantis"} :to {:province "Narnia"}})]
      (is (= "NO_PRICE_BOARD" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "2. UNKNOWN_PROVINCE checks both addresses before MISSING_DISTRICT"
    (let [ord (norm/parse-order {:order_id "p-2" :created_at "2025-06-30" :weight_g -5
                                 :from {:province "Hồ Chí Minh"} :to {:province "Atlantis"}})]
      (is (= "UNKNOWN_PROVINCE" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "3. MISSING_DISTRICT (pre-merger) beats BAD_WEIGHT"
    (let [ord (norm/parse-order {:order_id "p-3" :created_at "2025-06-30" :weight_g "bad"
                                 :from {:province "Hồ Chí Minh" :district "Quận 1"}
                                 :to {:province "Hồ Chí Minh"}})]
      (is (= "MISSING_DISTRICT" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "4. BAD_WEIGHT beats BAD_DIMENSIONS"
    (let [ord (norm/parse-order {:order_id "p-4" :created_at "2025-06-30" :weight_g 0 :length_cm 10
                                 :from {:province "Hồ Chí Minh" :district "Quận 1"}
                                 :to {:province "Hồ Chí Minh" :district "Quận 1"}})]
      (is (= "BAD_WEIGHT" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "5. BAD_DIMENSIONS beats UNKNOWN_WARD"
    (let [ord (norm/parse-order {:order_id "p-5" :created_at "2025-07-07" :weight_g 1000 :length_cm 10
                                 :from {:province "Hồ Chí Minh" :district "Quận 1" :ward "NoSuchWard"}
                                 :to {:province "Hồ Chí Minh" :ward "Sài Gòn"}})]
      (is (= "BAD_DIMENSIONS" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "6. Post-merger mapping checks 'from' before 'to' (UNKNOWN_WARD vs UNKNOWN_NEW_ADDRESS)"
    (let [ord-from-bad (norm/parse-order {:order_id "p-6a" :created_at "2025-07-07" :weight_g 1000
                                          :from {:province "Hồ Chí Minh" :district "Quận 1" :ward "NoSuchWard"}
                                          :to {:province "Hồ Chí Minh" :ward "NoSuchNewWard"}})
          ord-to-bad (norm/parse-order {:order_id "p-6b" :created_at "2025-07-07" :weight_g 1000
                                        :from {:province "Hồ Chí Minh" :ward "Sài Gòn"}
                                        :to {:province "Hồ Chí Minh" :ward "NoSuchNewWard"}})]
      (is (= "UNKNOWN_WARD" (get-in (pricing/evaluate-order rules ord-from-bad) [:quote :reason])))
      (is (= "UNKNOWN_NEW_ADDRESS" (get-in (pricing/evaluate-order rules ord-to-bad) [:quote :reason])))))

  (testing "7. NO_ROUTE beats TOO_HEAVY"
    (let [ord (norm/parse-order {:order_id "p-7" :created_at "2025-09-08" :weight_g 999999999
                                 :from {:ward "Phú Quốc" :province "An Giang"}
                                 :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})]
      (is (= "NO_ROUTE" (get-in (pricing/evaluate-order rules ord) [:quote :reason])))))

  (testing "8. TOO_HEAVY fires last against order-date hub capacity"
    (let [ord (norm/parse-order {:order_id "p-8" :created_at "2025-06-30" :weight_g 20001
                                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                                 :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}})]
      (is (= "TOO_HEAVY" (get-in (pricing/evaluate-order rules ord) [:quote :reason]))))))

(deftest parse-precedence-keeps-raw-erroneous-values-test
  (testing "BAD_WEIGHT wins over BAD_DIMENSIONS and the raw weight feeds the rejection trace detail"
    (let [ord (norm/parse-order {:order_id "w-2" :created_at "2025-06-30" :weight_g -7 :length_cm 1.5
                                 :from {:province "Hồ Chí Minh" :district "Quận 1"}
                                 :to {:province "Hồ Chí Minh" :district "Quận 1"}})
          res (pricing/evaluate-order rules ord true)]
      (is (= :result/rejected (:kind res)))
      (is (= "BAD_WEIGHT" (get-in res [:quote :reason])))
      (is (= "weight_pos_whole" (get-in res [:trace :fired_check])))
      (is (= {:weight_g -7} (get-in res [:trace :detail])))))
  (testing "Grams, kilometres, and dong stay in their own slots on a post-roads quote"
    (let [ord (norm/parse-order {:order_id "w-3" :created_at "2025-09-08" :weight_g 1500
                                 :from {:ward "Trấn Biên" :province "Đồng Nai"}
                                 :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})
          {:keys [kind lane chargeable-g base total distance-km vehicle]} (pricing/evaluate-order rules ord)]
      (is (= :result/priced kind))
      (is (= :lane/same-region lane))
      (is (= :vehicle/motorbike vehicle))
      (is (= (domain/weight-grams 1500) chargeable-g))
      (is (= (domain/money-vnd 35000) base))
      (is (= (domain/money-vnd 36000) total))
      (is (= (domain/distance-km 35) distance-km)))))
