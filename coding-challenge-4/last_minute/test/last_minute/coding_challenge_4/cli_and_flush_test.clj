(ns last-minute.coding-challenge-4.cli-and-flush-test
  "Tests brief section 2.7 JSON key order, integer-only wire numbers, live-pipe per-line
  stdout flushing before EOF, caller-relative default ./data resolution, and --trace
  stdout byte-identity. Worked-example coverage lives in `bb test:worked-examples`."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.shell.data :as data]
            [last-minute.coding-challenge-4.shell.stream :as stream])
  (:import [java.io BufferedReader BufferedWriter InputStreamReader OutputStreamWriter PipedInputStream PipedOutputStream StringReader StringWriter]
           [java.lang ProcessBuilder$Redirect]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.concurrent TimeUnit]))

(def ^:private sample-rules (data/load-rules "../data"))
(def ^:private read-mapper (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private expected-key-order
  ["order_id" "status" "lane" "chargeable_g" "base" "surcharge" "total"
   "distance_km" "pickup_date" "promised_date" "duplicate" "reason"])

(defn- extract-json-keys [^String json-line]
  (mapv second (re-seq #"\"([a-z_]+)\"\s*:" json-line)))

(deftest legal-numeric-tokens-preserve-rejection-precedence-replay-and-stream-progress
  (let [giant (str "1" (apply str (repeat 1000 "0")))
        address "{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"}"
        order (fn [id date weight dimensions]
                (str "{\"order_id\":\"" id "\",\"created_at\":\"" date
                     "\",\"from\":" address ",\"to\":" address
                     ",\"weight_g\":" weight dimensions "}"))
        day "2025-06-30"
        orders [(order "book" day "15000" "")
                (order "no-board" "2025-06-25" giant "")
                (order "reject" day giant "")
                (order "reject" day "1" ",\"length_cm\":1e2147483647")
                (order "book" day "1e2147483647" "")
                (order "compact" day "1e2147483647" "")
                (order "fraction" day "1e-2147483648" "")
                (order "fraction-tail" day (str giant ".01") "")
                (order "array" day (str "[" giant "]") "")
                (order "partial" day giant ",\"length_cm\":1e2147483647")
                (order "volume" day "1" (str ",\"length_cm\":" giant ",\"width_cm\":1,\"height_cm\":1"))
                (order "zero" day "0e2147483647" "")
                (order "exact-fit" day "500000e-2" "")]
        ;; A 15 kg booking leaves 5 kg. Rejections and replays leave the same room.
        booked {:order_id "book" :status "quoted" :lane "LOCAL" :chargeable_g 15000
                :base 99000 :surcharge 2970 :total 102000 :distance_km nil
                :pickup_date day :promised_date day :duplicate false :reason nil}
        rejected (fn [id reason]
                   {:order_id id :status "rejected" :lane nil :chargeable_g nil :base nil
                    :surcharge nil :total nil :distance_km nil :pickup_date nil
                    :promised_date nil :duplicate false :reason reason})
        too-heavy (rejected "reject" "TOO_HEAVY")
        expected [booked
                  (rejected "no-board" "NO_PRICE_BOARD")
                  too-heavy
                  (assoc too-heavy :duplicate true)
                  (assoc booked :duplicate true)
                  (rejected "compact" "TOO_HEAVY")
                  (rejected "fraction" "BAD_WEIGHT")
                  (rejected "fraction-tail" "BAD_WEIGHT")
                  (rejected "array" "BAD_WEIGHT")
                  (rejected "partial" "BAD_DIMENSIONS")
                  (rejected "volume" "TOO_HEAVY")
                  (rejected "zero" "BAD_WEIGHT")
                  (assoc booked :order_id "exact-fit" :chargeable_g 5000
                                :base 39000 :surcharge 1170 :total 40000)]
        input (str/join "\n" orders)]
    (doseq [traced? [false true]]
      (testing (str "traced output = " traced?)
        (let [rdr (BufferedReader. (StringReader. input))
              quotes (StringWriter.)
              wtr (BufferedWriter. quotes)
              traces (StringWriter.)
              count-out (if traced?
                          (stream/process-stream-traced! sample-rules rdr wtr (BufferedWriter. traces))
                          (stream/process-stream-fast! sample-rules rdr wtr))]
          (is (= (count expected) count-out))
          (is (= expected (mapv #(jsonista/read-value % read-mapper)
                                (str/split-lines (str quotes))))))))))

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

(deftest large-prices-follow-the-brief-and-reach-json-as-exact-integers
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-money-test-"
                                                   (make-array FileAttribute 0)))
        input (str (jsonista/write-value-as-string
                    {:order_id "large-price" :created_at "2025-06-30" :weight_g 2200
                     :from {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
                     :to {:province "Hồ Chí Minh" :district "Quận 1" :ward "Bến Nghé"}})
                   "\n")
        original-fees (jsonista/read-value (io/file "../data/fees.json") read-mapper)
        original-fuel (jsonista/read-value (io/file "../data/fuel-prices.json") read-mapper)
        largest Long/MAX_VALUE]
    (try
      (doseq [f ["provinces.json" "regions.json" "capacity.json" "mapping.csv" "roads.json"]]
        (io/copy (io/file "../data" f) (io/file tmp-dir f)))
      ;; Expected amounts follow brief 2.2 steps 2–4. The weight and addresses stay fixed
      ;; so each data change isolates a pricing boundary without changing dispatch.
      (doseq [[label fee-changes lane-changes diesel expected]
              [["control" {} {} 19707 [45000 1350 46000]]
               ["one started extra block with a large block size"
                {:extra_block_g largest} {} 19707 [35000 1050 36000]]
               ["fuel cap applies after two full steps"
                {:surcharge_percent_per_step largest} {} 20000 [45000 6750 52000]]
               ["surcharge numerator exceeds long before division"
                {} {:first_block 4000000000000000000} 19707
                [4000000000000015000 120000000000000450 4120000000000015000]]
               ["total below the limit rounds down despite the large rounding offset"
                {:cap_percent 0} {:first_block 9223372036854775407 :per_extra_block 0} 19707
                [9223372036854775407 0 9223372036854775000]]
               ["extra-block fees alone exceed long"
                {:cap_percent 0} {:per_extra_block largest} 19707
                [27670116110564357421N 0 27670116110564357000N]]
               ["first fee plus extra fees exceeds long"
                {:cap_percent 0} {:first_block largest} 19707
                [9223372036854790807N 0 9223372036854791000N]]
               ["surcharge itself exceeds long"
                {:cap_percent 300 :surcharge_percent_per_step 300} {:first_block 4000000000000000000} 19707
                [4000000000000015000 12000000000000045000N 16000000000000060000N]]
               ["base and surcharge each fit, but their sum exceeds long"
                {} {:first_block 9000000000000000000} 19707
                [9000000000000015000 270000000000000450 9270000000000015000N]]
               ["base fits, but rounding up exceeds long"
                {:cap_percent 0} {:first_block largest :per_extra_block 0} 19707
                [9223372036854775807 0 9223372036854776000N]]]]
        (testing label
          (jsonista/write-value (io/file tmp-dir "fees.json")
                                (-> original-fees
                                    (merge fee-changes)
                                    (update-in [:lanes :SAME_REGION] merge lane-changes)))
          (jsonista/write-value (io/file tmp-dir "fuel-prices.json")
                                (assoc-in original-fuel [0 :diesel] diesel))
          (let [rules (data/load-rules (.getAbsolutePath tmp-dir))
                sw (StringWriter.)]
            (is (= ["quoted" expected true]
                   (do
                     (stream/process-stream-fast! rules (BufferedReader. (StringReader. input))
                                                  (BufferedWriter. sw))
                     (let [quote (jsonista/read-value (str sw) read-mapper)
                           amounts (mapv quote [:base :surcharge :total])]
                       [(:status quote) amounts (every? integer? amounts)])))))))
      (finally
        (doseq [f (reverse (file-seq tmp-dir))]
          (.delete ^java.io.File f))))))

