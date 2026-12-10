(ns last-minute.coding-challenge-4.checks.public-safe
  "Scans the repository for generic local-path prefixes and (unless
  --generic-only is passed) the maintainer's external private denylist."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]))

;; Built dynamically so this source file does not contain literal local-path hits.
(def ^:private generic-patterns
  [(str "/" "Users" "/")
   (str "/" "var" "/" "folders")])

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- default-denylist-path []
  (or (System/getenv "CC4_DENYLIST")
      (str (System/getenv "HOME") "/.config/cc4/denylist.txt")))

(defn- read-denylist [path]
  (->> (str/split-lines (slurp path))
       (remove (fn [line]
                 (let [trimmed (str/triml line)]
                   (or (str/blank? trimmed)
                       (str/starts-with? trimmed "#")))))
       vec))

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
           (remove #(str/ends-with? % "check-public-safe.sh"))
           (map #(str (fs/path root %)))
           (filter fs/regular-file?)
           not-empty))))

(defn run-check
  "Scans the files git would publish under `root-dir` (tracked plus untracked files
  that .gitignore does not exclude) with grep -nE, using generic local-path patterns
  and, unless :generic-only is true, an external regex denylist. Outside a git work
  tree it falls back to grep -rnE with .git, .mise, .cpcache and target excluded.
  Reports file:line locations without matched text.
  Returns 0 on pass, 1 on hits, 2 on missing denylist or grep status 2."
  [root-dir {:keys [generic-only denylist-path]
             :or {generic-only false}}]
  (let [denylist (or denylist-path (default-denylist-path))
        root (str (fs/canonicalize root-dir))]
    (if (and (not generic-only) (not (fs/regular-file? denylist)))
      (do
        (errln (str "ERROR: private denylist not found at " denylist))
        (errln (str "Create " denylist " (one regex pattern per line, outside the repo) or set CC4_DENYLIST."))
        2)
      (let [patterns (if generic-only
                       (do
                         (errln (str "WARNING: --generic-only skips the private denylist (" denylist ")."))
                         generic-patterns)
                       (into generic-patterns (read-denylist denylist)))
            files (scanned-files root)
            grep-args (if files
                        (into ["grep" "-nHE"]
                              (concat (mapcat (fn [pat] ["-e" pat]) patterns)
                                      ["--"] files))
                        (into ["grep" "-rnE"
                               "--exclude-dir=.git"
                               "--exclude-dir=.mise"
                               "--exclude-dir=.cpcache"
                               "--exclude-dir=target"
                               "--exclude=check-public-safe.sh"]
                              (concat (mapcat (fn [pat] ["-e" pat]) patterns)
                                      [root])))
            result (apply process/shell {:continue true :out :string :err :string} grep-args)
            status (:exit result)
            hits (str/trimr (or (:out result) ""))]
        (cond
          (= status 0)
          (let [locations (->> (str/split-lines hits)
                               (keep (fn [line]
                                       (when-let [[_ file lineno] (re-find #"^([^:]+):(\d+):" line)]
                                         (let [rel (try
                                                     (str (fs/relativize root file))
                                                     (catch Exception _ file))]
                                           (str rel ":" lineno)))))
                               distinct
                               vec)]
            (errln (str "FAIL: public-safety scan found " (count locations)
                        " forbidden pattern match(es) (matched text redacted):"))
            (doseq [loc locations]
              (errln (str "  " loc)))
            1)

          (= status 2)
          (do
            (errln (str "ERROR: grep failed while scanning " root))
            2)

          generic-only
          (do
            (println (str "OK (generic-only): 0 hits for generic path patterns in " root))
            0)

          :else
          (do
            (println (str "OK: 0 hits for generic patterns + private denylist (" denylist ") in " root))
            0))))))

(defn main
  "Runs publication checks using `args` (optional --generic-only, optional --root dir).
  Returns normally on success; exits 2 for invalid args or with the failing scan code."
  [args]
  (let [parsed (cond
                 (empty? args) {:generic-only false :root "."}
                 (= args ["--generic-only"]) {:generic-only true :root "."}
                 (and (= 2 (count args)) (= "--root" (first args))) {:generic-only false :root (second args)}
                 (and (= 3 (count args)) (= "--generic-only" (first args)) (= "--root" (second args)))
                 {:generic-only true :root (nth args 2)}
                 :else {:error "Usage: bb check:public-safe [--generic-only] [--root <dir>]"})]
    (if-let [error (:error parsed)]
      (do (errln error)
          (System/exit 2))
      (let [code (run-check (:root parsed) {:generic-only (:generic-only parsed)})]
        (when-not (zero? code)
          (System/exit code))))))
