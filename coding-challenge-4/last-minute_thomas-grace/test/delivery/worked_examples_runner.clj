(ns delivery.worked-examples-runner
  "End-to-end runner for examples/worked-examples.json through ./run.sh."
  (:require [clojure.java.io :as io]
            [delivery.shell.stream :as stream]
            [jsonista.core :as jsonista])
  (:import [java.io BufferedReader InputStreamReader OutputStreamWriter]
           [java.nio.charset StandardCharsets]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(defn- run-cli-block [^String run-sh ^String data-dir orders]
  (let [^"[Ljava.lang.String;" cmd (into-array String [run-sh data-dir])
        pb (ProcessBuilder. cmd)
        proc (.start pb)
        err-fut (future (slurp (.getErrorStream proc) :encoding "UTF-8"))]
    (with-open [w (OutputStreamWriter. (.getOutputStream proc) StandardCharsets/UTF_8)]
      (doseq [o orders]
        (.write w (stream/write-json-line o))
        (.write w "\n")))
    (let [raw-lines (with-open [r (BufferedReader. (InputStreamReader. (.getInputStream proc) StandardCharsets/UTF_8))]
                      (vec (line-seq r)))
          code (.waitFor proc)
          err @err-fut]
      (when-not (zero? code)
        (throw (ex-info (str "./run.sh exited with code " code) {:code code :stderr err})))
      raw-lines)))

(defn -main [& [run-sh data-dir examples-path]]
  (let [blocks (jsonista/read-value (io/file examples-path) read-mapper)
        failures (atom 0)
        total-orders (atom 0)]
    (doseq [{:keys [name orders expected]} blocks]
      (let [raw-lines (run-cli-block run-sh data-dir orders)
            parsed (mapv stream/read-json-line raw-lines)
            float-line (some #(when (re-find #":\s*-?\d+\.\d+" %) %) raw-lines)]
        (swap! total-orders + (count orders))
        (cond
          (some? float-line)
          (do
            (swap! failures inc)
            (println "FAIL" name "- non-integer JSON number printed:" float-line))

          (not= parsed expected)
          (do
            (swap! failures inc)
            (println "FAIL" name)
            (println "  expected:" (pr-str expected))
            (println "  actual  :" (pr-str parsed)))

          :else
          (println "PASS" name (str "(" (count orders) " orders)")))))
    (println (format "Worked examples summary: %d/%d blocks passed (%d orders)."
                     (- (count blocks) @failures) (count blocks) @total-orders))
    (shutdown-agents)
    (when (pos? @failures)
      (System/exit 1))))
