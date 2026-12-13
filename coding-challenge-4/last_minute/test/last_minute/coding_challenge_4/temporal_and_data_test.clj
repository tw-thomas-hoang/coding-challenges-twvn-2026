(ns last-minute.coding-challenge-4.temporal-and-data-test
  "Descriptive tests for dated board lookup (ADR 0003) and Malli startup validation
  of all seven challenge data files (ADR 0004)."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time LocalDate]))

(defn- delete-tree! [^java.io.File f]
  (when (.isDirectory f)
    (doseq [c (.listFiles f)]
      (delete-tree! c)))
  (.delete f))

(defn- copy-sample-data! []
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-data-test-" (make-array FileAttribute 0)))
        src-dir (io/file "../data")]
    (doseq [fname ["fees.json" "provinces.json" "regions.json"
                   "fuel-prices.json" "capacity.json" "mapping.csv" "roads.json"]]
      (io/copy (io/file src-dir fname) (io/file tmp-dir fname)))
    tmp-dir))

(deftest board-on-or-before-selects-latest-applicable-effective-date
  (let [idx (temporal/make-board-index
             [{:effective-from (LocalDate/parse "2025-07-03") :petrol 19906}
              {:effective-from (LocalDate/parse "2025-06-26") :petrol 21507}
              {:effective-from (LocalDate/parse "2025-08-28") :petrol 21150}])]
    (testing "a date before the earliest board returns nil"
      (is (nil? (temporal/board-on-or-before idx (LocalDate/parse "2025-06-25")))))

    (testing "exact board effective dates return their matching boards"
      (is (= 21507 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2025-06-26")))))
      (is (= 19906 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2025-07-03")))))
      (is (= 21150 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2025-08-28"))))))

    (testing "dates between boards return the immediately preceding board"
      (is (= 21507 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2025-07-02")))))
      (is (= 19906 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2025-08-27")))))
      (is (= 21150 (:petrol (temporal/board-on-or-before idx (LocalDate/parse "2026-01-01"))))))))

(deftest startup-loader-loads-sample-dates-provinces-road-thresholds-and-board-indexes
  (let [rules (data/load-rules "../data")]
    (is (= (LocalDate/parse "2025-07-01") (:merger-date rules)))
    (is (= (LocalDate/parse "2025-09-01") (:roads-date rules)))
    (is (= 63 (count (:provinces rules))))
    (is (= 35 (:motorbike-max-km rules)))
    (is (= 500 (:extra-day-km rules)))
    (is (some? (temporal/board-on-or-before (:fuel-index rules) (LocalDate/parse "2025-06-30"))))
    (is (some? (temporal/board-on-or-before (:capacity-index rules) (LocalDate/parse "2025-07-01"))))))

(deftest capacity-boards-floor-fractional-grams-and-preserve-order-day-eligibility
  (let [tmp (copy-sample-data!)
        capacity-file (io/file tmp "capacity.json")
        boards (jsonista/read-value capacity-file)
        load-capacity (fn [kg]
                        (spit capacity-file
                              (jsonista/write-value-as-string
                               (assoc-in boards [0 "motorbike_kg_per_day" "Bình Dương"] kg))
                              :encoding "UTF-8")
                        (data/load-rules (.getAbsolutePath tmp)))
        day (LocalDate/parse "2025-06-30")
        addr {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
        order (fn [id weight]
                (norm/parse-order {:order_id id :created_at "2025-06-30"
                                   :from addr :to addr :weight_g weight}))]
    (try
      (testing "the whole-gram floor is exact, including at the signed-long bound"
        (doseq [[kg grams] [[1 1000] [1.0M 1000] [1.5M 1500] [0 0] [0.0M 0]
                            [1e-3M 1] [0.0009M 0] [1e-1000000M 0]
                            [1.0000000000000000001M 1000] [1.5009M 1500]
                            [9223372036854775.807M Long/MAX_VALUE]
                            [9223372036854775.8079M Long/MAX_VALUE]]]
          (is (= grams (get-in (temporal/board-on-or-before (:capacity-index (load-capacity kg)) day)
                               [:motorbike-g "bình dương"])) (str kg " kg"))))
      (testing "negative, string and overflowing floored capacities fail startup"
        (doseq [kg [-1 -1e-1000000M "1.5" 9223372036854775.808M 1e1000000M]]
          (is (thrown-with-msg? clojure.lang.ExceptionInfo #"capacity.json" (load-capacity kg)))))
      (testing "a fractional gram cannot change an exact fit, duplicate, slip or order-day rejection"
        (let [booked (order "booked" 1500)
              [first-quote replay slipped rejected]
              (dispatch/quote-orders-pure (load-capacity 1.5009M)
                                          [booked (order "booked" 1)
                                           (order "slip" 1) (order "heavy" 1501)])]
          (is (= "2025-06-30" (:pickup_date first-quote)))
          (is (= (assoc first-quote :duplicate true) replay))
          (is (= "2025-07-01" (:pickup_date slipped)))
          (is (= "TOO_HEAVY" (:reason rejected)))))
      (testing "zero and subgram capacity reject a positive order even when tomorrow has room"
        (doseq [kg [0 0.0009M]]
          (let [[q] (dispatch/quote-orders-pure (load-capacity kg) [(order "zero" 1)])]
            (is (= "TOO_HEAVY" (:reason q)))
            (is (nil? (:pickup_date q))))))
      (finally
        (delete-tree! tmp)))))

(deftest startup-loader-rejects-missing-or-malformed-data-files-loudly
  (testing "missing data folder throws ExceptionInfo"
    (is (thrown? clojure.lang.ExceptionInfo (data/load-rules "/nonexistent/cc4-data-dir"))))

  (testing "missing required file inside data folder throws ExceptionInfo"
    (let [tmp (copy-sample-data!)]
      (try
        (.delete (io/file tmp "roads.json"))
        (is (thrown? clojure.lang.ExceptionInfo (data/load-rules (.getAbsolutePath tmp))))
        (finally
          (delete-tree! tmp)))))

  (testing "malformed fees.json fails Malli startup validation"
    (let [tmp (copy-sample-data!)]
      (try
        (spit (io/file tmp "fees.json") "{\"first_block_g\": -10}")
        (is (thrown? clojure.lang.ExceptionInfo (data/load-rules (.getAbsolutePath tmp))))
        (finally
          (delete-tree! tmp)))))

  (testing "fuel-prices.json with an extra unknown metadata field stays accepted by open schema"
    (let [tmp (copy-sample-data!)]
      (try
        (spit (io/file tmp "fuel-prices.json")
              "[{\"effective_from\":\"2025-06-26\",\"petrol\":21507,\"diesel\":19707,\"published_at\":\"2025-06-25\"}]")
        (let [rules (data/load-rules (.getAbsolutePath tmp))]
          (is (= 21507 (:petrol (temporal/board-on-or-before (:fuel-index rules) (LocalDate/parse "2025-06-26"))))))
        (finally
          (delete-tree! tmp))))))
