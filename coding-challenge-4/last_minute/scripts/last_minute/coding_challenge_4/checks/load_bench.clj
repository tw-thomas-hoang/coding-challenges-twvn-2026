(ns last-minute.coding-challenge-4.checks.load-bench
  "Runs the AC-09 1,000,000-order acceptance benchmark via ./run.sh and reports
  wall clock, line count, SHA-256, and optional independent Python oracle diff."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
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

(defn main
  "Runs the 1,000,000-order benchmark using `args` (optional load-dir default ../load,
  optional --with-oracle, optional --expected-sha <sha>, optional --no-expected-sha).
  Timing includes gzip decompression and excludes --setup-only.
  Requires 1,000,000 lines in < 60.0 s, matching expected SHA-256 on the canonical
  fixture (or when --expected-sha is passed), and byte-identical SHA-256 + equal line
  counts when --with-oracle is passed; exits non-zero on failure."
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
          out-file (fs/path work-dir "engine-1m.jsonl")]
      (try
        (println (str "[load-bench] Running 1,000,000 orders through ./run.sh " data-dir "..."))
        (let [t0 (System/nanoTime)
              cmd (str "gzip -dc '" orders-gz "' | ./run.sh '" data-dir "' > '" out-file "'")
              res (process/shell {:continue true} "bash" "-euo" "pipefail" "-c" cmd)
              elapsed-s (/ (- (System/nanoTime) t0) 1e9)]
          (when-not (zero? (:exit res))
            (binding [*out* *err*]
              (println "FAIL: ./run.sh exited with code" (:exit res)))
            (System/exit 1))
          (let [line-count (count-lines out-file)
                digest (sha256-file out-file)]
            (println (format "[load-bench] Completed %d lines in %.2fs (budget: 60.00s)" line-count elapsed-s))
            (println (str "[load-bench] SHA-256: " digest))
            (when (not= 1000000 line-count)
              (binding [*out* *err*]
                (println "FAIL: expected 1000000 lines, got" line-count))
              (System/exit 1))
            (when (>= elapsed-s 60.0)
              (binding [*out* *err*]
                (println (format "FAIL: exceeded 60.00s budget (%.2fs)" elapsed-s)))
              (System/exit 1))
            (when (and (some? expected-sha) (not= expected-sha digest))
              (binding [*out* *err*]
                (println "FAIL: output SHA-256 mismatch")
                (println "  expected:" expected-sha)
                (println "  actual:  " digest))
              (System/exit 1))
            (when with-oracle?
              (if-not (fs/regular-file? oracle-py)
                (do
                  (binding [*out* *err*]
                    (println "ERROR: independent oracle not found at" (str oracle-py)))
                  (System/exit 2))
                (let [oracle-out (fs/path work-dir "oracle-1m.jsonl")
                      ocmd (str "gzip -dc '" orders-gz "' | python3 '" oracle-py "' '" data-dir "' > '" oracle-out "'")]
                  (println "[load-bench] Running independent Python oracle on 1,000,000 orders...")
                  (process/shell "bash" "-euo" "pipefail" "-c" ocmd)
                  (let [oracle-lines (count-lines oracle-out)
                        oracle-sha (sha256-file oracle-out)]
                    (println (str "[load-bench] Oracle lines:   " oracle-lines))
                    (println (str "[load-bench] Oracle SHA-256: " oracle-sha))
                    (when (not= line-count oracle-lines)
                      (binding [*out* *err*]
                        (println (format "FAIL: line-count mismatch (engine=%d, oracle=%d)" line-count oracle-lines)))
                      (System/exit 1))
                    (if (= digest oracle-sha)
                      (println "[load-bench] Byte-identical SHA-256 match with independent Python oracle across all 1,000,000 orders!")
                      (do
                        (binding [*out* *err*]
                          (println "FAIL: engine/oracle SHA-256 mismatch")
                          (println "  engine:" digest)
                          (println "  oracle:" oracle-sha))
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
                        (System/exit 1)))))))
            (println "[load-bench] PASS")))
        (finally
          (fs/delete-tree work-dir))))))
