(ns last-minute.coding-challenge-4.checks.load-bench
  "Runs the AC-09 1,000,000-order acceptance benchmark via ./run.sh and reports
  wall clock, line count, SHA-256, and optional independent Python oracle diff."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.java.io :as io]
            [clojure.string :as str])
  (:import [java.io FileInputStream]
           [java.security MessageDigest]))

(def canonical-output-sha256
  "Pinned SHA-256 for the canonical ../load 1,000,000-order fixture."
  "320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4")

(defn- sha256-file [path]
  (let [md (MessageDigest/getInstance "SHA-256")
        buf (byte-array 65536)]
    (with-open [in (FileInputStream. (str path))]
      (loop []
        (let [n (.read in buf)]
          (when (pos? n)
            (.update md buf 0 n)
            (recur)))))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn- count-lines [path]
  (let [wc-res (process/shell {:out :string} "wc" "-l" (str path))]
    (parse-long (first (str/split (str/trim (:out wc-res)) #"\s+")))))

(defn- parse-args [args]
  (loop [xs (vec args)
         opts {:with-oracle? false
               :load-dir nil
               :expected-sha nil
               :no-expected-sha? false}]
    (if (empty? xs)
      (let [load-dir (or (:load-dir opts) "../load")
            expected-sha (cond
                           (:no-expected-sha? opts) nil
                           (some? (:expected-sha opts)) (:expected-sha opts)
                           (= "../load" load-dir) canonical-output-sha256
                           :else nil)]
        (assoc opts :load-dir load-dir :expected-sha expected-sha))
      (let [a (first xs)
            more (subvec xs 1)]
        (cond
          (= "--with-oracle" a) (recur more (assoc opts :with-oracle? true))
          (= "--no-expected-sha" a) (recur more (assoc opts :no-expected-sha? true))
          (= "--expected-sha" a)
          (if (empty? more)
            (do (binding [*out* *err*] (println "ERROR: --expected-sha requires a digest argument"))
                (System/exit 2))
            (recur (subvec more 1) (assoc opts :expected-sha (first more))))
          (str/starts-with? a "-")
          (do (binding [*out* *err*] (println "ERROR: unknown flag:" a))
              (System/exit 2))
          (nil? (:load-dir opts)) (recur more (assoc opts :load-dir a))
          :else
          (do (binding [*out* *err*] (println "ERROR: unexpected extra argument:" a))
              (System/exit 2)))))))

(defn- run-gzip!
  [orders-gz command out-file]
  (let [gzip (process/process ["gzip" "-dc" (str orders-gz)] {:err :inherit})]
    (try
      (let [consumer @(process/process command {:prev gzip
                                                :out (io/file (str out-file))
                                                :err :inherit})]
        (when-not (zero? (:exit consumer))
          (throw (ex-info (str "Command failed with exit " (:exit consumer) ": " (first command))
                          {:exit 1})))
        (when-not (zero? (:exit @gzip))
          (throw (ex-info "gzip failed; check the compressed orders file." {:exit 1}))))
      (finally
        (process/destroy-tree gzip)
        @gzip))))

(defn main
  "Runs the million-order acceptance benchmark and optional oracle comparison.
  Exits non-zero on command, count, time or digest failure after deleting outputs."
  [args]
  (let [{:keys [with-oracle? load-dir expected-sha]} (parse-args args)
        orders-gz (fs/path load-dir "orders-1m.jsonl.gz")
        data-dir (fs/path load-dir "data")
        oracle-py (fs/path "dev/spikes/independent-oracle-agrees/oracle-work/oracle.py")]
    (when-not (fs/regular-file? orders-gz)
      (binding [*out* *err*]
        (println "ERROR: load file not found:" (str orders-gz)))
      (System/exit 2))
    (process/shell {:out :inherit :err :inherit} "./run.sh" "--setup-only")
    (let [tmp-base (or (System/getenv "TMPDIR") "/tmp")
          work-dir (fs/create-temp-dir {:dir tmp-base :prefix "cc4-load-bench."})
          out-file (fs/path work-dir "engine-1m.jsonl")
          status
          (try
            (println (str "[load-bench] Running 1,000,000 orders through ./run.sh " data-dir "..."))
            (let [t0 (System/nanoTime)
                  _ (run-gzip! orders-gz ["./run.sh" (str data-dir)] out-file)
                  elapsed-s (/ (- (System/nanoTime) t0) 1e9)
                  line-count (count-lines out-file)
                  digest (sha256-file out-file)]
              (println (format "[load-bench] Completed %d lines in %.2fs (budget: 60.00s)" line-count elapsed-s))
              (println (str "[load-bench] SHA-256: " digest))
              (when (not= 1000000 line-count)
                (throw (ex-info (str "Expected 1000000 lines, got " line-count) {:exit 1})))
              (when (>= elapsed-s 60.0)
                (throw (ex-info (format "Exceeded 60.00s budget (%.2fs)" elapsed-s) {:exit 1})))
              (when (and expected-sha (not= expected-sha digest))
                (throw (ex-info (str "Output SHA-256 mismatch: expected " expected-sha ", got " digest)
                                {:exit 1})))
              (when with-oracle?
                (when-not (fs/regular-file? oracle-py)
                  (throw (ex-info (str "Independent oracle not found: " oracle-py) {:exit 2})))
                (let [oracle-out (fs/path work-dir "oracle-1m.jsonl")]
                  (println "[load-bench] Running independent Python oracle on 1,000,000 orders...")
                  (run-gzip! orders-gz ["python3" (str oracle-py) (str data-dir)] oracle-out)
                  (let [oracle-lines (count-lines oracle-out)
                        oracle-sha (sha256-file oracle-out)]
                    (println (str "[load-bench] Oracle lines:   " oracle-lines))
                    (println (str "[load-bench] Oracle SHA-256: " oracle-sha))
                    (when (not= line-count oracle-lines)
                      (throw (ex-info (format "Line-count mismatch (engine=%d, oracle=%d)"
                                              line-count oracle-lines) {:exit 1})))
                    (when (not= digest oracle-sha)
                      (process/shell {:continue true}
                                     "python3" "-c"
                                     (str "import itertools,json,sys\n"
                                          "f1,f2=open(sys.argv[1]),open(sys.argv[2])\n"
                                          "diffs=0\n"
                                          "for i,(a,b) in enumerate(itertools.zip_longest(f1,f2),1):\n"
                                          "  if a is None or b is None or json.loads(a)!=json.loads(b):\n"
                                          "    diffs+=1\n"
                                          "    if diffs<=5: print('DIFF line',i,repr(a),repr(b))\n"
                                          "print('parsed-JSON/tail diffs:',diffs)\n")
                                     (str out-file) (str oracle-out))
                      (throw (ex-info "Engine/oracle SHA-256 mismatch." {:exit 1})))
                    (println "[load-bench] Byte-identical SHA-256 match with independent Python oracle across all 1,000,000 orders!"))))
              (println "[load-bench] PASS")
              0)
            (catch Exception e
              (binding [*out* *err*] (println "FAIL:" (ex-message e)))
              (or (:exit (ex-data e)) 1))
            (finally
              (fs/delete-tree work-dir)))]
      (when-not (zero? status)
        (System/exit status)))))
