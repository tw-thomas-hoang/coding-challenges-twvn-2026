(ns last-minute.coding-challenge-4.checks.doc-links
  "Checks relative links across docs/**/*.md, two-way ADR-experiment links,
  experiment front matter, pre-registration fields, and dev/spikes/ mentions."
  (:require [babashka.fs :as fs]
            [clojure.string :as str]))

(def ^:private required-fields
  ["- Question:"
   "- Hypothesis:"
   "- Metric:"
   "- Decision rule:"
   "- What would falsify it:"
   "- Verdict:"])

(def ^:private link-re #"\[[^\]]+\]\(([^)]+)\)")

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- parse-args [args]
  (cond
    (empty? args) {:root (str (fs/canonicalize "."))}
    (and (= 2 (count args)) (= "--root" (first args)) (not (str/blank? (second args))))
    {:root (str (fs/absolutize (second args)))}
    :else {:error "Usage: bb check:doc-links [--root <dir>]"}))

(defn run-check
  "Checks regex-matched local links and reciprocal ADR/experiment references under docs/
  in `root-dir`. Experiment fields are checked by literal substring, not YAML/Markdown
  parsing; missing docs/ yields an empty pass. Returns 0 on pass, 1 on defects, 2 on bad root."
  [root-dir]
  (let [root (fs/path root-dir)]
    (if-not (fs/directory? root)
      (do
        (errln (str "ERROR: root directory not found: " root-dir))
        2)
      (let [docs-dir (fs/path root "docs")
            docs (if (fs/directory? docs-dir)
                   (->> (concat (fs/glob docs-dir "*.md")
                                (fs/glob docs-dir "**/*.md"))
                        (map #(str (fs/normalize %)))
                        distinct
                        sort
                        vec)
                   [])
            adrs-dir (fs/path docs-dir "decisions")
            adrs (if (fs/directory? adrs-dir)
                   (->> (fs/glob adrs-dir "*.md")
                        (map #(str (fs/normalize %)))
                        sort
                        vec)
                   [])
            exps-dir (fs/path docs-dir "experiments")
            exps (if (fs/directory? exps-dir)
                   (->> (fs/glob exps-dir "*.md")
                        (map #(str (fs/normalize %)))
                        sort
                        vec)
                   [])
            adr-set (set adrs)
            exp-set (set exps)
            errors (atom [])
            adr->exp (atom {})
            exp->adr (atom {})]
        (doseq [f docs]
          (let [rel-f (str (fs/relativize root f))
                txt (slurp f)
                parent (fs/parent f)]
            (doseq [[_ raw] (re-seq link-re txt)]
              (let [raw-target (str/trim raw)
                    target (first (str/split raw-target #"#" 2))]
                (when-not (or (str/blank? target)
                              (str/starts-with? target "http://")
                              (str/starts-with? target "https://"))
                  (let [resolved (str (fs/normalize (fs/path parent target)))]
                    (if-not (fs/exists? resolved)
                      (swap! errors conj (str "BROKEN LINK in " rel-f ": " raw-target))
                      (do
                        (when (and (adr-set f) (exp-set resolved))
                          (swap! adr->exp update (fs/file-name f) (fnil conj #{}) (fs/file-name resolved)))
                        (when (and (exp-set f) (adr-set resolved))
                          (swap! exp->adr update (fs/file-name f) (fnil conj #{}) (fs/file-name resolved)))))))))))

        (doseq [[a es] (sort-by key @adr->exp)
                e (sort es)]
          (when-not (contains? (get @exp->adr e #{}) a)
            (swap! errors conj (str "ONE-WAY LINK: ADR " a " cites " e ", but " e " does not link back"))))

        (doseq [[e as-] (sort-by key @exp->adr)
                a (sort as-)]
          (when-not (contains? (get @adr->exp a #{}) e)
            (swap! errors conj (str "ONE-WAY LINK: Experiment " e " cites " a ", but " a " does not link back"))))

        (doseq [e exps]
          (let [rel-e (str (fs/relativize root e))
                txt (slurp e)]
            (if-not (str/starts-with? txt "---\n")
              (swap! errors conj (str "MISSING FRONT MATTER in " rel-e))
              (let [parts (str/split txt #"---\n" 3)
                    fm (second parts)]
                (when-not (and fm (str/includes? fm "aliases:"))
                  (swap! errors conj (str "MISSING aliases in front matter of " rel-e)))
                (when-not (and fm (str/includes? fm "category:"))
                  (swap! errors conj (str "MISSING category in front matter of " rel-e)))))
            (when-not (str/includes? txt "## Pre-registration")
              (swap! errors conj (str "MISSING ## Pre-registration in " rel-e)))
            (doseq [field required-fields]
              (when-not (str/includes? txt field)
                (swap! errors conj (str "MISSING '" field "' in " rel-e))))
            (when-not (str/includes? txt "dev/spikes/")
              (swap! errors conj (str "MISSING dev/spikes/ link in " rel-e)))))

        (if (seq @errors)
          (do
            (doseq [err @errors]
              (errln err))
            (errln (str "FAIL: " (count @errors) " doc-link/structure error(s) across " (count docs) " files."))
            1)
          (do
            (println (str "OK: " (count docs) " docs (" (count adrs) " ADRs, " (count exps) " experiments) passed link, symmetry, spike-folder, and pre-registration checks."))
            0))))))

(defn main
  "Runs documentation checks using `args` ([] or [\"--root\" dir]).
  Returns normally on success; exits 2 for invalid args or with the failing check code."
  [args]
  (let [{:keys [root error]} (parse-args args)]
    (if error
      (do (errln error)
          (System/exit 2))
      (let [code (run-check root)]
        (when-not (zero? code)
          (System/exit code))))))
