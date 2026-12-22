(ns bench-routing
  "Throwaway benchmark spike for three empirical routing choices:
  1. In-process GraphHopper 11.1 latency/throughput vs localhost HTTP (7 warmed runs).
  2. Cache key design (:exact vs :cell-100m vs :cell-250m vs :ward) on a seeded 1,000-order hub-day.
  3. Silent-snap guard threshold sweep (25 m vs 50 m vs 100 m) across 50 city pairs.

  Load without routing, then generate fixtures without downloaded maps:
    mise exec -- clojure -M:ext-routing -i dev/spikes/routing-inprocess-and-cache/bench_routing.clj -e '(bench-routing/-main \"--fixtures-only\")'
  Run the benchmark by omitting --fixtures-only. Options: --city <slug> (hanoi by
  default), --date <YYYY-MM-DD>, --data-dir <dir>, --map-cache-dir <dir>,
  --graph-cache-root <dir>, and --osm-pbf <file>. Loading this file does not run it."
  (:require [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-demo :as rdemo]
            [last-minute.coding-challenge-4.ext.routing-cache :as rcache]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh])
  (:import [java.util Arrays Random]))

(defn- percentile ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(defn- median ^double [xs]
  (let [arr (double-array (sort xs))]
    (percentile arr 0.50)))

(defn- gen-50-pairs [ward-table city]
  (let [wards (raddr/wards-for-city ward-table city)
        rng (Random. 42)]
    (vec
     (for [i (range 50)]
       (let [w1 (nth wards (.nextInt rng (count wards)))
             w2 (loop [cand (nth wards (.nextInt rng (count wards)))]
                  (if (= cand w1) (recur (nth wards (.nextInt rng (count wards)))) cand))
             p1 (raddr/ward->seeded-point ward-table {:province (first w1) :ward (second w1)} (str "O-" i))
             p2 (raddr/ward->seeded-point ward-table {:province (first w2) :ward (second w2)} (str "D-" i))]
         {:from p1 :to p2})))))

(defn- gen-hub-day-orders
  "Seeded city hub-day orders from 30 merchant hubs to 250 repeating customer
  spots, with 70% motorbike and 30% light-truck requests at mixed hours."
  [ward-table city board n]
  (let [wards (raddr/wards-for-city ward-table city)
        rng (Random. 2026)
        shops (vec (for [i (range 30)]
                     (let [w (nth wards (.nextInt rng (count wards)))]
                       (raddr/ward->seeded-point ward-table
                                                 {:province (first w) :ward (second w)}
                                                 (str "SHOP-" i)))))
        customers (vec (for [i (range 250)]
                         (let [w (nth wards (.nextInt rng (count wards)))]
                           (raddr/ward->seeded-point ward-table
                                                     {:province (first w) :ward (second w)}
                                                     (str "CUST-" i)))))
        hours [[7 30] [11 0] [14 30] [17 30] [19 45] [21 30]]]
    (vec
     (for [_ (range n)]
       (let [shop (nth shops (.nextInt rng (count shops)))
             cust (nth customers (.nextInt rng (count customers)))
             veh (if (< (.nextDouble rng) 0.70) :vehicle/motorbike :vehicle/truck)
             hm (nth hours (.nextInt rng (count hours)))
             profile (gh/select-profile board {:vehicle veh :city city :truck-class :light
                                                :departure-hour-min hm})]
         {:board board
          :city city
          :from shop
          :to cust
          :vehicle veh
          :truck-class :light
          :profile profile
          :departure-hour-min hm
          :time-bucket (if (= profile "vn_truck_ban") :peak-ban :open)})))))

(defn fixture-inputs
  "Loads dated city policy and builds both seeded fixture sets without reading maps
  or opening a router. Rejects unknown cities and cities with fewer than two wards."
  [{:keys [data-dir city-slug date]
    :or {data-dir "data/ext" city-slug "hanoi" date "2026-07-05"}}]
  (let [loaded (ext-data/load-ext-data data-dir)
        board (ext-data/vehicle-fit-board-on loaded date)
        ban-area (some (fn [city]
                         (let [area (ext-data/truck-ban-area-on loaded city date)]
                           (when (= city-slug (:city-slug area)) area)))
                       (:cities loaded))
        city (:city ban-area)
        ward-table (:wards loaded)]
    (when-not (and board ban-area)
      (throw (ex-info "No effective routing policy for city/date; check --city and --date"
                      {:city-slug city-slug :date date})))
    (when (< (count (raddr/wards-for-city ward-table city)) 2)
      (throw (ex-info "Routing fixtures require at least two wards for the selected city"
                      {:city city})))
    {:city city
     :board board
     :ban-area ban-area
     :pairs (gen-50-pairs ward-table city)
     :orders (gen-hub-day-orders ward-table city board 1000)}))

(defn- run-benchmark! [{:keys [city board ban-area pairs orders]} options]
  (let [pbf (or (rdemo/resolve-pbf-for-slug (:city-slug ban-area) options)
                (throw (ex-info "No OSM extract; run bb ext:fetch-osm or set --osm-pbf"
                                {:city city})))
        cache-dir (rdemo/graph-cache-dir {:osm-pbf pbf :ban-area ban-area
                                          :cache-root (get options :graph-cache-root ".map-cache/gh-cache")
                                          :cache-name (str (:city-slug ban-area) "-spike")})
        t0 (System/nanoTime)
        router (gh/open-router! {:osm-pbf pbf :graph-cache-dir cache-dir :ban-area ban-area
                                 :snap-threshold-m 50.0})
        open-ms (/ (double (- (System/nanoTime) t0)) 1e6)]
    (try
      (println (format "=== GraphHopper 11.1 in-process open/load (%s): %.1f ms ===" pbf open-ms))

      ;; 1. Uncached in-process latency (50 pairs x 10 = 500 routes/run, 2 warmup + 7 measured runs)
      (let [run-pass (fn []
                       (let [start (System/nanoTime)
                             ok-cnt (volatile! 0)
                             err-cnt (volatile! 0)
                             dist-sum (volatile! 0.0)]
                         (dotimes [_ 10]
                           (doseq [{:keys [from to]} pairs]
                             (let [res (gh/route router {:board board :city city :from from :to to
                                                         :vehicle :vehicle/motorbike :profile "vn_motorbike"
                                                         :departure-hour-min [11 0]})]
                               (if (= :ok (:status res))
                                 (do (vswap! ok-cnt inc)
                                     (vswap! dist-sum + (double (:distance-m res))))
                                 (vswap! err-cnt inc)))))
                         {:ms (/ (double (- (System/nanoTime) start)) 1e6)
                          :ok @ok-cnt :err @err-cnt :dist-sum @dist-sum}))]
        (dotimes [_ 2] (run-pass))
        (let [runs (vec (repeatedly 7 run-pass))
              ms-vals (mapv :ms runs)
              med-ms (median ms-vals)
              min-ms (apply min ms-vals)
              max-ms (apply max ms-vals)
              med-per-route (/ med-ms 500.0)
              rps (/ 500000.0 med-ms)]
          (println "\n=== Experiment A: In-process GraphHopper 11.1 (500 vn_motorbike routes/run, 7 warmed runs) ===")
          (println (format "  median: %.2f ms (%.3f ms/route, %.0f routes/s) | range: %.2f..%.2f ms"
                           med-ms med-per-route rps min-ms max-ms))
          (println (format "  work check (run 1): ok=%d err=%d total_dist_km=%.1f"
                           (:ok (first runs)) (:err (first runs)) (/ (double (:dist-sum (first runs))) 1000.0)))))

      ;; 2. Cache key design comparison on 1,000 seeded hub-day orders
      (let [;; Exact baseline distances for distortion comparison
            exact-dists (mapv (fn [req]
                                (let [r (gh/route router req)]
                                  (when (= :ok (:status r)) (double (:distance-m r)))))
                              orders)]
        (println (format "\n=== Experiment B: Cache key design on 1,000 seeded %s hub-day orders ===" city))
        (doseq [mode [:exact :cell-100m :cell-250m :ward]]
          (let [cr (rcache/make-cached-router #(gh/route router %) {:key-mode mode})
                lat-us (double-array (count orders))
                diffs (java.util.ArrayList.)
                t-start (System/nanoTime)]
            (dotimes [i (count orders)]
              (let [req (nth orders i)
                    s0 (System/nanoTime)
                    res (rcache/route! cr req)
                    dt-us (/ (double (- (System/nanoTime) s0)) 1000.0)]
                (aset lat-us i dt-us)
                (when (and (= :ok (:status res)) (some? (nth exact-dists i)))
                  (.add diffs (Math/abs (- (double (:distance-m res)) (double (nth exact-dists i))))))))
            (let [total-ms (/ (double (- (System/nanoTime) t-start)) 1e6)
                  st (rcache/stats cr)
                  _ (Arrays/sort lat-us)
                  p50-us (percentile lat-us 0.50)
                  p95-us (percentile lat-us 0.95)
                  p99-us (percentile lat-us 0.99)
                  diff-arr (double-array (.size diffs))
                  _ (dotimes [i (.size diffs)] (aset diff-arr i (double (.get diffs i))))
                  _ (Arrays/sort diff-arr)
                  p50-err (percentile diff-arr 0.50)
                  p95-err (percentile diff-arr 0.95)]
              (println (format "  %-10s | hit=%.1f%% (%d/%d, entries=%d) | total=%.1f ms | p50=%.1f us p95=%.1f us p99=%.1f us | dist-err p50=%.0f m p95=%.0f m"
                               (name mode) (* 100.0 (double (:hit-rate st)))
                               (:hits st) (:total st) (:size st)
                               total-ms p50-us p95-us p99-us p50-err p95-err))))))

      ;; 3. Silent-snap threshold sweep (25 m, 50 m, 100 m) on 50 pairs
      (do
        (println (format "\n=== Experiment C: Silent-snap threshold sweep (50 seeded %s pairs) ===" city))
        (doseq [prof ["vn_motorbike" "vn_truck" "vn_truck_ban"]
                thresh [25.0 50.0 100.0]]
          (let [res-list (mapv (fn [{:keys [from to]}]
                                 (gh/route router {:board board :city city :from from :to to
                                                   :vehicle (if (= prof "vn_motorbike")
                                                              :vehicle/motorbike :vehicle/truck)
                                                   :truck-class :light :profile prof :snap-threshold-m thresh}))
                               pairs)
                freqs (frequencies (map :status res-list))]
            (println (format "  %-13s @ %5.1f m | ok=%2d snap-rejected=%2d no-route=%2d"
                             prof thresh (get freqs :ok 0) (get freqs :snap-rejected 0) (get freqs :no-route 0))))))
      (finally
        (gh/close-router! router)))))

(defn- parse-options [args]
  (loop [remaining (seq args) options {}]
    (if-let [flag (first remaining)]
      (if (= flag "--fixtures-only")
        (recur (next remaining) (assoc options :fixtures-only? true))
        (if-let [k (get {"--city" :city-slug "--date" :date "--data-dir" :data-dir
                        "--map-cache-dir" :map-cache-dir "--graph-cache-root" :graph-cache-root
                        "--osm-pbf" :osm-pbf}
                       flag)]
          (if-let [value (second remaining)]
            (recur (nnext remaining) (assoc options k value))
            (throw (ex-info "Missing benchmark option value" {:option flag})))
          (throw (ex-info "Unknown benchmark option" {:option flag}))))
      options)))

(defn -main [& args]
  (let [options (parse-options args)
        {:keys [city pairs orders] :as fixtures} (fixture-inputs options)]
    (if (:fixtures-only? options)
      (println (format "Fixtures ready: city=%s pairs=%d orders=%d profiles=%s"
                       city (count pairs) (count orders) (pr-str (frequencies (map :profile orders)))))
      (run-benchmark! fixtures options))))
