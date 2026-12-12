(ns last-minute.coding-challenge-4.cli-and-flush-test
  "Tests brief section 2.7 JSON key order, integer-only wire numbers, live-pipe per-line
  stdout flushing before EOF, caller-relative default ./data resolution, and --trace
  stdout byte-identity. Worked-example coverage lives in `bb test:worked-examples`."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.shell.data :as data]
            [last-minute.coding-challenge-4.shell.stream :as stream])
  (:import [java.io BufferedReader BufferedWriter InputStreamReader OutputStreamWriter PipedInputStream PipedOutputStream StringReader StringWriter]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private sample-rules (data/load-rules "../data"))
(def ^:private read-mapper (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private expected-key-order
  ["order_id" "status" "lane" "chargeable_g" "base" "surcharge" "total"
   "distance_km" "pickup_date" "promised_date" "duplicate" "reason"])

(defn- extract-json-keys [^String json-line]
  (mapv second (re-seq #"\"([a-z_]+)\"\s*:" json-line)))

(deftest oversized-volume-rejects-without-stopping-the-stream-or-booking-capacity
  (let [base {:created_at "2025-06-30"
              :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
              :to {:province "Bình Dương" :district "Thuận An" :ward "Lái Thiêu"}}
        quoted (assoc base :order_id "first-quoted" :weight_g 15000)
        oversized (assoc base :order_id "first-rejected" :weight_g 1500
                             :length_cm Long/MAX_VALUE :width_cm 2 :height_cm 1)
        orders [quoted oversized
                (assoc base :order_id "first-rejected" :weight_g 5000)
                (assoc oversized :order_id "first-quoted")
                (assoc base :order_id "remaining-room" :weight_g 5000)]
        input (str (str/join "\n" (map jsonista/write-value-as-string orders)) "\n")
        sw (StringWriter.)
        first-quote {:order_id "first-quoted" :status "quoted" :lane "SAME_PROVINCE"
                     :chargeable_g 15000 :base 134000 :surcharge 4020 :total 138000
                     :distance_km nil :pickup_date "2025-06-30" :promised_date "2025-07-01"
                     :duplicate false :reason nil}
        first-rejection {:order_id "first-rejected" :status "rejected" :lane nil
                         :chargeable_g nil :base nil :surcharge nil :total nil
                         :distance_km nil :pickup_date nil :promised_date nil
                         :duplicate false :reason "TOO_HEAVY"}
        final-quote {:order_id "remaining-room" :status "quoted" :lane "SAME_PROVINCE"
                     :chargeable_g 5000 :base 54000 :surcharge 1620 :total 56000
                     :distance_km nil :pickup_date "2025-06-30" :promised_date "2025-07-01"
                     :duplicate false :reason nil}]
    ;; A 15-kg booking leaves 5 kg; rejected orders and both duplicates must take no room.
    (when (is (= 5 (stream/process-stream-fast! sample-rules
                                               (BufferedReader. (StringReader. input))
                                               (BufferedWriter. sw))))
      (is (= [first-quote first-rejection
              (assoc first-rejection :duplicate true)
              (assoc first-quote :duplicate true)
              final-quote]
             (mapv #(jsonista/read-value % read-mapper) (str/split-lines (.toString sw))))))))

(deftest wire-json-preserves-brief-key-order-and-integer-numbers
  (let [input (str "{\"order_id\":\"order-0001\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,"
                   "\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},"
                   "\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}\n"
                   "{\"order_id\":\"order-0004\",\"created_at\":\"2025-06-01\",\"weight_g\":1500,"
                   "\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},"
                   "\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}\n")
        sw (StringWriter.)]
    (stream/process-stream-fast! sample-rules
                                 (BufferedReader. (StringReader. input))
                                 (BufferedWriter. sw))
    (let [lines (vec (str/split-lines (.toString sw)))]
      (is (= 2 (count lines)))
      (doseq [line lines]
        (is (= expected-key-order (extract-json-keys line)))
        (is (nil? (re-find #":\s*-?\d+\.\d+" line)) (str "unexpected float in: " line))))))

(deftest live-pipe-flushes-each-quote-before-end-of-input
  (let [in-pipe-out (PipedOutputStream.)
        in-pipe-in (PipedInputStream. in-pipe-out 65536)
        out-pipe-out (PipedOutputStream.)
        out-pipe-in (PipedInputStream. out-pipe-out 65536)
        worker (future
                 (with-open [rdr (BufferedReader. (InputStreamReader. in-pipe-in StandardCharsets/UTF_8))
                             wtr (BufferedWriter. (OutputStreamWriter. out-pipe-out StandardCharsets/UTF_8) 65536)]
                   (stream/process-stream-fast! sample-rules rdr wtr)))
        writer (OutputStreamWriter. in-pipe-out StandardCharsets/UTF_8)
        reader (BufferedReader. (InputStreamReader. out-pipe-in StandardCharsets/UTF_8))
        order-1 "{\"order_id\":\"pipe-1\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}"
        order-2 "{\"order_id\":\"pipe-2\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}"
        order-3 "{\"order_id\":\"pipe-3\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}"]
    (try
      (testing "sending a single complete order line yields its quote before stdin closes"
        (.write writer (str order-1 "\n"))
        (.flush writer)
        (let [line-1 (deref (future (.readLine reader)) 3000 :timeout)]
          (is (not= :timeout line-1) "quote 1 did not flush before EOF")
          (is (= "pipe-1" (:order_id (jsonista/read-value ^String line-1 read-mapper))))))

      (testing "sending a complete order line plus a partial next line still flushes the completed quote before EOF"
        (.write writer (str order-2 "\n" (subs order-3 0 40)))
        (.flush writer)
        (let [line-2 (deref (future (.readLine reader)) 3000 :timeout)]
          (is (not= :timeout line-2) "quote 2 stalled behind partial line 3")
          (is (= "pipe-2" (:order_id (jsonista/read-value ^String line-2 read-mapper))))))

      (testing "completing the third line and closing stdin yields quote 3 cleanly"
        (.write writer (str (subs order-3 40) "\n"))
        (.flush writer)
        (.close writer)
        (let [line-3 (deref (future (.readLine reader)) 3000 :timeout)]
          (is (not= :timeout line-3))
          (is (= "pipe-3" (:order_id (jsonista/read-value ^String line-3 read-mapper)))))
        (is (= 3 (deref worker 3000 :timeout))))
      (finally
        (try (.close writer) (catch Exception _))
        (try (.close reader) (catch Exception _))))))

(deftest cli-handles-empty-stdin-default-data-folder-and-trace-byte-identity
  (let [run-sh (.getCanonicalPath (io/file "run.sh"))
        tmp-dir (.toFile (Files/createTempDirectory "cc4-cli-test-" (make-array FileAttribute 0)))
        data-copy (io/file tmp-dir "data")]
    (try
      (.mkdirs data-copy)
      (doseq [f ["fees.json" "provinces.json" "regions.json"
                 "fuel-prices.json" "capacity.json" "mapping.csv" "roads.json"]]
        (io/copy (io/file "../data" f) (io/file data-copy f)))

      (testing "empty stdin produces zero stdout lines and exit 0"
        (let [pb (doto (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String [run-sh]))
                   (.directory tmp-dir))
              proc (.start pb)]
          (.close (.getOutputStream proc))
          (let [out (slurp (.getInputStream proc) :encoding "UTF-8")
                code (.waitFor proc)]
            (is (zero? code))
            (is (= "" out)))))

      (testing "invoking ./run.sh with no data-dir argument uses ./data in caller working directory and --trace keeps stdout byte-identical"
        (let [sample-order "{\"order_id\":\"cwd-1\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,\"from\":{\"ward\":\"Phú Cường\",\"district\":\"Thủ Dầu Một\",\"province\":\"Bình Dương\"},\"to\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}}\n"
              trace-file (io/file tmp-dir "trace.jsonl")
              run-once (fn [args]
                         (let [pb (doto (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String (cons run-sh args)))
                                    (.directory tmp-dir))
                               proc (.start pb)]
                           (with-open [w (OutputStreamWriter. (.getOutputStream proc) StandardCharsets/UTF_8)]
                             (.write w sample-order))
                           {:out (slurp (.getInputStream proc) :encoding "UTF-8")
                            :err (slurp (.getErrorStream proc) :encoding "UTF-8")
                            :code (.waitFor proc)}))
              plain (run-once [])
              traced (run-once ["--trace" (.getAbsolutePath trace-file)])]
          (is (zero? (:code plain)) (:err plain))
          (is (zero? (:code traced)) (:err traced))
          (is (= (:out plain) (:out traced)))
          (is (= 1 (count (str/split-lines (slurp trace-file)))))))
      (finally
        (doseq [f (reverse (file-seq tmp-dir))]
          (.delete ^java.io.File f))))))
