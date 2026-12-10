(ns last-minute.coding-challenge-4.shell.cli
  "CLI entrypoint for the quote engine. Reads JSONL orders from stdin and writes quotes to stdout."
  (:gen-class)
  (:require [clojure.string :as str]
            [last-minute.coding-challenge-4.shell.data :as data]
            [last-minute.coding-challenge-4.shell.stream :as stream])
  (:import [java.io BufferedReader BufferedWriter FileOutputStream InputStreamReader OutputStreamWriter]
           [java.nio.charset StandardCharsets]))

(set! *warn-on-reflection* true)

(def ^:private usage-text
  (str/join
   "\n"
   ["Usage: ./run.sh [data-dir] [--trace <stderr|path>] < orders.jsonl"
    ""
    "Arguments:"
    "  data-dir               Directory containing the 7 data files (default: ./data)"
    ""
    "Options:"
    "  --trace <stderr|path>  Opt-in explain-a-quote trace (JSONL); stdout stays byte-identical"
    "  -h, --help             Print this usage message to stderr and exit"]))

(defn parse-args
  "Returns {:data-dir string :trace (or nil string) :help? boolean} parsed from `args`.
  Uses the last positional directory and trace target; -h/--help stops scanning `args`.
  Throws ExceptionInfo for unknown dash flags or blank/missing trace targets; does not validate paths."
  [args]
  (loop [rem args
         opts {:data-dir "./data" :trace nil :help? false}]
    (if (empty? rem)
      opts
      (let [a (first rem)]
        (cond
          (or (= a "-h") (= a "--help"))
          (assoc opts :help? true)

          (= a "--trace")
          (let [target (second rem)]
            (when (str/blank? target)
              (throw (ex-info "Missing value after --trace (expected 'stderr' or file path)" {:arg a})))
            (recur (nnext rem) (assoc opts :trace target)))

          (str/starts-with? a "--trace=")
          (let [target (subs a (count "--trace="))]
            (when (str/blank? target)
              (throw (ex-info "Empty value in --trace= (expected 'stderr' or file path)" {:arg a})))
            (recur (next rem) (assoc opts :trace target)))

          (str/starts-with? a "-")
          (throw (ex-info (str "Unknown option: " a) {:arg a}))

          :else
          (recur (next rem) (assoc opts :data-dir a)))))))

(defn -main
  "Runs the streaming quote engine. Catches Exception for operational/data errors (exits 1);
  AssertionError from checked unit preconditions intentionally terminates the process as an
  internal programming defect rather than emitting a business rejection."
  [& args]
  (try
    (let [{:keys [data-dir trace help?]} (parse-args args)]
      (if help?
        (binding [*out* *err*]
          (println usage-text))
        (let [rules (data/load-rules data-dir)]
          (with-open [rdr (BufferedReader. (InputStreamReader. System/in StandardCharsets/UTF_8) 65536)
                      wtr (BufferedWriter. (OutputStreamWriter. System/out StandardCharsets/UTF_8) 65536)]
            (if (nil? trace)
              (stream/process-stream-fast! rules rdr wtr)
              (if (= trace "stderr")
                (let [tw (BufferedWriter. (OutputStreamWriter. System/err StandardCharsets/UTF_8) 65536)]
                  (try
                    (stream/process-stream-traced! rules rdr wtr tw)
                    (finally (.flush tw))))
                (with-open [tw (BufferedWriter. (OutputStreamWriter. (FileOutputStream. ^String trace) StandardCharsets/UTF_8) 65536)]
                  (stream/process-stream-traced! rules rdr wtr tw))))))))
    (catch Exception e
      (binding [*out* *err*]
        (println (str "ERROR: " (.getMessage e))))
      (System/exit 1))))