(deftest order-id-beyond-jackson-default-limit-does-not-stop-following-orders
  (let [id (.repeat "x" 21000000)
        suffix (str "\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,"
                    "\"from\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"},"
                    "\"to\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"}}\n")
        input (str "{\"order_id\":\"" id suffix "{\"order_id\":\"following" suffix)
        output (StringWriter.)]
    (is (= 2 (stream/process-stream-fast! sample-rules
                                         (BufferedReader. (StringReader. input))
                                         (BufferedWriter. output))))
    (with-open [reader (BufferedReader. (StringReader. (str output)))]
      (let [first-line (.readLine reader)
            second-quote (jsonista/read-value ^String (.readLine reader) read-mapper)]
        (is (true? (= id (:order_id (stream/read-json-line first-line)))))
        (is (str/includes? first-line "\"status\":\"quoted\""))
        (is (= ["following" "quoted" false]
               ((juxt :order_id :status :duplicate) second-quote)))
        (is (nil? (.readLine reader)))))))

(defn- engine-command [& args]
  (into [(.getPath (io/file (System/getProperty "java.home") "bin" "java"))
         "-jar" (.getCanonicalPath (io/file "target" "last-minute-engine.jar"))
         (.getCanonicalPath (io/file "../data"))]
        args))

(defn- await-cli [^Process process]
  (let [exited? (.waitFor process 10 TimeUnit/SECONDS)]
    (when-not exited?
      (.destroyForcibly process)
      (.waitFor process))
    {:exited? exited?
     :code (.exitValue process)
     :err (slurp (.getErrorStream process) :encoding "UTF-8")}))

