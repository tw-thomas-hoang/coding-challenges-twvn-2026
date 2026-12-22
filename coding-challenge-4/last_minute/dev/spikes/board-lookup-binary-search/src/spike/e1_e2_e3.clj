(ns spike.e1-e2-e3
  (:require [charred.api :as charred]
            [clj-async-profiler.core :as prof]
            [clojure.core.async :as async]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [criterium.core :as crit]
            [jsonista.core :as jsonista]
            [spike.engine :as eng])
  (:import [java.io BufferedReader BufferedWriter ByteArrayOutputStream FileInputStream InputStreamReader OutputStreamWriter]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.time LocalDate]
           [java.util HexFormat]
           [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(defn read-order-lines [path]
  (let [file (io/file (or path "../../../../load/orders-1m.jsonl.gz"))]
    (if (str/ends-with? (.getName file) ".gz")
      (with-open [stream (GZIPInputStream. (io/input-stream file))
                  reader (io/reader stream :encoding "UTF-8")]
        (vec (take 100000 (line-seq reader))))
      (with-open [reader (io/reader file :encoding "UTF-8")]
        (vec (line-seq reader))))))

(defn sha256-bytes ^String [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.formatHex (HexFormat/of) (.digest md bs))))

(defn linear-lookup [boards ^String date-str]
  (->> boards
       (filter #(<= (compare (:effective_from %) date-str) 0))
       (sort-by :effective_from)
       last))

(defn run-e1 []
  (println "\n================ E1: BOARD LOOKUP ================")
  ;; 1. test.check correctness against linear scan
  (let [base-date (LocalDate/of 2025 1 1)
        gen-date (gen/fmap #(.toString (.plusDays base-date (long %))) (gen/choose 0 400))
        gen-boards (gen/fmap
                    (fn [ds]
                      (mapv (fn [d] {:effective_from d :val (hash d)}) (distinct ds)))
                    (gen/not-empty (gen/vector gen-date 1 30)))
        prop-eq (prop/for-all [boards gen-boards
                               qdates (gen/vector gen-date 1 20)]
                  (let [smap (eng/make-sorted-map-boards boards)
                        vbd (eng/make-vec-boards boards)
                        didx (eng/make-day-index-boards boards "2026-03-01")]
                    (every? (fn [qd]
                              (let [exp (linear-lookup boards qd)]
                                (and (= exp (eng/lookup-sorted-map smap qd))
                                     (= exp (eng/lookup-vec-bsearch vbd qd))
                                     (= exp (eng/lookup-day-index didx qd)))))
                            qdates)))
        tc-res (tc/quick-check 500 prop-eq :seed 42)]
    (println "E1 test.check (500 trials, seed 42):" tc-res)
    (assert (:pass? tc-res)))

  ;; 2. Criterium benchmarks: realistic 4-board fuel set AND 64-board stress set
  (doseq [[label nboards] [["4-boards (realistic fuel)" 4]
                           ["64-boards (scaled)" 64]]]
    (let [base (LocalDate/of 2025 1 1)
          boards (mapv (fn [i] {:effective_from (.toString (.plusDays base (* i 5))) :val i})
                       (range nboards))
          smap (eng/make-sorted-map-boards boards)
          vbd (eng/make-vec-boards boards)
          didx (eng/make-day-index-boards boards "2026-06-01")
          qdate "2025-11-11"]
      (println (str "\n--- E1 Criterium: " label " (query=" qdate ") ---"))
      (doseq [[name f] [["sorted-map+rsubseq" #(eng/lookup-sorted-map smap qdate)]
                        ["vec+Arrays/binarySearch" #(eng/lookup-vec-bsearch vbd qdate)]
                        ["precomputed-day-HashMap" #(eng/lookup-day-index didx qdate)]]]
        (let [res (crit/quick-benchmark (f) {})
              mean-ns (* 1e9 (first (:mean res)))
              lo-ns (* 1e9 (first (:lower-q res)))
              hi-ns (* 1e9 (first (:upper-q res)))]
          (printf "  %-26s mean=%.1f ns  (IQR %.1f - %.1f ns)\n" name mean-ns lo-ns hi-ns)
          (flush))))))

(defn run-e3 [slice-path data-dir]
  (println "\n================ E3: JSON CHARRED VS JSONISTA ================")
  ;; Whole-number rule matrix
  (let [cases [["1500" "{\"weight_g\":1500}" 1500]
               ["1500.0" "{\"weight_g\":1500.0}" 1500]
               ["1.5" "{\"weight_g\":1.5}" nil]
               ["\"1500\"" "{\"weight_g\":\"1500\"}" nil]
               ["true" "{\"weight_g\":true}" nil]
               ["null" "{\"weight_g\":null}" nil]
               ["0" "{\"weight_g\":0}" nil]
               ["-1" "{\"weight_g\":-1}" nil]
               ["1e3" "{\"weight_g\":1e3}" 1000]
               ["1500.0000000000000001" "{\"weight_g\":1500.0000000000000001}" nil]]]
    (println "Whole-number rule matrix (expected vs charred(:bigdec true) vs jsonista(:bigdecimals true) vs jsonista(default double)):")
    (let [j-double (jsonista/object-mapper {:decode-key-fn true})]
      (doseq [[label raw exp] cases]
        (let [c-val (:weight_g (eng/charred-read raw))
              j-val (:weight_g (eng/jsonista-read raw))
              jd-val (:weight_g (jsonista/read-value raw j-double))
              c-res (eng/parse-pos-whole c-val)
              j-res (eng/parse-pos-whole j-val)
              jd-res (eng/parse-pos-whole jd-val)]
          (printf "  %-22s exp=%-5s charred=%-5s(%s) jsonista-bd=%-5s(%s) jsonista-dbl=%-5s(%s)\n"
                  label (pr-str exp) (pr-str c-res) (if (some? c-val) (.getSimpleName (class c-val)) "nil")
                  (pr-str j-res) (if (some? j-val) (.getSimpleName (class j-val)) "nil")
                  (pr-str jd-res) (if (some? jd-val) (.getSimpleName (class jd-val)) "nil"))))))

  ;; 5 alternating A/B runs on 100k slice (full engine parse+price+dispatch+encode)
  (let [rules (eng/load-rules data-dir)
        lines (read-order-lines slice-path)
        run-once (fn [read-fn write-fn]
                   (let [baos (ByteArrayOutputStream. (* 100000 180))
                         t0 (System/nanoTime)]
                     (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
                       (let [state (eng/make-fast-state)
                             ^java.util.HashMap seen (:seen state)]
                         (doseq [^String line lines]
                           (let [order (read-fn line)
                                 oid (:order_id order)
                                 ^String out (or (.get seen oid)
                                                 (eng/dispatch-fast! rules state (eng/prepare-order rules order) write-fn))]
                             (.write wtr out)
                             (.newLine wtr)))
                         (.flush wtr)))
                     (let [ms (/ (- (System/nanoTime) t0) 1e6)
                           bs (.toByteArray baos)]
                       {:ms ms :bytes (alength bs) :sha (sha256-bytes bs)})))
        ;; Warmup 2 runs each
        _ (dotimes [_ 2]
            (run-once eng/charred-read eng/charred-write)
            (run-once eng/jsonista-read eng/jsonista-write))
        trials (for [i (range 5)]
                 (let [c (run-once eng/charred-read eng/charred-write)
                       j (run-once eng/jsonista-read eng/jsonista-write)]
                   (printf "  trial %d: charred=%.1f ms (sha=%s) | jsonista=%.1f ms (sha=%s)\n"
                           (inc i) (:ms c) (subs (:sha c) 0 12) (:ms j) (subs (:sha j) 0 12))
                   (flush)
                   (assert (= (:sha c) (:sha j)) "Parser output bytes differ")
                   {:charred (:ms c) :jsonista (:ms j) :c-sha (:sha c) :j-sha (:sha j)}))
        c-sorted (sort (map :charred trials))
        j-sorted (sort (map :jsonista trials))]
    (printf "  CHARRED  100k full-engine: median=%.1f ms  range=[%.1f, %.1f] ms\n"
            (nth c-sorted 2) (first c-sorted) (last c-sorted))
    (printf "  JSONISTA 100k full-engine: median=%.1f ms  range=[%.1f, %.1f] ms\n"
            (nth j-sorted 2) (first j-sorted) (last j-sorted))))

(defn run-seq [rules lines read-fn write-fn]
  (let [baos (ByteArrayOutputStream. (* 100000 180))
        t0 (System/nanoTime)]
    (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
      (let [state (eng/make-fast-state)
            ^java.util.HashMap seen (:seen state)]
        (doseq [^String line lines]
          (let [order (read-fn line)
                oid (:order_id order)
                ^String out (or (.get seen oid)
                                (eng/dispatch-fast! rules state (eng/prepare-order rules order) write-fn))]
            (.write wtr out)
            (.newLine wtr)))
        (.flush wtr)))
    (let [ms (/ (- (System/nanoTime) t0) 1e6)
          bs (.toByteArray baos)]
      {:ms ms :sha (sha256-bytes bs)})))

(defn run-pipeline-unbatched [rules lines read-fn write-fn nworkers]
  (let [baos (ByteArrayOutputStream. (* 100000 180))
        t0 (System/nanoTime)
        in-ch (async/chan 1024)
        out-ch (async/chan 1024)
        xf (map (fn [^String line]
                  (let [order (read-fn line)]
                    (eng/prepare-order rules order))))]
    (async/pipeline nworkers out-ch xf in-ch)
    (let [feeder (future
                   (doseq [line lines]
                     (async/>!! in-ch line))
                   (async/close! in-ch))]
      (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
        (let [state (eng/make-fast-state)]
          (loop []
            (when-let [prep (async/<!! out-ch)]
              (let [^String out (eng/dispatch-fast! rules state prep write-fn)]
                (.write wtr out)
                (.newLine wtr))
              (recur)))
          (.flush wtr)))
      @feeder)
    (let [ms (/ (- (System/nanoTime) t0) 1e6)
          bs (.toByteArray baos)]
      {:ms ms :sha (sha256-bytes bs)})))

(defn run-pipeline-batched [rules lines read-fn write-fn nworkers batch-size]
  (let [baos (ByteArrayOutputStream. (* 100000 180))
        t0 (System/nanoTime)
        in-ch (async/chan 32)
        out-ch (async/chan 32)
        xf (map (fn [batch]
                  (mapv (fn [^String line]
                          (eng/prepare-order rules (read-fn line)))
                        batch)))]
    (async/pipeline nworkers out-ch xf in-ch)
    (let [feeder (future
                   (doseq [batch (partition-all batch-size lines)]
                     (async/>!! in-ch (vec batch)))
                   (async/close! in-ch))]
      (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
        (let [state (eng/make-fast-state)]
          (loop []
            (when-let [preps (async/<!! out-ch)]
              (doseq [prep preps]
                (let [^String out (eng/dispatch-fast! rules state prep write-fn)]
                  (.write wtr out)
                  (.newLine wtr)))
              (recur)))
          (.flush wtr)))
      @feeder)
    (let [ms (/ (- (System/nanoTime) t0) 1e6)
          bs (.toByteArray baos)]
      {:ms ms :sha (sha256-bytes bs)})))

(defn run-e2 [slice-path data-dir]
  (println "\n================ E2: SEQUENTIAL VS CORE.ASYNC PIPELINE ================")
  (let [rules (eng/load-rules data-dir)
        lines (read-order-lines slice-path)
        nworkers (max 2 (min 4 (.availableProcessors (Runtime/getRuntime))))
        ;; Pre-warm shortest-route cache once so worker threads only read cached distances (no HashMap race)
        _ (run-seq rules lines eng/jsonista-read eng/jsonista-write)
        _ (run-pipeline-batched rules lines eng/jsonista-read eng/jsonista-write nworkers 256)
        _ (run-pipeline-unbatched rules lines eng/jsonista-read eng/jsonista-write nworkers)
        trials (for [i (range 5)]
                 (let [s (run-seq rules lines eng/jsonista-read eng/jsonista-write)
                       u (run-pipeline-unbatched rules lines eng/jsonista-read eng/jsonista-write nworkers)
                       b (run-pipeline-batched rules lines eng/jsonista-read eng/jsonista-write nworkers 256)]
                   (assert (= (:sha s) (:sha u) (:sha b)) "BYTE-IDENTICAL CHECK FAILED!")
                   (printf "  trial %d (n=%d): seq=%.1f ms | pipeline-unbatched=%.1f ms | pipeline-batch256=%.1f ms  [SHA identical=%s]\n"
                           (inc i) nworkers (:ms s) (:ms u) (:ms b) (subs (:sha s) 0 12))
                   (flush)
                   {:seq (:ms s) :unb (:ms u) :bat (:ms b)}))
        med (fn [k] (let [xs (sort (map k trials))] [(nth xs 2) (first xs) (last xs)]))]
    (doseq [[label k] [["sequential reduce" :seq]
                       ["core.async/pipeline (unbatched)" :unb]
                       ["core.async/pipeline (batch 256)" :bat]]]
      (let [[m lo hi] (med k)]
        (printf "  %-34s median=%.1f ms  range=[%.1f, %.1f] ms\n" label m lo hi)))
    ;; Allocation profiling via clj-async-profiler on seq vs unbatched
    (println "\n  Running clj-async-profiler (:alloc + :cpu) on sequential vs pipeline-unbatched...")
    (let [f-seq-cpu (prof/profile {:event :cpu :return-file true}
                      (dotimes [_ 3] (run-seq rules lines eng/jsonista-read eng/jsonista-write)))
          f-seq-alloc (prof/profile {:event :alloc :return-file true}
                        (dotimes [_ 3] (run-seq rules lines eng/jsonista-read eng/jsonista-write)))
          f-unb-alloc (prof/profile {:event :alloc :return-file true}
                        (dotimes [_ 3] (run-pipeline-unbatched rules lines eng/jsonista-read eng/jsonista-write nworkers)))]
      (println "  Profile files:" f-seq-cpu f-seq-alloc f-unb-alloc))))

(defn -main [& [slice-path]]
  (let [repo-cc4 "../../../.."
        nblocks (eng/verify-worked-examples! (str repo-cc4 "/data")
                                             (str repo-cc4 "/examples/worked-examples.json"))]
    (println (str "Worked examples verified: " nblocks "/17 blocks PASS"))
    ;; E1 already measured
    (run-e3 slice-path (str repo-cc4 "/load/data"))
    (run-e2 slice-path (str repo-cc4 "/load/data"))
    (shutdown-agents)))
