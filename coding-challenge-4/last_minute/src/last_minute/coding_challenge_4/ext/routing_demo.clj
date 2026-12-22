(ns last-minute.coding-challenge-4.ext.routing-demo
  "CLI action driver for the city-agnostic routing extension demo (`mise exec -- bb ext:routing-demo`).

  Owns end-to-end console wiring across ext.data, ext.vehicle-fit, ext.routing-address,
  ext.routing-graphhopper, ext.routing-cache, and ext.routing-promise: loads datasets
  once from data/ext/ (validated with Malli) and prints five sections per city:
  1. Two-vehicle gate, ward centroid bridge, GraphHopper route, and p90/p50 promise
  2. Peak truck-ban snap/block impact across 50 seeded ward pairs (50 m snap guard)
  3. Ward-keyed cache benchmark on 5,000 seeded hub-day orders (latencies in us)
  4. Calibrated SLI/SLO/SLA table (p50, p90, p95) on 10,000 held-out synthetic trips
  5. Regime sensitivity under the calibrated p90 promise (10,000 trips per regime)

  Leaves fetching `.osm.pbf` extracts into `.map-cache/` (or setting `CC4_OSM_PBF`) to
  the caller. Contains no hardcoded city names. Side effects: reads data/ext/ and OSM
  extracts, writes GraphHopper caches under `.map-cache/gh-cache/`, writes to
  stdout/stderr, and calls `System/exit` with code 2 on missing inputs."
  (:require [clojure.java.io :as io]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-cache :as rcache]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf])
  (:import [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util Arrays HexFormat Random]))

(set! *warn-on-reflection* true)

