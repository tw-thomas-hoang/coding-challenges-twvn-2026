(ns last-minute.coding-challenge-4.ext-data-loader-test
  "Verifies startup loading and Malli validation of committed extension data in data/ext/,
  dated board-on-or-before lookup for vehicle-fit boards and truck-ban GeoJSON features,
  and city-agnostic extension code."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.data :as ext-data]))

(deftest load-ext-data-validates-all-five-files-and-dated-boards
  (let [loaded (ext-data/load-ext-data "data/ext")]
    (testing "wards.csv loads both cities with centroids, bboxes, and ban-zone flags"
      (is (>= (count (:wards loaded)) 24))
      (is (= 2 (count (:cities loaded)))))

    (testing "truck-ban-areas.geojson loads dated polygon features per city via board-on-or-before"
      (is (= 2 (count (:truck-ban-areas loaded))))
      (let [hn-2026 (ext-data/truck-ban-area-on loaded "Hà Nội" "2026-02-01")
            hcmc-2018 (ext-data/truck-ban-area-on loaded "Hồ Chí Minh" "2018-09-01")
            hcmc-2019 (ext-data/truck-ban-area-on loaded "Hồ Chí Minh" "2019-10-01")]
        (is (= "01/2026/QĐ-UBND" (:decision-number hn-2026)))
        (is (= "23/2018/QĐ-UBND" (:decision-number hcmc-2018)))
        (is (= "23/2019/QĐ-UBND" (:decision-number hcmc-2019)))
        (is (instance? java.time.LocalDate (:effective-from hcmc-2019)))
        (is (vector? (:ring hcmc-2019)))))

    (testing "vehicle-fit-boards.json resolves dated boards via core.temporal/board-on-or-before"
      (let [board-2018 (temporal/board-on-or-before (:vehicle-fit-boards loaded)
                                                    (temporal/parse-date "2018-09-01"))
            board-2025 (temporal/board-on-or-before (:vehicle-fit-boards loaded)
                                                    (temporal/parse-date "2025-12-01"))
            board-2026 (temporal/board-on-or-before (:vehicle-fit-boards loaded)
                                                    (temporal/parse-date "2026-02-01"))]
        (is (= "06/2013/QĐ-UBND" (get-in board-2018 [:city-truck-bans "hà nội" :decision-number])))
        (is (= "23/2018/QĐ-UBND" (get-in board-2018 [:city-truck-bans "hồ chí minh" :decision-number])))
        (is (= "23/2019/QĐ-UBND" (get-in board-2025 [:city-truck-bans "hồ chí minh" :decision-number])))
        (is (= "01/2026/QĐ-UBND" (get-in board-2026 [:city-truck-bans "hà nội" :decision-number])))
        (is (= "23/2019/QĐ-UBND" (get-in board-2026 [:city-truck-bans "hồ chí minh" :decision-number])))))

    (testing "promise-policy.json and capacity-hold-policy.json load validated policies"
      (is (= :p90 (get-in loaded [:promise-policy :percentile])))
      (is (= 1.45 (get-in loaded [:promise-policy :calibration-slope])))
      (is (= 900 (get-in loaded [:capacity-hold-policy :hold-duration-s]))))))

(deftest load-ext-data-fails-loudly-on-schema-violation
  (testing "invalid capacity-hold policy throws ex-info from Malli validation"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid capacity-hold-policy"
                          (ext-data/validate-capacity-hold-policy {:hold_duration_s -5})))))

(deftest extension-source-code-contains-no-hardcoded-city-names
  (let [ext-dir (io/file "src/last_minute/coding_challenge_4/ext")
        ;; http_server.clj owns the pre-existing capacity-hold demo fixture and is outside routing scope
        clj-files (->> (.listFiles ext-dir)
                       (filter #(and (.endsWith (.getName ^java.io.File %) ".clj")
                                     (not= "http_server.clj" (.getName ^java.io.File %)))))
        forbidden-re #"(?i)(hà nội|hồ chí minh|hoàn kiếm|bến thành|bến nghé|hanoi|hcmc)"]
    (doseq [^java.io.File f clj-files]
      (let [src (slurp f)]
        (is (nil? (re-find forbidden-re src))
            (str "Hardcoded city name found in " (.getName f)))))))
