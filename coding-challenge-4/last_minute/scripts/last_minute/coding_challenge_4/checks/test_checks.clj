(ns last-minute.coding-challenge-4.checks.test-checks
  "Runs seeded valid and broken fixtures in $TMPDIR against the Babashka checks."
  (:require [babashka.fs :as fs]
            [babashka.process :as process]
            [clojure.string :as str]))

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn- run-bb [env-overrides & bb-args]
  (let [opts (cond-> {:continue true :out :string :err :string}
               (seq env-overrides) (assoc :extra-env env-overrides))]
    (apply process/shell opts "bb" bb-args)))

(defn- write-valid-fixture! [dir]
  (fs/create-dirs (fs/path dir "docs" "decisions"))
  (fs/create-dirs (fs/path dir "docs" "experiments"))
  (fs/create-dirs (fs/path dir "dev" "spikes" "sample"))
  (spit (str (fs/path dir "AGENTS.md"))
        (str "# Valid fixture\n\n"
             "See [Overview](#overview-and-rules) and [Driver notes](docs/guide.md#first-section).\n\n"
             "## Overview and rules\n\n"
             "```markdown\n"
             "[ignored in code fence](docs/does-not-exist.md#nope)\n"
             "```\n"))
  (spit (str (fs/path dir "docs" "guide.md"))
        (str "# Guide\n\n"
             "## First section\n\n"
             "Link back to [AGENTS](../AGENTS.md#overview-and-rules).\n"))
  (spit (str (fs/path dir "docs" "decisions" "0001-sample.md"))
        (str "# 0001: Sample\n\n"
             "See [experiment](../experiments/sample-exp.md).\n"))
  (spit (str (fs/path dir "docs" "experiments" "sample-exp.md"))
        (str "---\n"
             "aliases:\n  - sample\n"
             "category: test\n"
             "---\n\n"
             "# Sample experiment\n\n"
             "Decision informed: [ADR 0001](../decisions/0001-sample.md).\n"
             "Spike: [sample](../../dev/spikes/sample/).\n\n"
             "## Pre-registration\n\n"
             "- Question: q\n"
             "- Hypothesis: h\n"
             "- Metric: m\n"
             "- Decision rule: d\n"
             "- What would falsify it: f\n"
             "- Verdict: v\n")))

