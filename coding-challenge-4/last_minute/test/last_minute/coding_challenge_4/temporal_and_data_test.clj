(ns last-minute.coding-challenge-4.temporal-and-data-test
  "Descriptive tests for dated board lookup (ADR 0003) and Malli startup validation
  of all seven challenge data files (ADR 0004)."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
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
