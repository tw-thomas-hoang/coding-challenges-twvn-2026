(ns last-minute.coding-challenge-4.test-runner
  "Discovers and runs test namespaces with Malli function-schema instrumentation enabled."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :as t]
            [malli.instrument :as mi]))

(defn- path->ns-sym [^java.io.File root ^java.io.File f]
  (let [rel (.toString (.relativize (.toPath root) (.toPath f)))]
    (-> rel
        (str/replace #"\.clj$" "")
        (str/replace "/" ".")
        (str/replace "_" "-")
        symbol)))

(defn- discover-test-namespaces []
  (let [root (io/file "test")]
    (->> (file-seq root)
         (filter #(and (.isFile ^java.io.File %)
                       (str/ends-with? (.getName ^java.io.File %) "_test.clj")))
         (map #(path->ns-sym root %))
         sort
         vec)))

(defn -main
  "Runs test namespaces named by `args`, or discovers *_test.clj under test/ when `args`
  is empty. Enables Malli instrumentation before run-tests, removes it in finally, shuts
  down agent pools, and exits 1 on test failures or errors."
  [& args]
  (let [ns-syms (if (seq args)
                  (mapv symbol args)
                  (discover-test-namespaces))]
    (doseq [n ns-syms]
      (require n))
    (mi/instrument!)
    (let [summary (try
                    (apply t/run-tests ns-syms)
                    (finally
                      (mi/unstrument!)))]
      (shutdown-agents)
      (when (or (pos? (:fail summary)) (pos? (:error summary)))
        (System/exit 1)))))
