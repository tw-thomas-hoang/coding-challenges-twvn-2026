(ns last-minute.coding-challenge-4.checks.engine
  "Runs clj-kondo purity lint and Clojure engine tests with reflection-warning-as-error."
  (:require [babashka.process :as process]
            [clojure.string :as str]))

(defn- errln [& xs]
  (binding [*out* *err*]
    (apply println xs)))

(defn run-lint
  "Returns exit code from clj-kondo over src and test in the current directory.
  Inherits output; requires clj-kondo on PATH; does not lint scripts."
  []
  (println "==> [check] clj-kondo purity and lint check (src, test)")
  (let [res (process/shell {:continue true} "clj-kondo" "--lint" "src" "test")]
    (:exit res)))

(defn run-tests
  "Returns the engine test exit code, or 1 if Reflection warnings appear after a passing run.
  Runs namespaces named in `ns-args`, or discovers *_test.clj when empty. Relays captured output."
  [ns-args]
  (println "==> [check] Clojure engine tests with Malli instrumentation and reflection guard")
  (let [cmd (into ["clojure" "-M:test" "-m" "last-minute.coding-challenge-4.test-runner"] ns-args)
        res (apply process/shell {:continue true :out :string :err :string} cmd)
        out (or (:out res) "")
        err (or (:err res) "")
        combined (str out "\n" err)]
    (when-not (str/blank? out) (print out) (flush))
    (when-not (str/blank? err) (errln (str/trimr err)))
    (cond
      (not (zero? (:exit res)))
      (:exit res)

      (str/includes? combined "Reflection warning")
      (do
        (errln "FAIL: Reflection warnings detected during engine test run.")
        1)

      :else 0)))

(defn main-check
  "Runs clj-kondo lint, then engine tests named by `args` if lint passes. Exits on failure."
  [args]
  (let [c1 (run-lint)]
    (if-not (zero? c1)
      (System/exit c1)
      (let [c2 (run-tests args)]
        (when-not (zero? c2)
          (System/exit c2))))))

(defn main-test
  "Runs engine tests named by `args`, or discovers all tests when empty. Exits on failure."
  [args]
  (let [code (run-tests args)]
    (when-not (zero? code)
      (System/exit code))))
