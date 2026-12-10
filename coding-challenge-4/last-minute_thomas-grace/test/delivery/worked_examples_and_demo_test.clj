(ns delivery.worked-examples-and-demo-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.normalize :as norm]
            [delivery.core.trace :as trace]
            [delivery.shell.data :as data]
            [jsonista.core :as jsonista])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time LocalDate]
           [java.util HashMap]))

(def ^:private rules (data/load-rules "../data"))
(def ^:private read-mapper (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(deftest all-worked-examples-and-trace-fidelity-test
  (let [blocks (jsonista/read-value (io/file "../examples/worked-examples.json") read-mapper)]
    (is (= 19 (count blocks)))
    (doseq [{:keys [name orders expected]} blocks]
      (testing (str "Worked example block: " name)
        (let [parsed (mapv norm/parse-order orders)
              actual-pure (dispatch/quote-orders-pure rules parsed)
              explained (trace/explain-orders rules parsed)
              actual-traced (mapv :quote explained)
              quote-by-line (HashMap.)]
          (is (= expected actual-pure))
          (is (= expected actual-traced))
          (doseq [{:keys [quote trace]} explained]
            (when (not (:duplicate trace))
              (.put quote-by-line (long (:line trace)) quote))
            (is (nil? (trace/verify-trace-entry rules quote-by-line quote trace)))))))))

(deftest wire-quote-and-trace-maps-never-leak-domain-values-test
  (testing "Every quote and trace value is a JSON scalar; domain records and LocalDate stay inside core"
    (let [leaky? (fn leak [x]
                   (cond
                     (or (record? x) (instance? LocalDate x)) true
                     (map? x) (boolean (some leak (vals x)))
                     (sequential? x) (boolean (some leak x))
                     :else false))
          base {:created_at "2025-06-30" :weight_g 15000
                :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
          ;; quoted, slipped across merger, duplicate replay, and TOO_HEAVY rejection shapes
          explained (trace/explain-orders
                     rules
                     (mapv norm/parse-order
                          [(assoc base :order_id "leak-a")
                           (assoc base :order_id "leak-b")
                           (assoc base :order_id "leak-a" :weight_g 99999)
                           (assoc base :order_id "leak-heavy" :weight_g 20001)]))]
      (doseq [{:keys [quote trace]} explained]
        (is (not (leaky? quote)))
        (is (not (leaky? trace)))))))

(deftest malli-startup-guard-rejects-malformed-data-test
  (testing "Missing data file fails loudly at startup"
    (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Required data file not found"
                          (data/load-rules "/nonexistent/path/to/data"))))

  (testing "Malformed fees.json fails loudly with Malli schema error"
    (let [tmp-dir (.toFile (Files/createTempDirectory "delivery-malli-test" (make-array FileAttribute 0)))]
      (try
        (doseq [f ["provinces.json" "regions.json" "fuel-prices.json" "capacity.json" "roads.json" "mapping.csv"]]
          (io/copy (io/file "../data" f) (io/file tmp-dir f)))
        (spit (io/file tmp-dir "fees.json") "{\"first_block_g\": 1000}")
        (is (thrown-with-msg? clojure.lang.ExceptionInfo #"Invalid data file fees\.json"
                              (data/load-rules (.getAbsolutePath tmp-dir))))
        (finally
          (doseq [f (.listFiles tmp-dir)] (.delete f))
          (.delete tmp-dir))))))

(deftest demo-five-non-happy-paths-walkthrough-test
  (testing "Automated demo check covers merger slip, full hub, changed-payload dup, indirect route, and rejection"
    (let [demo-orders
          [{:order_id "demo-fill" :created_at "2025-06-30" :weight_g 15000
            :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
            :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
           {:order_id "demo-merger-slip" :created_at "2025-06-30" :weight_g 15000
            :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
            :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
           {:order_id "demo-merger-slip" :created_at "2025-06-30" :weight_g 99999
            :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
            :to {:ward "Hoàn Kiếm" :district "Hoàn Kiếm" :province "Hà Nội"}}
           {:order_id "demo-indirect-route" :created_at "2025-09-08" :weight_g 1000
            :from {:ward "Bình Phước" :province "Đồng Nai"}
            :to {:ward "Trấn Biên" :province "Đồng Nai"}}
           {:order_id "demo-no-route" :created_at "2025-09-08" :weight_g 1000
            :from {:ward "Phú Quốc" :province "An Giang"}
            :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}]
          explained (trace/explain-orders rules (mapv norm/parse-order demo-orders))
          quote-by-line (HashMap.)]
      (doseq [{:keys [quote trace]} explained]
        (when (not (:duplicate trace))
          (.put quote-by-line (long (:line trace)) quote))
        (is (nil? (trace/verify-trace-entry rules quote-by-line quote trace))))
      ;; 1. Merger-crossing slip
      (let [tr (:trace (nth explained 1))]
        (is (true? (:crossed_merger tr)))
        (is (= ["motorbike" "bình dương"] (:order_hub tr)))
        (is (= ["motorbike" "hồ chí minh"] (:hub tr)))
        (is (= "2025-06-01" (:order_capacity_board_date tr)))
        (is (= "2025-07-01" (:pickup_capacity_board_date tr)))
        (is (= 1 (count (:slipped_days tr)))))
      ;; 2. Duplicate with changed payload
      (let [tr (:trace (nth explained 2))]
        (is (true? (:duplicate tr)))
        (is (= 2 (:duplicate_of_line tr)))
        (is (true? (:payload_changed tr))))
      ;; 3. Indirect route (110 km < 120 km direct)
      (let [tr (:trace (nth explained 3))]
        (is (= 110 (:distance_km tr)))
        (is (= ["bình phước" "bình dương" "đồng nai"] (:shortest_path tr))))
      ;; 4. Rejection with fired check
      (let [tr (:trace (nth explained 4))]
        (is (= "rejected" (:status tr)))
        (is (= "NO_ROUTE" (:reason tr)))
        (is (= "depot_shortest_path" (:fired_check tr)))))))
