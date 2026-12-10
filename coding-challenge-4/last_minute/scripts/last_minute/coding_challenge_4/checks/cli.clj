(ns last-minute.coding-challenge-4.checks.cli
  "Dispatches documentation and publication-safety checks. Engine tests, worked examples,
  load benchmarks, and extension demos use separate bb tasks."
  (:require [last-minute.coding-challenge-4.checks.doc-links :as doc-links]
            [last-minute.coding-challenge-4.checks.heading-links :as heading-links]
            [last-minute.coding-challenge-4.checks.public-safe :as public-safe]))

(def ^:private usage-text
  "Usage: mise exec -- bb check [--docs | --public-safe | --public-safe-generic | --all | --help] [--root <dir>]

Local entry command for documentation and publication-safety checks in last_minute/.
Run engine and extension checks via their dedicated tasks below.

Tasks:
  bb check                     (default: --docs) Run doc-link/structure and heading-anchor checks.
  bb check:docs                Run doc-link/structure and heading-anchor checks.
  bb check:engine              Run clj-kondo purity lint and Clojure engine tests (with reflection guard).
  bb test:worked-examples      Run all 19 blocks (22 orders) of worked-examples.json through ./run.sh.
  bb bench:load                Run 1,000,000-order acceptance benchmark (optional --with-oracle).
  bb ext:demo                  Run post-baseline capacity-hold HTTP demo (race + preview/book ratios).
  bb check:public-safe         Run full publication-safety scan (requires external private denylist).
  bb check:public-safe-generic Run generic-only path scan (partial; skips private denylist).
  bb check:all                 Run --docs followed by full --public-safe (fails if denylist is missing).
  bb test:checks               Run seeded fixture and mode tests in $TMPDIR.

Exit codes:
  0  All selected checks passed.
  1  One or more checks found defects.
  2  Bad arguments or missing required configuration (such as a missing private denylist).")

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- run-docs [root]
  (println "==> [check] doc links, ADR-experiment symmetry, and experiment structure")
  (let [c1 (doc-links/run-check root)]
    (if-not (zero? c1)
      c1
      (do
        (println "==> [check] AGENTS.md links and local Markdown heading anchors")
        (heading-links/run-check root)))))

(defn- run-public-safe [root]
  (println "==> [check] full publication-safety scan (generic patterns + external private denylist)")
  (public-safe/run-check root {:generic-only false}))

(defn- run-public-safe-generic [root]
  (println "==> [check: partial] generic-only publication scan (skips private denylist)")
  (let [code (public-safe/run-check root {:generic-only true})]
    (when (zero? code)
      (println "NOTE: --public-safe-generic is a partial check, not a full publication-safety pass."))
    code))

(defn- parse-args [args]
  (loop [rem args
         mode nil
         root "."]
    (if (empty? rem)
      {:mode (or mode :docs) :root root}
      (let [arg (first rem)]
        (cond
          (= arg "--root")
          (if (< (count rem) 2)
            {:error "ERROR: --root requires a directory path."}
            (recur (drop 2 rem) mode (second rem)))

          (#{"--docs" "--public-safe" "--public-safe-generic" "--all" "--help" "-h"} arg)
          (if mode
            {:error "ERROR: pass at most one mode flag."}
            (recur (rest rem)
                   (case arg
                     "--docs" :docs
                     "--public-safe" :public-safe
                     "--public-safe-generic" :public-safe-generic
                     "--all" :all
                     ("--help" "-h") :help)
                   root))

          :else
          {:error (str "ERROR: unknown option '" arg "'.")} )))))

(defn main
  "Runs the check mode selected by `args` (default --docs at \".\"; supports --root dir).
  Exits 2 for invalid args or with the first failing check code."
  [args]
  (let [{:keys [mode root error]} (parse-args args)]
    (cond
      error
      (do
        (errln error)
        (errln usage-text)
        (System/exit 2))

      (= mode :help)
      (println usage-text)

      (= mode :docs)
      (let [code (run-docs root)]
        (if (zero? code)
          (println "NOTE: publication-safety scan did not run. Use 'mise exec -- bb check:public-safe' (full) or 'mise exec -- bb check:public-safe-generic' (partial).")
          (System/exit code)))

      (= mode :public-safe)
      (let [code (run-public-safe root)]
        (when-not (zero? code)
          (System/exit code)))

      (= mode :public-safe-generic)
      (let [code (run-public-safe-generic root)]
        (when-not (zero? code)
          (System/exit code)))

      (= mode :all)
      (let [c1 (run-docs root)]
        (if-not (zero? c1)
          (System/exit c1)
          (let [c2 (run-public-safe root)]
            (when-not (zero? c2)
              (System/exit c2))))))))
