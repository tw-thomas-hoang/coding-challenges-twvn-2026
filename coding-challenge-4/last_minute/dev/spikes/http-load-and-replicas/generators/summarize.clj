;; Summarizes generators/run.sh output: one TSV row per arm, condition and round.
;; Usage: bb summarize.clj <raw-dir>
(require '[cheshire.core :as json]
         '[clojure.java.io :as io]
         '[clojure.string :as str])

(def raw (io/file (first *command-line-args*)))

(defn k6-row [stem]
  (let [m (:metrics (json/parse-string (slurp (str stem "-summary.json")) true))
        v (fn [k stat] (get-in m [k :values (keyword stat)]))]
    {:completed (long (or (v :http_reqs "count") 0))
     :dropped (long (or (v :dropped_iterations "count") 0))
     :bad (long (or (v :bench_bad_status "count") 0))
     :ord (mapv #(v :http_req_duration %) ["med" "p(99)" "p(99.9)" "max"])
     :intended [(v :bench_from_intended "p(99.9)") (v :bench_from_intended "max")]
     :lag-max (v :bench_start_lag "max")}))

(defn gatling-row [stem]
  (let [line (some #(when (str/starts-with? % "BENCH_RESULT ") (subs % 13))
                   (str/split-lines (slurp (str stem ".log"))))
        r (json/parse-string line true)]
    {:completed (:completed r)
     :dropped (- (:offered r) (:completed r))
     :bad (:bad_status r)
     :ord (mapv (:ordinary r) [:p50_ms :p99_ms :p999_ms :max_ms])
     :intended (mapv (:from_intended r) [:p999_ms :max_ms])
     :lag-max (get-in r [:start_lag :max_ms])}))

(defn fmt [x] (if (number? x) (format "%.2f" (double x)) "na"))

(println (str/join "\t" ["arm" "condition" "run" "completed" "dropped" "bad" "p50" "p99" "p999" "max"
                         "intended_p999" "intended_max" "start_lag_max" "server_count" "server_p999"
                         "server_max"]))
(doseq [run (range 1 6) condition ["baseline" "stall"] arm ["k6-ample" "k6-starved" "gatling"]]
  (let [stem (str raw "/" arm "-" condition "-" run)
        row ((if (= arm "gatling") gatling-row k6-row) stem)
        s (get-in (json/parse-string (slurp (str stem "-metrics.json")) true)
                  [:routes (keyword "GET /hub-state")])]
    (println (str/join "\t" (concat [arm condition run (:completed row) (:dropped row) (:bad row)]
                                    (map fmt (:ord row)) (map fmt (:intended row)) [(fmt (:lag-max row))]
                                    [(:count s) (fmt (:p999_ms s)) (fmt (:max_ms s))])))))
