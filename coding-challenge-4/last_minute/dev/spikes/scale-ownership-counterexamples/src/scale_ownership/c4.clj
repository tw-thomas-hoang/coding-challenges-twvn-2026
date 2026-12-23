(ns scale-ownership.c4
  "Single-JVM prefix throughput, unique-dispatched hub skew, and retention arithmetic for C4."
  (:require [clojure.java.io :as io]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.shell.data :as sdata])
  (:import [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(defn -main [& _]
  (let [rules    (sdata/load-rules "../load/data")
        state    (dispatch/make-stream-state rules)
        resolver (routes/make-route-resolver (:adjacency rules))
        mapper   (json/object-mapper {:decode-key-fn true})
        n        100000
        t0       (System/nanoTime)
        hub-freq (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
                             r  (io/reader gz)]
                   (reduce (fn [acc line]
                             (let [o (norm/parse-order (json/read-value line mapper))
                                   q (dispatch/dispatch-order! rules state o)]
                               (if (and (not (:duplicate q)) (= "quoted" (:status q)))
                                 (let [e (pricing/evaluate-order rules o resolver)
                                       h [(:vehicle e) (pricing/hub-name-for-day rules (:vehicle e) (:origin-province e) (:post-merger? e) (:created-at o))]]
                                   (update acc h (fnil inc 0)))
                                 acc)))
                           {} (take n (line-seq r))))
        sec      (/ (- (System/nanoTime) t0) 1e9)
        unique-n (reduce + (vals hub-freq))
        [top-hub top-n] (apply max-key val hub-freq)
        share    (/ (double top-n) unique-n)
        b-per-id 386.0]
    (println "C4-PREFIX-AND-SKEW"
             (pr-str {:observed {:prefix-rows n
                                 :unique-dispatched unique-n
                                 :elapsed-s (Double/parseDouble (format "%.2f" sec))
                                 :prefix-orders-per-s (Math/round (/ n sec))
                                 :distinct-hubs (count hub-freq)
                                 :busiest-hub top-hub
                                 :busiest-share (Double/parseDouble (format "%.4f" share))}
                      :inferred {:daily-20m-avg-per-s (Math/round (/ 20000000.0 86400.0))
                                 :burst-10m-10min-per-s (Math/round (/ 10000000.0 600.0))
                                 :ideal-dispatch-equal-cost-factor (Double/parseDouble (format "%.2f" (/ 1.0 share)))
                                 :mem-gb-distinct-ids-from-reported-386b
                                 {:one-day-20m (Double/parseDouble (format "%.1f" (/ (* b-per-id 20000000.0) 1e9)))
                                  :thirty-days-600m (Double/parseDouble (format "%.1f" (/ (* b-per-id 600000000.0) 1e9)))}}})))
  (shutdown-agents))
