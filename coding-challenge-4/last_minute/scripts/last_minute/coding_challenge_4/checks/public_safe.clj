(ns last-minute.coding-challenge-4.checks.public-safe
  "Scans the repository for local-path prefixes before publication. The project holds
  no private data, so the scan needs no external pattern file."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]))

;; Built dynamically so this source file does not contain literal local-path hits.
(def ^:private patterns
  [(str "/" "Users" "/")
   (str "/" "var" "/" "folders")])

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- scanned-files
  "Returns the files under `root` that git would publish: tracked files plus untracked
  files .gitignore does not exclude, so caches such as .clj-kondo/.cache never count.
  Returns nil when `root` is not inside a git work tree."
  [root]
  (let [res (process/shell {:continue true :out :string :err :string :dir root}
                           "git" "ls-files" "-z" "--cached" "--others" "--exclude-standard")]
    (when (zero? (:exit res))
      (->> (str/split (:out res) #"\u0000")
           (remove str/blank?)
           (map #(str (fs/path root %)))
           (filter fs/regular-file?)
           not-empty))))

(defn run-check
  "Scans the files git would publish under `root-dir` (tracked plus untracked files
  that .gitignore does not exclude) with grep -nE for local-path prefixes. Outside a
  git work tree it falls back to grep -rnE with .git, .mise, .cpcache and target
  excluded. Prints file:line locations without the matched text.
  Returns 0 on pass, 1 on hits, 2 when grep fails."
  [root-dir]
  (let [root (str (fs/canonicalize root-dir))
        files (scanned-files root)
        pattern-args (mapcat (fn [pat] ["-e" pat]) patterns)
        grep-args (if files
                    (into ["grep" "-nHE"] (concat pattern-args ["--"] files))
                    (into ["grep" "-rnE"
                           "--exclude-dir=.git"
                           "--exclude-dir=.mise"
                           "--exclude-dir=.cpcache"
                           "--exclude-dir=target"]
                          (concat pattern-args [root])))
        result (apply process/shell {:continue true :out :string :err :string} grep-args)
        status (:exit result)
        hits (str/trimr (or (:out result) ""))]
    (case status
      0 (let [locations (->> (str/split-lines hits)
                             (keep (fn [line]
                                     (when-let [[_ file lineno] (re-find #"^([^:]+):(\d+):" line)]
                                       (let [rel (try
                                                   (str (fs/relativize root file))
                                                   (catch Exception _ file))]
                                         (str rel ":" lineno)))))
                             distinct
                             vec)]
          (errln (str "FAIL: public-safety scan found " (count locations)
                      " local-path match(es) (matched text redacted):"))
          (doseq [loc locations]
            (errln (str "  " loc)))
          1)
      1 (do
          (println (str "OK: 0 hits for local-path patterns in " root))
          0)
      (do
        (errln (str "ERROR: grep failed while scanning " root))
        2))))

(defn main
  "Runs the publication scan using `args` (none, or --root dir).
  Returns normally on success; exits 2 for invalid args or with the failing scan code."
  [args]
  (let [root (cond
               (empty? args) "."
               (and (= 2 (count args)) (= "--root" (first args))) (second args))]
    (if-not root
      (do (errln "Usage: bb check:public-safe [--root <dir>]")
          (System/exit 2))
      (let [code (run-check root)]
        (when-not (zero? code)
          (System/exit code))))))