(deftest cli-output-failure-exits-without-waiting-for-stdin-eof
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-output-failure-"
                                                  (make-array FileAttribute 0)))
        input (str "{\"order_id\":\"" (.repeat "x" 4096)
                   "\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,"
                   "\"from\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"},"
                   "\"to\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"}}\n")]
    (try
      (doseq [traced? [false true]
              failure [:broken-pipe :full-file]]
        (testing (str failure ", traced = " traced?)
          (let [command (apply engine-command (if traced? ["--trace" "stderr"] []))
                command (if (= failure :full-file)
                          (into ["/bin/sh" "-c" "ulimit -f 1; trap '' XFSZ; exec \"$@\"" "cc4-full-file"]
                                command)
                          command)
                builder (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String command))
                _ (when (= failure :full-file)
                    (.redirectOutput builder (io/file tmp-dir "full-output")))
                process (.start builder)]
            (try
              (when (= failure :broken-pipe)
                (.close (.getInputStream process)))
              (.write (.getOutputStream process) (.getBytes input StandardCharsets/UTF_8))
              (.flush (.getOutputStream process))
              ;; Keep stdin open: a failed stdout must not wait for another order.
              (let [{:keys [exited? code err]} (await-cli process)]
                (is exited? "stdout failure waited for stdin EOF")
                (is (= 1 code) err)
                (is (str/includes? err "Output stream failed") err))
              (finally
                (.close (.getOutputStream process))
                (.destroyForcibly process))))))
      (finally
        (doseq [f (reverse (file-seq tmp-dir))]
          (.delete ^java.io.File f))))))

(deftest cli-rejects-trace-aliases-before-truncating-stdin-or-stdout
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-trace-alias-"
                                                  (make-array FileAttribute 0)))
        source (io/file tmp-dir "orders.jsonl")
        output (io/file tmp-dir "quotes.jsonl")
        input (str "{\"order_id\":\"preserved\",\"created_at\":\"2025-06-30\",\"weight_g\":1500,"
                   "\"from\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"},"
                   "\"to\":{\"province\":\"Bình Dương\",\"district\":\"Thủ Dầu Một\"}}\n")
        sentinel "existing stdout must survive\n"]
    (try
      (doseq [stream [:stdin :stdout]
              alias [:direct :symlink :hardlink :descriptor]]
        (testing (str stream " via " alias)
          (spit source input :encoding "UTF-8")
          (spit output sentinel :encoding "UTF-8")
          (let [protected (if (= stream :stdin) source output)
                link (io/file tmp-dir (str (name stream) "-" (name alias)))
                trace (case alias
                        :direct protected
                        :symlink (do (Files/createSymbolicLink (.toPath link) (.toPath protected)
                                                              (make-array FileAttribute 0))
                                     link)
                        :hardlink (do (Files/createLink (.toPath link) (.toPath protected)) link)
                        :descriptor (io/file "/dev/fd" (if (= stream :stdin) "0" "1")))
                builder (doto (ProcessBuilder. ^"[Ljava.lang.String;"
                                                (into-array String (engine-command "--trace" (.getPath trace))))
                          (.redirectInput source)
                          (.redirectOutput (ProcessBuilder$Redirect/appendTo output)))
                process (.start builder)
                {:keys [exited? code err]} (await-cli process)]
            (is exited? err)
            (is (= 1 code) err)
            (is (str/includes? err "--trace must not alias stdin or stdout") err)
            (is (= input (slurp source :encoding "UTF-8")))
            (is (= sentinel (slurp output :encoding "UTF-8"))))))
      (testing "an independent new trace file remains usable"
        (let [trace (io/file tmp-dir "new-trace.jsonl")
              builder (doto (ProcessBuilder. ^"[Ljava.lang.String;"
                                              (into-array String (engine-command "--trace" (.getPath trace))))
                        (.redirectInput source)
                        (.redirectOutput output))
              process (.start builder)
              {:keys [exited? code err]} (await-cli process)]
          (is exited? err)
          (is (zero? code) err)
          (is (= ["preserved" "quoted"]
                 ((juxt :order_id :status)
                  (jsonista/read-value (slurp output :encoding "UTF-8") read-mapper))))
          (is (= "preserved" (:order_id (jsonista/read-value (slurp trace :encoding "UTF-8") read-mapper))))
          (is (= input (slurp source :encoding "UTF-8")))))
      (testing "unsupported identity discovery fails closed only for file traces"
        (doseq [trace [nil "stderr" (.getPath (io/file tmp-dir "unsupported-trace.jsonl"))]]
          (let [command (apply engine-command (if trace ["--trace" trace] []))
                command (into [(first command) "-Dos.name=Unsupported"] (rest command))
                builder (doto (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String command))
                          (.redirectInput source)
                          (.redirectOutput output))
                process (.start builder)
                {:keys [exited? code err]} (await-cli process)]
            (is exited? err)
            (if (and trace (not= trace "stderr"))
              (do
                (is (= 1 code) err)
                (is (str/includes? err "Cannot identify stdin/stdout safely") err)
                (is (not (.exists (io/file trace)))))
              (do
                (is (zero? code) err)
                (is (= "preserved"
                       (:order_id (jsonista/read-value (slurp output :encoding "UTF-8") read-mapper)))))))))
      (finally
        (doseq [f (reverse (file-seq tmp-dir))]
          (.delete ^java.io.File f))))))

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