(defn main
  "Runs seeded check fixtures in TMPDIR (or /tmp) via bb, reports pass/fail counts,
  deletes fixtures in finally, and exits 1 on failure. Ignores `_args`."
  [_args]
  (let [tmp-base (or (System/getenv "TMPDIR") "/tmp")
        work-dir (fs/create-temp-dir {:dir tmp-base :prefix "cc4-bb-check-tests."})
        pass-count (atom 0)
        fail-count (atom 0)
        assert-exit (fn [name expected res]
                      (let [actual (:exit res)]
                        (if (= actual expected)
                          (do
                            (println (str "PASS: " name " (exit " actual ")"))
                            (swap! pass-count inc))
                          (do
                            (errln (str "FAIL: " name " (expected exit " expected ", got " actual ")"))
                            (when-not (str/blank? (:out res)) (errln (:out res)))
                            (when-not (str/blank? (:err res)) (errln (:err res)))
                            (swap! fail-count inc)))))]
    (try
      (let [valid-dir (fs/path work-dir "valid")
            bad-same (fs/path work-dir "bad-same")
            bad-cross (fs/path work-dir "bad-cross")
            bad-file (fs/path work-dir "bad-file")
            bad-one-way (fs/path work-dir "bad-one-way")
            missing-denylist (str (fs/path work-dir "no-such-denylist.txt"))]
        (write-valid-fixture! valid-dir)

        (assert-exit "valid links and heading anchors pass" 0
                     (run-bb nil "check:heading-links" "--root" (str valid-dir)))

        (assert-exit "valid doc-links and experiment structure pass" 0
                     (run-bb nil "check:doc-links" "--root" (str valid-dir)))

        (fs/copy-tree valid-dir bad-same)
        (spit (str (fs/path bad-same "AGENTS.md")) "\nBroken [jump](#missing-heading).\n" :append true)
        (assert-exit "broken same-file heading anchor fails with exit 1" 1
                     (run-bb nil "check:heading-links" "--root" (str bad-same)))

        (fs/copy-tree valid-dir bad-cross)
        (spit (str (fs/path bad-cross "AGENTS.md")) "\nBroken [cross](docs/guide.md#not-there).\n" :append true)
        (assert-exit "broken cross-file heading anchor fails with exit 1" 1
                     (run-bb nil "check:heading-links" "--root" (str bad-cross)))

        (fs/copy-tree valid-dir bad-file)
        (spit (str (fs/path bad-file "AGENTS.md")) "\nBroken [file](docs/missing.md).\n" :append true)
        (assert-exit "broken relative link in AGENTS.md fails with exit 1" 1
                     (run-bb nil "check:heading-links" "--root" (str bad-file)))

        (fs/copy-tree valid-dir bad-one-way)
        (spit (str (fs/path bad-one-way "docs" "decisions" "0001-sample.md")) "# 0001: Sample\n\nNo backlink.\n")
        (assert-exit "one-way ADR-experiment link fails with exit 1" 1
                     (run-bb nil "check:doc-links" "--root" (str bad-one-way)))

        (assert-exit "check:public-safe passes a clean tree with no denylist configured" 0
                     (run-bb {"CC4_DENYLIST" missing-denylist} "check:public-safe" "--root" (str valid-dir)))

        (assert-exit "check:all passes a clean tree with no denylist configured" 0
                     (run-bb {"CC4_DENYLIST" missing-denylist} "check" "--all" "--root" (str valid-dir)))

        (assert-exit "check rejects unknown flags with exit 2" 2
                     (run-bb nil "check" "--not-a-flag"))

        (let [secret-dir (fs/path work-dir "secret-hit")
              ;; Built from parts so this file holds no literal local-path hit.
              sentinel (str "/" "Users" "/" "sentinel-do-not-print-999/notes")
              _ (fs/create-dirs secret-dir)
              _ (spit (str (fs/path secret-dir "note.md")) (str "line 1\ncontains " sentinel " here\n"))
              res (run-bb {"CC4_DENYLIST" missing-denylist}
                          "check:public-safe" "--root" (str secret-dir))
              combined (str (:out res) "\n" (:err res))
              redacted? (and (= 1 (:exit res))
                             (str/includes? combined "note.md:2")
                             (not (str/includes? combined sentinel)))]
          (if redacted?
            (do
              (println "PASS: public-safety hit exits 1 with file:line only and redacts matched text (exit 1)")
              (swap! pass-count inc))
            (do
              (errln "FAIL: public-safety hit did not redact matched text or missed file:line")
              (errln combined)
              (swap! fail-count inc))))

        (let [lb-root (fs/path work-dir "lb-gate-fixture")
              lb-lm (fs/path lb-root "last_minute")
              lb-load (fs/path lb-root "load")
              lb-oracle-dir (fs/path lb-lm "dev" "spikes" "independent-oracle-agrees" "oracle-work")
              _ (fs/create-dirs (fs/path lb-load "data"))
              _ (fs/create-dirs lb-oracle-dir)
              _ (process/shell "bash" "-c" (str "printf '{\"a\":1}\\n' | gzip -c > '" (fs/path lb-load "orders-1m.jsonl.gz") "'"))
              run-sh (fs/path lb-lm "run.sh")
              _ (spit (str run-sh) "#!/usr/bin/env bash\nset -euo pipefail\nif [[ \"${1:-}\" == \"--setup-only\" ]]; then exit 0; fi\npython3 -c 'import sys; sys.stdin.read(); sys.stdout.write(\"{\\\"a\\\":1}\\n\" * 1000000)'\n")
              _ (process/shell "chmod" "+x" (str run-sh))
              _ (spit (str (fs/path lb-oracle-dir "oracle.py")) "import sys\nsys.stdin.read()\nsys.stdout.write('{\"a\": 1}\n' * 999999)\n")
              scripts-cp (str (fs/absolutize "scripts"))
              r1 (process/shell {:dir (str lb-lm) :continue true :out :string :err :string}
                                "bb" "-cp" scripts-cp "-e" "(require '[last-minute.coding-challenge-4.checks.load-bench :as lb]) (lb/main [])")
              r2 (process/shell {:dir (str lb-lm) :continue true :out :string :err :string}
                                "bb" "-cp" scripts-cp "-e" "(require '[last-minute.coding-challenge-4.checks.load-bench :as lb]) (lb/main [\"--with-oracle\" \"--no-expected-sha\"])")]
          (assert-exit "bench:load fails loudly on canonical output SHA-256 mismatch" 1 r1)
          (assert-exit "bench:load --with-oracle fails loudly on byte/line-count mismatch" 1 r2))

        (println (str "Summary: " @pass-count " passed, " @fail-count " failed."))
        (when-not (zero? @fail-count)
          (System/exit 1)))
      (finally
        (fs/delete-tree work-dir)))))
