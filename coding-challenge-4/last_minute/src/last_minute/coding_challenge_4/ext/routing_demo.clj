(ns last-minute.coding-challenge-4.ext.routing-demo
  "Minimal post-baseline routing extension demo behind `mise exec -- bb ext:routing-demo`.
  Shows how to extend the challenge's ward-level seed data with free OpenStreetMap data
  and in-process GraphHopper 11.1 inside an 8-hour box:
  1. Minimal 2-vehicle EDN gate (motorbike or truck, or flag)
  2. Ward-level centroid bridge (reusing core.normalize/normalize-name)
  3. In-process GraphHopper 11.1 (motorbike, truck, Hanoi peak truck-ban window, 50 m snap guard)
  4. Ward-keyed route cache on one seeded Hanoi hub-day (5,000 orders)
  5. Last-mile SLI / SLO / SLA sensitivity table (p50, p90, p95) beside promised_date."
  (:require [clojure.java.io :as io]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-cache :as rcache]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf])
  (:import [java.util Arrays Random]))

(set! *warn-on-reflection* true)

(defn- percentile ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(def ^:private sample-orders
  [{:order-id "DEMO-BIKE-01"
    :promised-date "2026-07-05"
    :from {:province "TP. Hà Nội" :ward "Phường Kim Mã"}
    :to {:province "Hà Nội" :ward "Phường Hàng Bạc"}
    :chargeable-weight-g 4500
    :actual-weight-g 4500
    :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
    :road-access :alley
    :departure-hour-min [7 30]
    :linehaul-km 4}
   {:order-id "DEMO-TRUCK-PEAK-02"
    :promised-date "2026-07-05"
    :from {:province "Hà Nội" :ward "Kim Mã"}
    :to {:province "Hà Nội" :ward "Hoàn Kiếm"}
    :chargeable-weight-g 60000
    :actual-weight-g 60000
    :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
    :road-access :main
    :departure-hour-min [7 30]
    :linehaul-km 6}
   {:order-id "DEMO-TRUCK-MIDDAY-03"
    :promised-date "2026-07-05"
    :from {:province "Hà Nội" :ward "Kim Mã"}
    :to {:province "Hà Nội" :ward "Hoàn Kiếm"}
    :chargeable-weight-g 60000
    :actual-weight-g 60000
    :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
    :road-access :main
    :departure-hour-min [11 0]
    :linehaul-km 6}
   {:order-id "DEMO-FLAG-ALLEY-04"
    :promised-date "2026-07-07"
    :from {:province "Hà Nội" :ward "Bạch Mai"}
    :to {:province "Hà Nội" :ward "Hàng Đào"}
    :chargeable-weight-g 120000
    :actual-weight-g 120000
    :dimensions {:length-cm 100 :width-cm 70 :height-cm 60}
    :road-access :alley
    :departure-hour-min [11 0]
    :linehaul-km 10}])

(defn- run-hub-day-benchmark [router key-mode n-orders]
  (let [wards (vec (keys raddr/default-hanoi-wards))
        rng (Random. 2026)
        cached (rcache/make-cached-router #(gh/route router %) {:key-mode key-mode})
        lat-us (double-array n-orders)
        base-mins (java.util.ArrayList.)
        hours [[7 30] [11 0] [14 30] [17 30] [21 30]]
        t0 (System/nanoTime)]
    (dotimes [i n-orders]
      (let [w1 (nth wards (.nextInt rng (count wards)))
            w2 (loop [cand (nth wards (.nextInt rng (count wards)))]
                 (if (= cand w1) (recur (nth wards (.nextInt rng (count wards)))) cand))
            p1 (raddr/ward->point raddr/default-hanoi-wards {:province (first w1) :ward (second w1)})
            p2 (raddr/ward->point raddr/default-hanoi-wards {:province (first w2) :ward (second w2)})
            veh (if (< (.nextDouble rng) 0.70) :vehicle/motorbike :vehicle/truck)
            hm (nth hours (.nextInt rng (count hours)))
            prof (gh/select-profile {:vehicle veh :truck-class :light :departure-hour-min hm})
            req {:from p1 :to p2 :vehicle veh :departure-hour-min hm
                 :time-bucket (if (= prof "vn_truck_ban") :peak-ban :open)}
            s0 (System/nanoTime)
            res (rcache/route! cached req)
            dt-us (/ (double (- (System/nanoTime) s0)) 1000.0)]
        (aset lat-us i dt-us)
        (when (= :ok (:status res))
          (.add base-mins (/ (double (:duration-ms res)) 60000.0)))))
    (let [total-ms (/ (double (- (System/nanoTime) t0)) 1e6)
          st (rcache/stats cached)]
      (Arrays/sort lat-us)
      {:key-mode key-mode
       :n n-orders
       :hit-rate (:hit-rate st)
       :hits (:hits st)
       :misses (:misses st)
       :entries (:size st)
       :total-ms total-ms
       :p50-us (percentile lat-us 0.50)
       :p95-us (percentile lat-us 0.95)
       :p99-us (percentile lat-us 0.99)
       :base-mins (vec base-mins)})))

(defn -main
  "Runs the minimal post-baseline routing extension demo using data-ext/hanoi-center.osm.pbf
  (or data-ext/vietnam-261209.osm.pbf if the Hanoi slice is absent)."
  [& _args]
  (let [pbf (or (System/getenv "CC4_OSM_PBF")
                (if (.exists (io/file "data-ext/hanoi-center.osm.pbf"))
                  "data-ext/hanoi-center.osm.pbf"
                  "data-ext/vietnam-261209.osm.pbf"))]
    (when-not (.exists (io/file pbf))
      (binding [*out* *err*]
        (println "ERROR: OSM extract not found at" pbf)
        (println "Run `mise exec -- bb ext:fetch-osm` first."))
      (System/exit 2))
    (let [router (gh/open-router! {:osm-pbf pbf
                                   :graph-cache-dir ".gh-cache/hanoi-demo"
                                   :snap-threshold-m 50.0})]
      (try
        (println "=== CC4 Minimal Routing Extension Demo (free OSM + in-process GraphHopper 11.1) ===")
        (println "OSM extract:" pbf)
        (println "\n--- 1. End-to-end sample quotes (2-vehicle gate + ward bridge + routing + p90/p50 promise) ---")
        (let [cached (rcache/make-cached-router #(gh/route router %) {:key-mode :ward})]
          (doseq [o sample-orders]
            (let [from-pt (raddr/ward->point raddr/default-hanoi-wards (:from o))
                  to-pt (raddr/ward->point raddr/default-hanoi-wards (:to o))
                  fit (vf/decide-vehicle vf/default-policy
                                         (assoc o :in-ban-zone? (boolean (:in-ban-zone? to-pt))))
                  last-mile-veh (or (:vehicle fit) :vehicle/truck)
                  prof (gh/select-profile {:vehicle last-mile-veh
                                           :truck-class :light
                                           :departure-hour-min (:departure-hour-min o)})
                  route-res (rcache/route! cached
                                           {:from from-pt
                                            :to to-pt
                                            :vehicle last-mile-veh
                                            :departure-hour-min (:departure-hour-min o)
                                            :time-bucket (if (= prof "vn_truck_ban") :peak-ban :open)})
                  enriched (rprom/attach-last-mile-promise
                            {:order-id (:order-id o) :promised-date (:promised-date o)}
                            route-res
                            rprom/default-promise-policy)]
              (println (format "  %-22s | gate=%-6s (%s) | route=%-13s profile=%-12s dist=%s | promised_date=%s | last_mile_p90=%s (p50=%s)"
                               (:order-id o)
                               (name (:decision fit))
                               (name (:reason fit))
                               (name (:status route-res))
                               (:profile route-res)
                               (if (= :ok (:status route-res))
                                 (format "%.0fm" (double (:distance-m route-res)))
                                 (format "snap=%.0fm" (double (or (:snap-distance-m route-res) 0.0))))
                               (:promised-date enriched)
                               (if-let [lm (:last-mile-promise enriched)]
                                 (format "%.1fmin" (double (:eta-min lm)))
                                 "n/a")
                               (if-let [lm (:last-mile-promise enriched)]
                                 (format "%.1fmin" (double (:p50-eta-min lm)))
                                 "n/a"))))))

        (println "\n--- 2. Seeded Hanoi hub-day cache benchmark (5,000 orders across 12 wards) ---")
        (let [res (run-hub-day-benchmark router :ward 5000)]
          (println (format "  ward-keyed cache | hit=%.2f%% (%d/%d, %d entries) | total=%.1f ms | p50=%.1f us p95=%.1f us p99=%.1f us"
                           (* 100.0 (double (:hit-rate res)))
                           (:hits res) (:n res) (:entries res)
                           (double (:total-ms res))
                           (double (:p50-us res))
                           (double (:p95-us res))
                           (double (:p99-us res))))

          (println "\n--- 3. Calibrated Hanoi SLO / SLA candidates (10,000 held-out trips; trained on separate 10,000 trips) ---")
          (let [train-trips (rprom/simulate-regime-trips (:base-mins res)
                                                         {:regime :mixed-hub-day :n-trips 10000 :seed 101 :percentile :p90})
                held-out (rprom/simulate-regime-trips (:base-mins res)
                                                      {:regime :mixed-hub-day :n-trips 10000 :seed 42 :percentile :p90})
                naive-ev (rprom/evaluate-slo-and-sla held-out {:hub-day-orders 1000 :slo-target 0.90 :sla-grace-min 10.0 :sla-credit-vnd 15000})
                model-p90 (rprom/fit-promise-model train-trips 0.90)]
            (println (format "  naive 2.04x | SLI=%.2f%% late=%.2f%% | promise=%.1fmin | SLA(+10m) breaches=%d/1k (%d VND/day)"
                             (* 100.0 (double (:sli-on-time-rate naive-ev)))
                             (* 100.0 (double (:late-rate naive-ev)))
                             (double (:mean-promise-min naive-ev))
                             (long (:projected-sla-breaches naive-ev))
                             (long (:projected-sla-credit-vnd naive-ev))))
            (doseq [[label target] [["p50" 0.50] ["p90" 0.90] ["p95" 0.95]]]
              (let [m (rprom/fit-promise-model train-trips target)
                    quoted (rprom/apply-promise-model held-out m)
                    ev (rprom/evaluate-slo-and-sla quoted {:hub-day-orders 1000
                                                           :slo-target target
                                                           :sla-grace-min 10.0
                                                           :sla-credit-vnd 15000})]
                (println (format "  %-4s (1.45x+%4.1fm) | SLI=%.2f%% late=%.2f%% | promise=%.1fmin slack=%.1fmin p90_late=%.1fmin | budget=%d/1k proj_late=%d/1k | SLA(+10m) breaches=%d/1k (%d VND/day)"
                                 label
                                 (double (:buffer-min m))
                                 (* 100.0 (double (:sli-on-time-rate ev)))
                                 (* 100.0 (double (:late-rate ev)))
                                 (double (:mean-promise-min ev))
                                 (double (:mean-slack-early-min ev))
                                 (double (:p90-late-min ev))
                                 (long (:error-budget-parcels ev))
                                 (long (:projected-late-parcels ev))
                                 (long (:projected-sla-breaches ev))
                                 (long (:projected-sla-credit-vnd ev))))))

            (println (format "\n--- 4. Regime sensitivity under calibrated p90 promise (1.45x + %.1f min, 10,000 trips/regime) ---"
                             (double (:buffer-min model-p90))))
            (doseq [reg [:normal :rush-hour :rain :ban-window :mixed-hub-day]]
              (let [raw (rprom/simulate-regime-trips (:base-mins res)
                                                     {:regime reg :n-trips 10000 :seed 42 :percentile :p90})
                    quoted (rprom/apply-promise-model raw model-p90)
                    ev (rprom/evaluate-slo-and-sla quoted {:hub-day-orders 1000
                                                           :slo-target 0.90
                                                           :sla-grace-min 10.0
                                                           :sla-credit-vnd 15000})]
                (println (format "  %-14s | SLI=%.2f%% late=%.2f%% | burn=%.1fx of 100/1k budget | p90_late=%.1fmin | SLA(+10m) breaches=%d/1k (%d VND/day)"
                                 (name reg)
                                 (* 100.0 (double (:sli-on-time-rate ev)))
                                 (* 100.0 (double (:late-rate ev)))
                                 (double (:budget-burn-ratio ev))
                                 (double (:p90-late-min ev))
                                 (long (:projected-sla-breaches ev))
                                 (long (:projected-sla-credit-vnd ev))))))))
        (finally
          (gh/close-router! router))))))
