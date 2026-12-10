(ns tune-promise
  "Runnable spike comparing one-factor-at-a-time (OFAT) promise tuning (fixed slope 1.45)
  against 2D joint (slope, buffer) tuning with satisficing guardrails and 10-seed 95%
  confidence intervals on held-out synthetic trips for both cities in data/ext/.
  Run from last_minute/: mise exec -- clojure -M:ext-routing dev/spikes/routing-promise-joint-tuning/tune_promise.clj"
  (:require [clojure.java.io :as io]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-cache :as rcache]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom])
  (:import [java.util Random]))

(defn- collect-base-mins [router ward-table city board]
  (let [wards (raddr/wards-for-city ward-table city)
        rng (Random. 2026)
        cached (rcache/make-cached-router #(gh/route router %) {:key-mode :ward})
        hours [[7 30] [11 0] [14 30] [17 30] [21 30]]
        mins (java.util.ArrayList.)]
    (dotimes [_ 5000]
      (let [w1 (nth wards (.nextInt rng (count wards)))
            w2 (loop [c (nth wards (.nextInt rng (count wards)))]
                 (if (= c w1) (recur (nth wards (.nextInt rng (count wards)))) c))
            p1 (raddr/ward->point ward-table {:province (first w1) :ward (second w1)})
            p2 (raddr/ward->point ward-table {:province (first w2) :ward (second w2)})
            veh (if (< (.nextDouble rng) 0.70) :vehicle/motorbike :vehicle/truck)
            hm (nth hours (.nextInt rng (count hours)))
            prof (gh/select-profile board {:vehicle veh :city city :truck-class :light :departure-hour-min hm})
            res (rcache/route! cached {:board board :city city :from p1 :to p2 :vehicle veh
                                       :departure-hour-min hm
                                       :time-bucket (if (= prof "vn_truck_ban") :peak-ban :open)})]
        (when (= :ok (:status res))
          (.add mins (/ (double (:duration-ms res)) 60000.0)))))
    (vec mins)))

(defn- fmt-ci [m scale fmt-str]
  (format (str fmt-str " +/- " fmt-str " [" fmt-str ", " fmt-str "]")
          (* scale (double (:mean m)))
          (* scale (* 2.0 (double (:se m))))
          (* scale (double (:ci95-low m)))
          (* scale (double (:ci95-high m)))))

(defn- run-city! [ext-data board city]
  (let [ban-area (ext-data/truck-ban-area-on ext-data city "2026-07-05")
        slug (:city-slug ban-area)
        pbf (str ".map-cache/" slug "-center.osm.pbf")
        router (gh/open-router! {:osm-pbf pbf
                                 :graph-cache-dir (str ".map-cache/gh-cache/" slug "-demo")
                                 :ban-area ban-area
                                 :snap-threshold-m 50.0})
        policy (:promise-policy ext-data)]
    (try
      (let [base-mins (collect-base-mins router (:wards ext-data) city board)
            ofat-train (rprom/simulate-regime-trips policy base-mins {:regime :mixed-hub-day :n-trips 10000 :seed 101})
            ofat-model (rprom/fit-promise-model ofat-train 0.90 (:calibration-slope policy))
            joint (rprom/tune-promise-joint
                   policy base-mins
                   {:slopes [1.00 1.15 1.30 1.45 1.60 1.75 1.90 2.05 2.20]
                    :target-percentile 0.90
                    :min-sli 0.90
                    :max-sla-breaches-per-1k 1
                    :train-seeds [101 102 103 104 105]
                    :n-trips-per-seed 4000})
            held-seeds [42 43 44 45 46 47 48 49 50 51]
            ev-ofat (rprom/evaluate-multi-seed policy base-mins ofat-model {:seeds held-seeds :n-trips-per-seed 10000})
            ev-joint (rprom/evaluate-multi-seed policy base-mins (:best-model joint) {:seeds held-seeds :n-trips-per-seed 10000})]
        (println (format "\n=== %s (%d routed legs; 10 held-out seeds x 10,000 trips = 100,000 trips) ==="
                         (:display-city ban-area) (count base-mins)))
        (println "  Response surface slice (train pooled 20,000 trips, buffer at p90 residual):")
        (doseq [c (->> (:candidates joint)
                       (filter #(= 0.0 (- (double (get-in % [:model :buffer-min]))
                                          (double (:buffer-min (rprom/fit-promise-model
                                                                ofat-train 0.90 (get-in % [:model :slope])))))))
                       (take 9))]
          nil)
        (doseq [sl [1.00 1.30 1.45 1.60 1.75 1.90 2.05 2.20]]
          (let [best-at-sl (->> (:candidates joint)
                                (filter #(= sl (get-in % [:model :slope])))
                                (sort-by (juxt (complement :feasible?) :train-mean-promise-min))
                                first)]
            (println (format "    slope=%.2f buf=%4.1fm | feasible=%-5s | train_promise=%5.2fm slack=%4.2fm SLI=%.2f%% p90_late=%4.1fm SLA_br=%d/1k"
                             (double sl)
                             (double (get-in best-at-sl [:model :buffer-min]))
                             (str (:feasible? best-at-sl))
                             (double (:train-mean-promise-min best-at-sl))
                             (double (:train-mean-slack-early-min best-at-sl))
                             (* 100.0 (double (:train-sli best-at-sl)))
                             (double (:train-p90-late-min best-at-sl))
                             (long (:train-sla-breaches best-at-sl))))))
        (doseq [[label ev] [["OFAT baseline (fixed 1.45x)" ev-ofat]
                            ["Joint 2D optimum          " ev-joint]]]
          (let [m (:model ev)]
            (println (format "\n  %s -> %.2fx + %.1f min (held-out 95%% CI across 10 seeds):"
                             label (double (:slope m)) (double (:buffer-min m))))
            (println "    SLI on-time (%):  " (fmt-ci (:sli-on-time-rate ev) 100.0 "%.2f"))
            (println "    Late rate (%):    " (fmt-ci (:late-rate ev) 100.0 "%.2f"))
            (println "    Mean promise (m): " (fmt-ci (:mean-promise-min ev) 1.0 "%.2f"))
            (println "    Early slack (m):  " (fmt-ci (:mean-slack-early-min ev) 1.0 "%.2f"))
            (println "    p90 lateness (m): " (fmt-ci (:p90-late-min ev) 1.0 "%.2f"))
            (println "    SLA breaches /1k: " (fmt-ci (:projected-sla-breaches ev) 1.0 "%.2f")))))
      (finally
        (gh/close-router! router)))))

(let [ext-data (ext-data/load-ext-data "data/ext")
      board (ext-data/vehicle-fit-board-on ext-data "2026-07-05")]
  (doseq [city (:cities ext-data)]
    (run-city! ext-data board city)))
