(ns last-minute.coding-challenge-4.shell.cli
  "CLI entrypoint for the quote engine. Reads JSONL orders from stdin and writes quotes to stdout."
  (:gen-class)
  (:require [clojure.string :as str]
            [last-minute.coding-challenge-4.shell.data :as data]
            [last-minute.coding-challenge-4.shell.stream :as stream])
  (:import [java.io BufferedReader BufferedWriter FileOutputStream IOException InputStreamReader OutputStreamWriter PrintStream]
           [java.math BigInteger]
           [java.nio.charset StandardCharsets]
           [java.nio.file Files LinkOption NoSuchFileException Path]
           [java.lang ProcessHandle]))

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

(defn- checked-writer
  ^BufferedWriter [^PrintStream output]
  (proxy [BufferedWriter] [(OutputStreamWriter. output StandardCharsets/UTF_8) 65536]
    (flush []
      (proxy-super flush)
      (when (.checkError output)
        (throw (IOException. "Output stream failed"))))))

(defn- file-identity [^Path path]
  (let [attrs (Files/readAttributes path "unix:dev,ino" (make-array LinkOption 0))]
    [(.get attrs "dev") (.get attrs "ino")]))

(defn- mac-stream-identities []
  (let [process (.start (doto (ProcessBuilder.
                             ^"[Ljava.lang.String;"
                             (into-array String ["/usr/sbin/lsof" "-nP" "-a" "-p"
                                                 (str (.pid (ProcessHandle/current)))
                                                 "-d" "0,1" "-FftDi"]))
                         (.redirectErrorStream true)))
        out (with-open [rdr (InputStreamReader. (.getInputStream process) StandardCharsets/UTF_8)]
              (slurp rdr))
        exit (.waitFor process)
        [_ streams]
        (reduce (fn [[fd streams] ^String line]
                  (let [tag (first line)
                        value (subs line 1)]
                    (case tag
                      \f [value (assoc streams value {})]
                      \t [fd (assoc-in streams [fd :type] value)]
                      \D [fd (assoc-in streams [fd :device] value)]
                      \i [fd (assoc-in streams [fd :inode] value)]
                      [fd streams])))
                [nil {}] (str/split-lines out))]
    (when-not (and (zero? exit) (every? #(get-in streams [% :type]) ["0" "1"]))
      (throw (IOException. "Cannot identify stdin/stdout safely for --trace")))
    (mapv (fn [fd]
            (let [{:keys [type device inode]} (get streams fd)]
              (when (and (= type "REG") (not (and device inode)))
                (throw (IOException. "Cannot identify redirected stdin/stdout safely for --trace")))
              (when (and device inode)
                [(bigint (BigInteger. (str/replace device #"^0x" "") 16))
                 (bigint inode)])))
          ["0" "1"])))

(defn- check-trace-target! [^String target]
  (let [os (System/getProperty "os.name")
        fd-root (cond
                  (= os "Linux") "/proc/self/fd/"
                  (= os "Mac OS X") "/dev/fd/"
                  :else (throw (IOException. "Cannot identify stdin/stdout safely for --trace on this OS")))
        descriptors (mapv #(Path/of (str fd-root %) (make-array String 0)) [0 1])
        identities (if (= os "Linux")
                     (mapv file-identity descriptors)
                     (mac-stream-identities))
        path (Path/of target (make-array String 0))
        identity (try (file-identity path)
                      (catch NoSuchFileException _ nil))]
    (when (and identity
               (or (some #(= identity %) identities)
                   (some #(Files/isSameFile path ^Path %) descriptors)))
      (throw (IOException. "--trace must not alias stdin or stdout")))
    (when (and identity (some nil? identities)
               (not (Files/isRegularFile path (make-array LinkOption 0))))
      (throw (IOException. "Cannot identify non-file stdin/stdout safely for --trace")))))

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
        (let [_ (when (and trace (not= trace "stderr")) (check-trace-target! trace))
              rules (data/load-rules data-dir)]
          (with-open [rdr (BufferedReader. (InputStreamReader. System/in StandardCharsets/UTF_8) 65536)
                      wtr (checked-writer System/out)]
            (if (nil? trace)
              (stream/process-stream-fast! rules rdr wtr)
              (if (= trace "stderr")
                (let [tw (checked-writer System/err)]
                  (try
                    (stream/process-stream-traced! rules rdr wtr tw)
                    (finally (.flush tw))))
                (with-open [tw (BufferedWriter. (OutputStreamWriter. (FileOutputStream. ^String trace) StandardCharsets/UTF_8) 65536)]
                  (stream/process-stream-traced! rules rdr wtr tw))))))))
    (catch Exception e
      (binding [*out* *err*]
        (println (str "ERROR: " (.getMessage e))))
      (System/exit 1))))
