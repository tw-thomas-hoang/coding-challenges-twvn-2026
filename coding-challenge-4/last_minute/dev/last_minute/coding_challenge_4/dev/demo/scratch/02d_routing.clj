;; Scene 2d: street routing profiles, ban polygons, and the 50 m snap guard.
;; Aliases:      -A:test:ext-routing (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02d-routing), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 3 seconds with a local city .osm.pbf extract
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd
;;               (with CC4_OSM_PBF pointing at an existing local hanoi-center.osm.pbf)

(ns last-minute.coding-challenge-4.dev.demo.scratch.02d-routing
  "Scene 2d street-routing scratchpad illustrating ADR 0001 (isolated extension aliases) and ADR 0003 (dated ban polygons)."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]))

(comment
  ;; 1. RECALL: routing bonus rule and GraphHopper contract (routing_graphhopper.clj:9-13,177-202).
  ;; Creative bonus idea (../README.md:272):
  ;;   "Your own roads.json for all 63 provinces, built from a map or from coordinates"
  ;; Adapter rule (src/last_minute/coding_challenge_4/ext/routing_graphhopper.clj:9-13):
  ;;   "Owns three routing profiles (vn_motorbike, vn_truck, vn_truck_ban) with car turn
  ;;    costs and an endpoint snap-distance guard."
  {:fns      {'gh/select-profile '[board {:vehicle kw :city str :truck-class kw :departure-hour-min [h m]}]
              'gh/route          '[router {:from {:lat d :lon d} :to {:lat d :lon d}
                                           :profile str :snap-threshold-m d}]}
   :outputs  {:profile "\"vn_motorbike\" | \"vn_truck\" | \"vn_truck_ban\""
              :route   "{:status :ok|:snap-rejected|:no-route :distance-m d :duration-ms l :snap-distance-m d}"}
   :glossary {:snap          "distance from requested GPS point to the nearest allowed street edge (rejected past 50 m)"
              :vn-truck-ban  "GraphHopper profile that zeroes priority inside the city's ban-zone polygon"
              :ban-zone      "GeoJSON polygon from data/ext/truck-ban-areas.geojson where rush-hour trucks are barred"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:fns {gh/select-profile [...], gh/route [...]}, :outputs {...}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: read raw data/ext/wards.csv and data/ext/truck-ban-areas.geojson with clojure.core.
  ;; doall = forces a lazy sequence to realize eagerly before with-open closes the file reader.
  ;;   C#: .ToList() before exiting a using block.  Go: csv.NewReader(r).ReadAll() (already eager).
  (let [rows  (with-open [r (io/reader "data/ext/wards.csv")] (doall (rest (csv/read-csv r))))
        geo   (json/read-value (slurp "data/ext/truck-ban-areas.geojson")
                               (json/object-mapper {:decode-key-fn true}))]
    {:ward-count   (count rows)
     :by-city      (frequencies (map first rows))
     :in-ban-zone  (frequencies (map (juxt first #(nth % 8)) rows))
     :ban-polygons (mapv #(select-keys (:properties %) [:city :decision_number :effective_from])
                         (:features geo))})
  ;; => (baseline a283444, committed in bf8b2bd) {:ward-count 24, :by-city {"Hà Nội" 12, "Hồ Chí Minh" 12}, :in-ban-zone {["Hà Nội" "true"] 5, ["Hà Nội" "false"] 7, ["Hồ Chí Minh" "true"] 7, ["Hồ Chí Minh" "false"] 5}, :ban-polygons [{:city "Hà Nội", :decision_number "01/2026/QĐ-UBND", :effective_from "2026-01-15"} {:city "Hồ Chí Minh", :decision_number "23/2018/QĐ-UBND", :effective_from "2018-08-01"} {:city "Hồ Chí Minh", :decision_number "23/2019/QĐ-UBND", :effective_from "2019-09-26"}]}

  ;; Sample 4 raw ward rows (first 2 Hà Nội rows, Hoàn Kiếm and Hàng Bạc, plus first 2 HCMC rows).
  (def sample-wards
    (let [rows (with-open [r (io/reader "data/ext/wards.csv")] (doall (rest (csv/read-csv r))))
          pick (fn [[city ward lat lon _ _ _ _ ban]]
                 {:city city :ward ward :lat (Double/parseDouble lat) :lon (Double/parseDouble lon) :in-ban-zone? (= "true" ban)})]
      (mapv pick (concat (take 2 (filter #(= "Hà Nội" (first %)) rows))
                         (take 2 (filter #(= "Hồ Chí Minh" (first %)) rows))))))
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02d-routing/sample-wards

  sample-wards
  ;; => (baseline a283444, committed in bf8b2bd) [{:city "Hà Nội", :ward "Hoàn Kiếm", :lat 21.0265, :lon 105.8485, :in-ban-zone? true} {:city "Hà Nội", :ward "Hàng Bạc", :lat 21.0338, :lon 105.8528, :in-ban-zone? true} {:city "Hồ Chí Minh", :ward "Sài Gòn", :lat 10.7798, :lon 106.7, :in-ban-zone? true} {:city "Hồ Chí Minh", :ward "Bến Nghé", :lat 10.7805, :lon 106.7015, :in-ban-zone? true}]

  ;; Helper matching routing_demo.clj:162-170 to find the local Hanoi map extract (no download).
  (def hanoi-pbf
    (let [env-pbf (System/getenv "CC4_OSM_PBF")]
      (first (filter #(and % (.exists (io/file %)))
                     [env-pbf ".map-cache/hanoi-center.osm.pbf" ".map-cache/vietnam-261209.osm.pbf"]))))
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02d-routing/hanoi-pbf

  ;; 3. PICK ONE ROW: route from sample-wards[0] (Hoàn Kiếm) to sample-wards[1] (Hàng Bạc) at 11:00 by light truck.
  ;; same data, same REPL, now the production function
  ;; Why: both wards come straight from sample-wards above; at 11:00 the ban window is inactive ("vn_truck").
  ;; Prediction: {:status :ok, :profile "vn_truck", ...} with snap-distance-m <= 50.0.
  (let [ext    (ext-data/load-ext-data "data/ext")
        board  (ext-data/vehicle-fit-board-on ext "2026-07-05")
        ban    (ext-data/truck-ban-area-on ext "Hà Nội" "2026-07-05")
        cache  (str (System/getProperty "java.io.tmpdir") "/cc4-scratch-gh-hanoi")
        router (gh/open-router! {:osm-pbf hanoi-pbf :graph-cache-dir cache :ban-area ban})]
    ;; try/finally = guarantees cleanup even if the body throws (for non-Closeable handles).
    ;;   C#: try { ... } finally { Close(router); }.  Go: defer closeRouter(router) (runs at function exit, not block exit).
    (try
      (-> (gh/route router {:from (first sample-wards) :to (second sample-wards)
                            :board board :vehicle :vehicle/truck :city "Hà Nội"
                            :truck-class :light :departure-hour-min [11 0]})
          (select-keys [:status :profile :distance-m :duration-ms :snap-distance-m]))
      (finally (gh/close-router! router))))
  ;; => (baseline a283444, committed in bf8b2bd) {:status :ok, :profile "vn_truck", :distance-m 2001.5997388244366, :duration-ms 184416, :snap-distance-m 36.216683546043726}

  ;; 4. CHANGE ONE THING: keep the exact same two wards and truck, change ONLY departure time to [7 30].
  ;; Prediction: profile flips to "vn_truck_ban", ban polygon blocks the streets, and the 50 m guard returns :snap-rejected.
  (let [ext    (ext-data/load-ext-data "data/ext")
        board  (ext-data/vehicle-fit-board-on ext "2026-07-05")
        ban    (ext-data/truck-ban-area-on ext "Hà Nội" "2026-07-05")
        cache  (str (System/getProperty "java.io.tmpdir") "/cc4-scratch-gh-hanoi")
        router (gh/open-router! {:osm-pbf hanoi-pbf :graph-cache-dir cache :ban-area ban})]
    (try
      (-> (gh/route router {:from (first sample-wards) :to (second sample-wards)
                            :board board :vehicle :vehicle/truck :city "Hà Nội"
                            :truck-class :light :departure-hour-min [7 30]})
          (select-keys [:status :profile :snap-distance-m :threshold-m]))
      (finally (gh/close-router! router))))
  ;; => (baseline a283444, committed in bf8b2bd) {:status :snap-rejected, :profile "vn_truck_ban", :snap-distance-m 584.032734979326, :threshold-m 50.0}

  ;; 5. NOT SHOWN: house-number geocoding, live traffic feeds, or the 5,000-order ward-cache benchmark.
  )
