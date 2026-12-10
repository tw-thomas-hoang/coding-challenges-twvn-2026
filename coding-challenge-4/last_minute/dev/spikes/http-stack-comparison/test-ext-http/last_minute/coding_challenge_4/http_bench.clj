(ns last-minute.coding-challenge-4.http-bench
  "Burst load and server launcher for the HTTP stack comparison.
  serve <jdk|jetty|httpkit> <port>      start one adapter, print READY, block
  burst <base-url> <workload> <n> <conc> fire n requests, at most conc in flight; workload is
                                        preview (POST /quote-preview) or holds (POST /holds,
                                        unique ids; 201 and 409 both count as success)"
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.http-contract :as contract]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net.http HttpClient]
           [java.util.concurrent Executors Future Semaphore]))

(set! *warn-on-reflection* true)

(def ^:private preview-body
  (json/write-value-as-string
   {:order_id "prev-1" :created_at "2025-06-30" :weight_g 1500
    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
    :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}}))

(defn- workload [kind run-id i]
  (case kind
    "preview" ["/quote-preview" preview-body #{200}]
    "holds" ["/holds"
             (json/write-value-as-string
              {:hold_id (str run-id "-" i) :account_id (str run-id "-acct-" i) :vehicle "motorbike"
               :hub "Hồ Chí Minh" :day "2025-08-01" :weight_g 1 :now_epoch_s 1751241600})
             #{201 409}]))

(defn- pct [^longs sorted p]
  (aget sorted (min (dec (alength sorted)) (long (Math/floor (* p (alength sorted)))))))

(defn burst
  "Returns {:n :errors :p50-ms :p99-ms :max-ms :wall-ms :rps :error-sample}."
  [base-url kind n conc]
  (let [^HttpClient c (contract/client)
        run-id (str kind "-" (System/nanoTime))
        sem (Semaphore. conc)
        pool (Executors/newVirtualThreadPerTaskExecutor)
        t-start (System/nanoTime)
        futs (mapv (fn [i]
                     (.submit pool ^Callable
                              (fn []
                                (.acquire sem)
                                (try
                                  (let [[path body ok] (workload kind run-id i)
                                        t (System/nanoTime)
                                        r (contract/request c base-url "POST" path body)]
                                    [(- (System/nanoTime) t) (contains? ok (:status r))
                                     (or (:exception r) (:status r))])
                                  (finally (.release sem))))))
                   (range n))
        results (mapv #(.get ^Future %) futs)
        wall-ns (- (System/nanoTime) t-start)
        lat (long-array (sort (map first results)))
        bad (remove second results)]
    (.shutdown pool)
    {:n n :conc conc :errors (count bad) :error-rate (double (/ (count bad) n))
     :p50-ms (/ (pct lat 0.50) 1e6) :p99-ms (/ (pct lat 0.99) 1e6) :max-ms (/ (aget lat (dec n)) 1e6)
     :wall-ms (/ wall-ns 1e6) :rps (/ n (/ wall-ns 1e9))
     :error-sample (frequencies (map #(nth % 2) bad))}))

(defn -main [mode & args]
  (case mode
    "serve" (let [[adapter port] args
                  h (contract/start! adapter (data/load-rules "../data") (parse-long port))]
              (println "READY" (:port h))
              @(promise))
    "burst" (let [[base kind n conc] args]
              (prn (burst base kind (parse-long n) (parse-long conc)))
              (shutdown-agents))
    ;; warm both sides with 2000 previews, then 3 measured bursts per workload
    "suite" (let [[base n conc] args
                  n (parse-long (or n "5000"))
                  conc (parse-long (or conc "256"))]
              (burst base "preview" 2000 64)
              (doseq [kind ["preview" "holds"], run [1 2 3]]
                (prn (assoc (burst base kind n conc) :workload kind :run run)))
              (shutdown-agents))))