;; 0-indexed floor(p * n) quantile clamped to n - 1 on pre-sorted microsecond latency array.
(defn- percentile ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(defn- build-sample-orders
  "Builds four representative sample quotes for `city` using wards from `ward-table`
  (outside-ban origin to inside-ban destination) with no hardcoded city names. Assumes
  `ward-table` contains at least one outside-ban ward and one inside-ban ward for `city`."
  [ward-table city]
  (let [city-wards (mapv #(get ward-table %) (raddr/wards-for-city ward-table city))
        outside (first (filter (complement :in-ban-zone?) city-wards))
        inside (first (filter :in-ban-zone? city-wards))
        inside-2 (or (second (filter :in-ban-zone? city-wards)) inside)
        outside-2 (or (second (filter (complement :in-ban-zone?) city-wards)) outside)
        c-name (:display-city outside)]
    [{:order-id "DEMO-BIKE-01"
      :city city
      :promised-date "2026-07-05"
      :from {:province c-name :ward (:display-ward outside)}
      :to {:province c-name :ward (:display-ward inside-2)}
      :chargeable-weight-g 4500
      :actual-weight-g 4500
      :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
      :road-access :alley
      :departure-hour-min [7 30]
      :linehaul-km 4}
     {:order-id "DEMO-TRUCK-PEAK-02"
      :city city
      :promised-date "2026-07-05"
      :from {:province c-name :ward (:display-ward outside)}
      :to {:province c-name :ward (:display-ward inside)}
      :chargeable-weight-g 60000
      :actual-weight-g 60000
      :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
      :road-access :main
      :departure-hour-min [7 30]
      :linehaul-km 6}
     {:order-id "DEMO-TRUCK-MIDDAY-03"
      :city city
      :promised-date "2026-07-05"
      :from {:province c-name :ward (:display-ward outside)}
      :to {:province c-name :ward (:display-ward inside)}
      :chargeable-weight-g 60000
      :actual-weight-g 60000
      :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
      :road-access :main
      :departure-hour-min [11 0]
      :linehaul-km 6}
     {:order-id "DEMO-FLAG-ALLEY-04"
      :city city
      :promised-date "2026-07-07"
      :from {:province c-name :ward (:display-ward outside-2)}
      :to {:province c-name :ward (:display-ward inside-2)}
      :chargeable-weight-g 120000
      :actual-weight-g 120000
      :dimensions {:length-cm 100 :width-cm 70 :height-cm 60}
      :road-access :alley
      :departure-hour-min [11 0]
      :linehaul-km 10}]))

(defn- measure-ban-impact
  "Measures peak (`[7 30]`) vs off-peak (`[11 0]`) light-truck routing across 50 seeded
  distinct ward pairs, counting non-`:ok` peak routes as blocked and peak routes longer
  by >50 m as detoured. Assumes `city` has at least two wards in `ward-table`."
  [router ward-table city board]
  (let [wards (raddr/wards-for-city ward-table city)
        rng (Random. 42)
        n-pairs 50]
    (loop [i 0 blocked 0 ok 0 detoured 0]
      (if (= i n-pairs)
        {:pairs n-pairs :blocked blocked :ok ok :detoured detoured
         :blocked-pct (* 100.0 (/ (double blocked) (double n-pairs)))}
        (let [w1 (nth wards (.nextInt rng (count wards)))
              w2 (loop [c (nth wards (.nextInt rng (count wards)))]
                   (if (= c w1) (recur (nth wards (.nextInt rng (count wards)))) c))
              p1 (raddr/ward->seeded-point ward-table {:province (first w1) :ward (second w1)} (str "ban-o-" i))
              p2 (raddr/ward->seeded-point ward-table {:province (first w2) :ward (second w2)} (str "ban-d-" i))
              r-open (gh/route router {:board board :city city :from p1 :to p2
                                       :vehicle :vehicle/truck :truck-class :light :departure-hour-min [11 0]})
              r-peak (gh/route router {:board board :city city :from p1 :to p2
                                       :vehicle :vehicle/truck :truck-class :light :departure-hour-min [7 30]})
              is-blocked? (not= :ok (:status r-peak))
              is-detoured? (and (= :ok (:status r-open)) (= :ok (:status r-peak))
                                (> (- (double (:distance-m r-peak)) (double (:distance-m r-open))) 50.0))]
          (recur (inc i)
                 (if is-blocked? (inc blocked) blocked)
                 (if is-blocked? ok (inc ok))
                 (if is-detoured? (inc detoured) detoured)))))))

(defn- run-hub-day-benchmark [router ward-table city board key-mode n-orders]
  (let [wards (raddr/wards-for-city ward-table city)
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
            p1 (raddr/ward->point ward-table {:province (first w1) :ward (second w1)})
            p2 (raddr/ward->point ward-table {:province (first w2) :ward (second w2)})
            veh (if (< (.nextDouble rng) 0.70) :vehicle/motorbike :vehicle/truck)
            hm (nth hours (.nextInt rng (count hours)))
            prof (gh/select-profile board {:vehicle veh :city city :truck-class :light :departure-hour-min hm})
            req {:board board :city city :from p1 :to p2 :vehicle veh :departure-hour-min hm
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

(defn resolve-pbf-for-slug
  "Selects an existing extract, preferring `:osm-pbf` (default `CC4_OSM_PBF`), then
  the city slice, then the pinned country extract under `:map-cache-dir` (default
  `.map-cache`). Returns nil when no candidate is a file."
  ([slug] (resolve-pbf-for-slug slug {}))
  ([slug {:keys [osm-pbf map-cache-dir]
          :or {osm-pbf (System/getenv "CC4_OSM_PBF") map-cache-dir ".map-cache"}}]
   (let [slice-pbf (str (io/file map-cache-dir (str slug "-center.osm.pbf")))
         full-pbf (str (io/file map-cache-dir "vietnam-261209.osm.pbf"))]
     (cond
       (and osm-pbf (.isFile (io/file osm-pbf))) osm-pbf
       (.isFile (io/file slice-pbf)) slice-pbf
       (.isFile (io/file full-pbf)) full-pbf
       :else nil))))

(defn graph-cache-dir
  "Returns a persisted graph directory keyed by the selected extract's canonical
  path, size and modification time, the effective ban polygon, and the adapter source.
  Profile or import changes therefore use a new graph without duplicating adapter
  configuration here. Extracts replaced with identical size and timestamp require
  clearing the cache or touching the extract."
  [{:keys [osm-pbf ban-area cache-root cache-name]
    :or {cache-root ".map-cache/gh-cache" cache-name "routing"}}]
  (let [pbf (.getCanonicalFile (io/file osm-pbf))
        identity [(.getPath pbf) (.length pbf) (.lastModified pbf)
                  [(or (:ban-zone-id ban-area) "ban_zone") (:ring ban-area)]
                  (slurp (io/resource "last_minute/coding_challenge_4/ext/routing_graphhopper.clj")
                         :encoding "UTF-8")]
        digest (.digest (MessageDigest/getInstance "SHA-256")
                        (.getBytes (pr-str identity) StandardCharsets/UTF_8))
        fingerprint (.formatHex (HexFormat/of) digest)]
    (str (io/file cache-root (str cache-name "-" fingerprint)))))

(defn evaluate-sample-order
  "Evaluates one sample `order` through the two-vehicle gate (`ext.vehicle-fit`),
  optional street routing via `route-fn`, and city-calibrated promise attachment
  (`ext.routing-promise`).

  Returns `{:fit fit-map :route-res route-or-nil :enriched quote-map}`:
  - When `(:decision fit)` is `:assign`, selects the routing profile for `(:vehicle fit)`
    and `(vf/truck-class-for-weight board city-norm (:chargeable-weight-g order))`,
    invokes `(route-fn req)`, and calls the 4-arity `rprom/attach-last-mile-promise`
    with `city-norm` so the city-calibrated promise model applies.
  - When `(:decision fit)` is not `:assign` (for example `:flag`), does not invoke
    `route-fn`, sets `:route-res` to `nil`, and sets `:last-mile-promise` to `nil`."
  [route-fn ward-table board promise-policy city-norm order]
  (let [from-pt (raddr/ward->point ward-table (:from order))
        to-pt (raddr/ward->point ward-table (:to order))
        fit (vf/decide-vehicle board
                               (assoc order :in-ban-zone? (boolean (:in-ban-zone? to-pt))))
        base-quote {:order-id (:order-id order) :promised-date (:promised-date order)}]
    (if (= :assign (:decision fit))
      (let [veh (:vehicle fit)
            truck-class (vf/truck-class-for-weight board city-norm (:chargeable-weight-g order))
            prof (gh/select-profile board
                                    {:vehicle veh
                                     :city city-norm
                                     :truck-class truck-class
                                     :departure-hour-min (:departure-hour-min order)})
            route-res (route-fn {:board board
                                 :city city-norm
                                 :from from-pt
                                 :to to-pt
                                 :vehicle veh
                                 :truck-class truck-class
                                 :departure-hour-min (:departure-hour-min order)
                                 :time-bucket (if (= prof "vn_truck_ban") :peak-ban :open)})
            enriched (rprom/attach-last-mile-promise base-quote route-res promise-policy city-norm)]
        {:fit fit :route-res route-res :enriched enriched})
      {:fit fit :route-res nil :enriched (assoc base-quote :last-mile-promise nil)})))

(defn- run-city-demo! [ext-data board city-norm]
  (let [ban-area (ext-data/truck-ban-area-on ext-data city-norm "2026-07-05")
        slug (:city-slug ban-area)
        display-city (:display-city ban-area)
        pbf (resolve-pbf-for-slug slug)
        promise-policy (:promise-policy ext-data)
        sla-grace (double (get-in promise-policy [:sla :grace-min]))
        sla-credit (long (get-in promise-policy [:sla :credit-vnd]))
        slope (double (:calibration-slope promise-policy))
        ward-table (:wards ext-data)]
    (when-not pbf
      (binding [*out* *err*]
        (println "ERROR: OSM extract not found for" display-city "(expected .map-cache/" (str slug "-center.osm.pbf") "or .map-cache/vietnam-261209.osm.pbf)")
        (println "Run `mise exec -- bb ext:fetch-osm` first."))
      (System/exit 2))
    (let [router (gh/open-router! {:osm-pbf pbf
                                   :graph-cache-dir (graph-cache-dir {:osm-pbf pbf
                                                                      :ban-area ban-area
                                                                      :cache-name (str slug "-demo")})
                                   :ban-area ban-area
                                   :snap-threshold-m 50.0})]
      (try
        (println (format "\n=== CC4 Routing Extension Demo: %s (decision %s, effective %s) ==="
                         display-city (:decision-number ban-area) (str (:effective-from ban-area))))
        (println "OSM extract:" pbf)
        (println "\n--- 1. End-to-end sample quotes (2-vehicle gate + ward bridge + routing + p90/p50 promise) ---")
        (let [cached (rcache/make-cached-router #(gh/route router %) {:key-mode :ward})
              orders (build-sample-orders ward-table city-norm)]
          (doseq [o orders]
            (let [{:keys [fit route-res enriched]}
                  (evaluate-sample-order #(rcache/route! cached %) ward-table board promise-policy city-norm o)]
              (println (format "  %-22s | gate=%-6s (%s) | route=%-15s profile=%-12s dist=%s | promised_date=%s | last_mile_p90=%s (p50=%s)"
                               (:order-id o)
                               (name (:decision fit))
                               (name (:reason fit))
                               (if route-res (name (:status route-res)) "skipped-flagged")
                               (or (:profile route-res) "n/a")
                               (cond
                                 (nil? route-res) "n/a"
                                 (= :ok (:status route-res)) (format "%.0fm" (double (:distance-m route-res)))
                                 :else (format "snap=%.0fm" (double (or (:snap-distance-m route-res) 0.0))))
                               (:promised-date enriched)
                               (if-let [lm (:last-mile-promise enriched)]
                                 (format "%.1fmin" (double (:eta-min lm)))
                                 "n/a")
                               (if-let [lm (:last-mile-promise enriched)]
                                 (format "%.1fmin" (double (:p50-eta-min lm)))
                                 "n/a"))))))

        (let [ban-res (measure-ban-impact router ward-table city-norm board)]
          (println "\n--- 2. Peak truck-ban impact (50 seeded pairs at 50 m snap guard) ---")
          (println (format "  blocked/snap-rejected=%d/%d (%.1f%%) | ok=%d | detoured(>50m)=%d"
                           (:blocked ban-res) (:pairs ban-res) (double (:blocked-pct ban-res))
                           (:ok ban-res) (:detoured ban-res))))

        (let [city-ward-count (count (raddr/wards-for-city ward-table city-norm))
              res (run-hub-day-benchmark router ward-table city-norm board :ward 5000)]
          (println (format "\n--- 3. Seeded hub-day cache benchmark (5,000 orders across %d wards) ---" city-ward-count))
          (println (format "  ward-keyed cache | hit=%.2f%% (%d/%d, %d entries) | total=%.1f ms | p50=%.1f us p95=%.1f us p99=%.1f us"
                           (* 100.0 (double (:hit-rate res)))
                           (:hits res) (:n res) (:entries res)
                           (double (:total-ms res))
                           (double (:p50-us res))
                           (double (:p95-us res))
                           (double (:p99-us res))))

          (println "\n--- 4. Calibrated SLO / SLA candidates (10,000 held-out trips; trained on separate 10,000 trips) ---")
          (let [train-trips (rprom/simulate-regime-trips promise-policy (:base-mins res)
                                                         {:regime :mixed-hub-day :n-trips 10000 :seed 101 :percentile :p90})
                held-out (rprom/simulate-regime-trips promise-policy (:base-mins res)
                                                      {:regime :mixed-hub-day :n-trips 10000 :seed 42 :percentile :p90})
                naive-ev (rprom/evaluate-slo-and-sla held-out {:hub-day-orders 1000 :slo-target 0.90 :sla-grace-min sla-grace :sla-credit-vnd sla-credit})
                model-p90 (rprom/fit-promise-model train-trips 0.90 slope)]
            (println (format "  naive 2.04x | SLI=%.2f%% late=%.2f%% | promise=%.1fmin | SLA(+%.0fm) breaches=%d/1k (%d VND/day)"
                             (* 100.0 (double (:sli-on-time-rate naive-ev)))
                             (* 100.0 (double (:late-rate naive-ev)))
                             (double (:mean-promise-min naive-ev))
                             sla-grace
                             (long (:projected-sla-breaches naive-ev))
                             (long (:projected-sla-credit-vnd naive-ev))))
            (doseq [[label target] [["p50" 0.50] ["p90" 0.90] ["p95" 0.95]]]
              (let [m (rprom/fit-promise-model train-trips target slope)
                    quoted (rprom/apply-promise-model held-out m)
                    ev (rprom/evaluate-slo-and-sla quoted {:hub-day-orders 1000
                                                           :slo-target target
                                                           :sla-grace-min sla-grace
                                                           :sla-credit-vnd sla-credit})]
                (println (format "  %-4s (%.2fx+%4.1fm) | SLI=%.2f%% late=%.2f%% | promise=%.1fmin slack=%.1fmin p90_late=%.1fmin | budget=%d/1k proj_late=%d/1k | SLA(+%.0fm) breaches=%d/1k (%d VND/day)"
                                 label slope
                                 (double (:buffer-min m))
                                 (* 100.0 (double (:sli-on-time-rate ev)))
                                 (* 100.0 (double (:late-rate ev)))
                                 (double (:mean-promise-min ev))
                                 (double (:mean-slack-early-min ev))
                                 (double (:p90-late-min ev))
                                 (long (:error-budget-parcels ev))
                                 (long (:projected-late-parcels ev))
                                 sla-grace
                                 (long (:projected-sla-breaches ev))
                                 (long (:projected-sla-credit-vnd ev))))))

            (println (format "\n--- 5. Regime sensitivity under calibrated p90 promise (%.2fx + %.1f min, 10,000 trips/regime) ---"
                             slope (double (:buffer-min model-p90))))
            (doseq [reg [:normal :rush-hour :rain :ban-window :mixed-hub-day]]
              (let [raw (rprom/simulate-regime-trips promise-policy (:base-mins res)
                                                     {:regime reg :n-trips 10000 :seed 42 :percentile :p90})
                    quoted (rprom/apply-promise-model raw model-p90)
                    ev (rprom/evaluate-slo-and-sla quoted {:hub-day-orders 1000
                                                           :slo-target 0.90
                                                           :sla-grace-min sla-grace
                                                           :sla-credit-vnd sla-credit})]
                (println (format "  %-14s | SLI=%.2f%% late=%.2f%% | burn=%.1fx of 100/1k budget | p90_late=%.1fmin | SLA(+%.0fm) breaches=%d/1k (%d VND/day)"
                                 (name reg)
                                 (* 100.0 (double (:sli-on-time-rate ev)))
                                 (* 100.0 (double (:late-rate ev)))
                                 (double (:budget-burn-ratio ev))
                                 (double (:p90-late-min ev))
                                 sla-grace
                                 (long (:projected-sla-breaches ev))
                                 (long (:projected-sla-credit-vnd ev))))))))
        (finally
          (gh/close-router! router))))))

(defn -main
  "Runs the city-agnostic routing extension demo for every city in `data/ext/` (or a
  single city selected via `--city <slug>` in `args`), evaluating vehicle-fit boards
  and truck-ban polygons effective on `\"2026-07-05\"`.

  Side effects: reads `data/ext/` and `.osm.pbf` extracts from `CC4_OSM_PBF` or
  `.map-cache/`, populates extract/config-keyed graphs under `.map-cache/gh-cache/`,
  prints formatted reports to stdout, and calls `(System/exit 2)` when `--city` matches
  no dataset or an OSM extract is missing."
  [& args]
  (let [ext-data (ext-data/load-ext-data "data/ext")
        board (ext-data/vehicle-fit-board-on ext-data "2026-07-05")
        arg-vec (vec args)
        filter-slug (->> (partition 2 1 arg-vec)
                         (some (fn [[k v]] (when (= k "--city") v))))
        target-cities (if filter-slug
                        (filterv (fn [c]
                                   (= filter-slug (:city-slug (ext-data/truck-ban-area-on ext-data c "2026-07-05"))))
                                 (:cities ext-data))
                        (:cities ext-data))]
    (when (empty? target-cities)
      (binding [*out* *err*]
        (println "ERROR: No city in data/ext/ matched --city" filter-slug))
      (System/exit 2))
    (doseq [city target-cities]
      (run-city-demo! ext-data board city))))
