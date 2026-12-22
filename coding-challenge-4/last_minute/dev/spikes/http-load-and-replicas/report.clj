;; Tabulates results.jsonl from single.sh and replicas.sh and fits the Universal
;; Scalability Law to the peak completed throughput per replica count.
;; Usage: bb report.clj <results.jsonl>...
(require '[cheshire.core :as json]
         '[clojure.string :as str])

(def rows (mapcat #(map (fn [l] (json/parse-string l true)) (str/split-lines (slurp %))) *command-line-args*))
(defn f [x] (if (number? x) (format "%.2f" (double x)) "na"))
(defn tsv [& xs] (println (str/join "\t" xs)))

(defn usable?
  "A step counts toward capacity when it dropped under 1% of arrivals. Unexpected statuses
  are reported beside it; under random routing they include bookings sent to a replica
  that never saw the hold."
  [r] (and (number? (:iterations r))
           (< (:dropped r) (* 0.01 (max 1 (+ (:iterations r) (:dropped r)))))))

(defn us-per-req [cpu-s r] (when (and cpu-s (pos? (:http_reqs r))) (/ (* 1e6 cpu-s) (:http_reqs r))))

(let [single (filter #(#{"single" "gc" "profiled"} (:phase %)) rows)]
  (when (seq single)
    (println "## single server")
    (tsv "phase" "gc" "R" "target_rps" "http_rps" "dropped" "unexpected" "p50" "p99" "p999" "max"
         "little_L" "srv_us/req" "k6_us/req" "srv_holds_p999" "srv_state_p999" "srv_quote_p999"
         "retries/commands" "invariant")
    (doseq [r single]
      (let [cas (vals (get-in r [:server :cas]))]
        (tsv (:phase r) (or (:gc r) "G1") (:reads_per_hold r) (:target_rps r) (f (:http_rps r)) (:dropped r)
             (:unexpected r)
             (f (get-in r [:latency_ms :p50])) (f (get-in r [:latency_ms :p99]))
             (f (get-in r [:latency_ms :p999])) (f (get-in r [:latency_ms :max]))
             (f (:little_in_flight r)) (f (us-per-req (:server_cpu_s r) r)) (f (us-per-req (:k6_cpu_s r) r))
             (f (get-in r [:server :holds_p999_ms]))
             (f (get-in r [:server :state_p999_ms])) (f (get-in r [:server :quote_p999_ms]))
             (str (reduce + (map :retries cas)) "/" (reduce + (map :commands cas)))
             (if (get-in r [:invariant :ok]) "ok" "VIOLATED"))))))

(let [over (filter #(= "oversubscribe" (:phase %)) rows)]
  (when (seq over)
    (println "## oversubscription (5 kg parcels)")
    (tsv "n" "policy" "holds_201" "books_200" "unexpected" "hubs_over_capacity" "max_acked/capacity" "invariant")
    (doseq [r over]
      (let [hs (get-in r [:invariant :hubs])]
        (tsv (:n r) (:policy r) (:holds_201 r) (:books_200 r) (:unexpected r)
             (count (filter :violated hs))
             (f (when (every? #(and (number? (:capacity_g %)) (pos? (:capacity_g %))) hs)
                  (reduce max 0 (map #(/ (double (:acked_g %)) (:capacity_g %)) hs))))
             (if (get-in r [:invariant :ok]) "ok" "VIOLATED"))))))

(let [ladder (filter #(= "ladder" (:phase %)) rows)]
  (when (seq ladder)
    (println "## ladder")
    (tsv "n" "policy" "target_rps" "http_rps" "dropped" "unexpected" "p99" "max" "invariant")
    (doseq [r ladder]
      (tsv (:n r) (:policy r) (:target_rps r) (f (:http_rps r)) (:dropped r) (:unexpected r)
           (f (get-in r [:latency_ms :p99])) (f (get-in r [:latency_ms :max]))
           (if (get-in r [:invariant :ok]) "ok" "VIOLATED")))
    (println "## USL fit: C(N) = N / (1 + a(N-1) + b N(N-1)), peak usable http_rps per N")
    (doseq [[policy rs] (group-by :policy ladder)]
      (let [peak (into (sorted-map)
                       (for [[n xs] (group-by :n rs)
                             :let [ok (filter usable? xs)]
                             :when (seq ok)]
                         [n (apply max (map :http_rps ok))]))
            x1 (get peak 1)
            obs (when (and (number? x1) (pos? x1)) (for [[n x] peak] [n (/ x x1)]))
            model (fn [a b n] (/ n (+ 1 (* a (dec n)) (* b n (dec n)))))
            sse (fn [a b] (reduce + (for [[n c] obs] (Math/pow (- c (model a b n)) 2))))
            [a b] (when (seq obs)
                    (apply min-key #(apply sse %)
                           (for [a (range 0 1.0001 0.005) b (range 0 0.2001 0.0005)] [a b])))]
        (if-not (seq obs)
          (println (str "policy=" policy " USL fit skipped: no positive usable N=1 baseline"))
          (println (str "policy=" policy " X(1)=" (f x1) " alpha=" (f a) " beta=" (format "%.4f" (double b))
                      (when (pos? b) (str " N*=" (f (Math/sqrt (/ (- 1 a) b))))))))
        (doseq [[n c] obs]
          (println (str "  N=" n " observed=" (f c) " fitted=" (f (model a b n))
                        " residual=" (f (- c (model a b n))))))))))