(deftest cli-road-threshold-changes-active-fuel-and-hub-without-repricing-or-rebooking
  (let [dong-nai {:province "Đồng Nai" :ward "Trấn Biên"}
        ho-chi-minh {:province "Hồ Chí Minh" :ward "Sài Gòn"}
        before {:order_id "before" :created_at "2025-08-31" :weight_g 1500
                :from dong-nai :to ho-chi-minh}
        active (assoc before :order_id "active" :created_at "2025-09-01")
        orders [before active
                (assoc active :from ho-chi-minh :to dong-nai)
                (assoc active :order_id "fill" :weight_g 98500)]
        input (str (str/join "\n" (map jsonista/write-value-as-string orders)) "\n")
        before-quote {:order_id "before" :status "quoted" :lane "SAME_REGION"
                      :chargeable_g 1500 :base 35000 :surcharge 2100 :total 37000
                      :distance_km nil :pickup_date "2025-08-31" :promised_date "2025-09-02"
                      :duplicate false :reason nil}
        active-truck (assoc before-quote :order_id "active" :distance_km 35
                            :pickup_date "2025-09-01" :promised_date "2025-09-03")
        active-motorbike (assoc active-truck :surcharge 1050 :total 36000)
        fill-truck (assoc active-truck :order_id "fill" :chargeable_g 98500
                          :base 1005000 :surcharge 60300 :total 1065000)
        fill-rejected {:order_id "fill" :status "rejected" :lane nil :chargeable_g nil
                       :base nil :surcharge nil :total nil :distance_km nil
                       :pickup_date nil :promised_date nil :duplicate false :reason "TOO_HEAVY"}
        run-sh (.getCanonicalPath (io/file "run.sh"))
        tmp-dir (.toFile (Files/createTempDirectory "cc4-road-threshold-test-"
                                                    (make-array FileAttribute 0)))
        data-copy (io/file tmp-dir "replacement-data")
        roads-file (io/file data-copy "roads.json")]
    (try
      (.mkdir data-copy)
      (doseq [f ["fees.json" "provinces.json" "regions.json"
                 "fuel-prices.json" "capacity.json" "mapping.csv" "roads.json"]]
        (io/copy (io/file "../data" f) (io/file data-copy f)))
      (let [roads (jsonista/read-value (slurp roads-file :encoding "UTF-8") read-mapper)]
        ;; The first truck and the final parcel exactly fill the 100 kg hub on September 1.
        ;; Rebooking the replay would push the final parcel to the following day.
        (doseq [[limit active-quote last-quote] [[35 active-motorbike fill-rejected]
                                                [34 active-truck fill-truck]]]
          (testing (str "motorbike_max_km = " limit)
            (spit roads-file (jsonista/write-value-as-string (assoc roads :motorbike_max_km limit))
                  :encoding "UTF-8")
            (let [{:keys [exit out err]} (sh/sh run-sh (.getPath data-copy)
                                                :dir tmp-dir :in input :in-enc "UTF-8" :out-enc "UTF-8")]
              (is (zero? exit) err)
              (is (= [before-quote active-quote (assoc active-quote :duplicate true) last-quote]
                     (mapv #(jsonista/read-value % read-mapper) (str/split-lines out))))))))
      (finally
        (doseq [f (reverse (file-seq tmp-dir))]
          (.delete ^java.io.File f))))))
