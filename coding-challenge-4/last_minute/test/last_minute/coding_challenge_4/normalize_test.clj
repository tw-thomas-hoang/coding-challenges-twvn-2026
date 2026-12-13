(ns last-minute.coding-challenge-4.normalize-test
  "Descriptive boundary tests for AC-01 name normalization, ADR 0002 checked value records,
  and AC-04 exact whole-number JSON intake."
  (:require [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.text Normalizer Normalizer$Form]))

(def ^:private exact-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(defn- decode-json [s]
  (jsonista/read-value s exact-mapper))

(deftest name-normalization-matches-all-four-brief-steps
  (testing "brief examples for district prefix, dots, spaces, and case collapse to the same key"
    (is (= "1" (norm/normalize-name "Quận 1")))
    (is (= "1" (norm/normalize-name "Q.1")))
    (is (= "1" (norm/normalize-name "Q. 1")))
    (is (= "1" (norm/normalize-name "q 1")))
    (is (= "1" (norm/normalize-name "  Q.   1  "))))

  (testing "Unicode NFD decomposed Vietnamese input normalizes identically to NFC"
    (let [nfc "Hồ Chí Minh"
          nfd (Normalizer/normalize nfc Normalizer$Form/NFD)]
      (is (not= nfc nfd))
      (is (= (norm/normalize-name nfc) (norm/normalize-name nfd)))))

  (testing "every administrative prefix strips once when followed by a dot, space, or both"
    (doseq [[raw expected]
            [["Tỉnh Bình Dương" "bình dương"]
             ["Thành phố Hồ Chí Minh" "hồ chí minh"]
             ["TP. Hồ Chí Minh" "hồ chí minh"]
             ["TP Hồ Chí Minh" "hồ chí minh"]
             ["Huyện Củ Chi" "củ chi"]
             ["H. Củ Chi" "củ chi"]
             ["Thị xã Bến Cát" "bến cát"]
             ["TX.Bến Cát" "bến cát"]
             ["Phường Bến Nghé" "bến nghé"]
             ["P. Bến Nghé" "bến nghé"]
             ["Xã Bình Hưng" "bình hưng"]
             ["X.Bình Hưng" "bình hưng"]
             ["Thị trấn Nhà Bè" "nhà bè"]
             ["TT. Nhà Bè" "nhà bè"]]]
      (is (= expected (norm/normalize-name raw)) (str "input: " raw))))

  (testing "prefix rules do not strip twice, do not strip without a separator, and do not expand aliases"
    (is (= "quận 1" (norm/normalize-name "TP. Quận 1")))
    (is (= "phú cường" (norm/normalize-name "Phú Cường")))
    (is (= "quảng nam" (norm/normalize-name "Quảng Nam")))
    (is (not= (norm/normalize-name "HCM") (norm/normalize-name "Hồ Chí Minh")))))

(deftest unicode-space-separators-trim-collapse-and-delimit-prefixes
  (doseq [code-point (concat [0x0020 0x00a0 0x1680] (range 0x2000 0x200b)
                             [0x202f 0x205f 0x3000])]
    (let [space (char code-point)]
      (is (= "bình dương"
             (norm/normalize-name (str space "Tỉnh" space "Bình" space space "Dương" space)))
          (format "space separator U+%04X" code-point))))
  (is (= "1" (norm/normalize-name "Q.\u00a01")))
  (is (= "bình\u200bdương" (norm/normalize-name "Bình\u200bDương"))))

(deftest checked-value-records-guard-units-and-non-negative-bounds
  (testing "valid money, weight, and distance values construct typed records"
    (is (= 35000 (:vnd (domain/money-vnd 35000))))
    (is (= 0 (:vnd (domain/money-vnd 0))))
    (is (= 9223372036854775808N (:vnd (domain/money-vnd 9223372036854775808N))))
    (is (= 1500 (:g (domain/weight-grams 1500))))
    (is (= 0 (:km (domain/distance-km 0)))))

  (testing "negative numbers and wrong types fail record constructors loudly"
    (is (thrown? Throwable (domain/money-vnd -1)))
    (is (thrown? Throwable (domain/money-vnd -9223372036854775809N)))
    (is (thrown? Throwable (domain/money-vnd 1.5M)))
    (is (thrown? Throwable (domain/weight-grams -5)))
    (is (thrown? Throwable (domain/distance-km -1)))
    (is (thrown? Throwable (apply domain/money-vnd ["35000"])))))

(deftest raw-json-whole-number-intake-preserves-exact-decimals
  (testing "positive whole numbers including .0 trailing zeros parse as WeightGrams"
    (doseq [json-weight ["1" "1500" "1500.0" "1500.000"]]
      (let [raw (decode-json (str "{\"order_id\":\"o1\",\"created_at\":\"2025-06-30\","
                                  "\"weight_g\":" json-weight ","
                                  "\"from\":{\"province\":\"Hà Nội\",\"district\":\"Hoàn Kiếm\"},"
                                  "\"to\":{\"province\":\"Hà Nội\",\"district\":\"Hoàn Kiếm\"}}"))
            parsed (norm/parse-order raw)]
        (is (instance? last_minute.coding_challenge_4.core.domain.WeightGrams (:weight parsed))
            (str "weight_g=" json-weight)))))

  (testing "fractional decimals including 1500.0000000000000001, zero, negatives, strings, booleans, and null fail weight parsing"
    (doseq [bad-weight ["0" "-1" "1.5" "1500.0000000000000001" "\"1500\"" "true" "false" "null"]]
      (let [raw (decode-json (str "{\"order_id\":\"o1\",\"created_at\":\"2025-06-30\","
                                  "\"weight_g\":" bad-weight ","
                                  "\"from\":{\"province\":\"Hà Nội\"},\"to\":{\"province\":\"Hà Nội\"}}"))
            parsed (norm/parse-order raw)]
        (is (nil? (:weight parsed)) (str "expected nil weight for " bad-weight)))))

  (testing "dimensions are absent when all omitted or null, valid when all three are positive whole numbers, and invalid when partial"
    (let [base "{\"order_id\":\"o1\",\"created_at\":\"2025-06-30\",\"weight_g\":1000,\"from\":{\"province\":\"Hà Nội\"},\"to\":{\"province\":\"Hà Nội\"}"
          absent-omitted (norm/parse-order (decode-json (str base "}")))
          absent-nulls (norm/parse-order (decode-json (str base ",\"length_cm\":null,\"width_cm\":null,\"height_cm\":null}")))
          valid-dims (norm/parse-order (decode-json (str base ",\"length_cm\":30.0,\"width_cm\":20,\"height_cm\":20}")))
          one-dim (norm/parse-order (decode-json (str base ",\"length_cm\":30}")))
          two-dims-one-null (norm/parse-order (decode-json (str base ",\"length_cm\":30,\"width_cm\":20,\"height_cm\":null}")))
          fractional-dim (norm/parse-order (decode-json (str base ",\"length_cm\":30,\"width_cm\":20,\"height_cm\":20.0000000000000001}")))]
      (is (= :dims/absent (:dimensions absent-omitted)))
      (is (= :dims/absent (:dimensions absent-nulls)))
      (is (= {:length-cm 30 :width-cm 20 :height-cm 20} (:dimensions valid-dims)))
      (is (= :dims/invalid (:dimensions one-dim)))
      (is (= :dims/invalid (:dimensions two-dims-one-null)))
      (is (= :dims/invalid (:dimensions fractional-dim))))))
