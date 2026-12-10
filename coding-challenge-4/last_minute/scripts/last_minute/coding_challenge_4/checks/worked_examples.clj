(ns last-minute.coding-challenge-4.checks.worked-examples
  "Runs all 19 blocks (22 orders) of ../examples/worked-examples.json through ./run.sh."
  (:require [babashka.process :as process]
            [cheshire.core :as json]
            [clojure.string :as str]))

(def ^:private expected-key-order
  ["order_id" "status" "lane" "chargeable_g" "base" "surcharge" "total"
   "distance_km" "pickup_date" "promised_date" "duplicate" "reason"])

(defn- extract-json-keys [line]
  (mapv second (re-seq #"\"([a-z_]+)\"\s*:" line)))

(defn main
  "Runs each block of worked-examples.json through ./run.sh using `args` (optional data-dir
  and examples-path, defaulting to ../data and ../examples/worked-examples.json).
  Checks parsed equality, brief key order, and integer-only JSON numbers; exits 1 on failure."
  [args]
  (let [data-dir (or (first args) "../data")
        examples-path (or (second args) "../examples/worked-examples.json")
        blocks (json/parse-string (slurp examples-path) true)
        failures (atom 0)
        total-orders (atom 0)]
    (process/shell {:out :inherit :err :inherit} "./run.sh" "--setup-only")
    (doseq [{:keys [name orders expected]} blocks]
      (let [stdin-str (str (str/join "\n" (map json/generate-string orders)) "\n")
            res (process/shell {:continue true :in stdin-str :out :string :err :string}
                               "./run.sh" data-dir)
            raw-lines (if (str/blank? (:out res)) [] (str/split-lines (:out res)))
            parsed (mapv #(json/parse-string % true) raw-lines)
            float-line (some #(when (re-find #":\s*-?\d+\.\d+" %) %) raw-lines)
            bad-order (some #(when (not= expected-key-order (extract-json-keys %)) %) raw-lines)]
        (swap! total-orders + (count orders))
        (cond
          (not (zero? (:exit res)))
          (do
            (swap! failures inc)
            (println "FAIL" name "- non-zero exit:" (:exit res) (:err res)))

          float-line
          (do
            (swap! failures inc)
            (println "FAIL" name "- non-integer JSON number printed:" float-line))

          bad-order
          (do
            (swap! failures inc)
            (println "FAIL" name "- unexpected JSON key order:" bad-order))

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
    (when (pos? @failures)
      (System/exit 1))))
