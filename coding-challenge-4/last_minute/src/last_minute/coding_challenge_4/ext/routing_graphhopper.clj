(ns last-minute.coding-challenge-4.ext.routing-graphhopper
  "In-process GraphHopper 11.1 adapter for last-mile street routing.

  Combines pure helpers (`haversine-m`, `select-profile`) with stateful GraphHopper
  lifecycle and query actions (`open-router!`, `close-router!`, `route`). Isolated
  behind the `:ext-routing` alias in deps.edn so the judged uberjar excludes
  GraphHopper dependencies.

  Owns three routing profiles (`vn_motorbike`, `vn_truck`, `vn_truck_ban`) with car
  turn costs and an endpoint snap-distance guard. Leaves fetching `.osm.pbf` extracts,
  managing gitignored graph-cache directories, loading `ban-area` from
  data/ext/truck-ban-areas.geojson and `board` from data/ext/vehicle-fit-boards.json,
  and closing the router via `close-router!` to callers. Contains no hardcoded city names."
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf])
  (:import [com.fasterxml.jackson.databind ObjectMapper]
           [com.graphhopper GHRequest GHResponse GraphHopper GraphHopperConfig ResponsePath]
           [com.graphhopper.config Profile]
           [com.graphhopper.jackson Jackson]
           [com.graphhopper.util CustomModel PointList TurnCostsConfig]
           [com.graphhopper.util.details PathDetail]
           [java.util List Map]))

(set! *warn-on-reflection* true)

;; Speeds in km/h (35 cap, 15 in service/living_street); allows alley classes without car_access.
(def ^:private vn-motorbike-model-map
  {"distance_influence" 15
   "priority"
   [{"if" "road_class == MOTORWAY" "multiply_by" "0"}
    {"if" "road_access == PRIVATE" "multiply_by" "0"}
    {"if" "!car_access && road_class != SERVICE && road_class != LIVING_STREET && road_class != RESIDENTIAL"
     "multiply_by" "0"}
    {"if" "road_class == SERVICE" "multiply_by" "0.8"}]
   "speed"
   [{"if" "true" "limit_to" "35"}
    {"if" "road_class == SERVICE || road_class == LIVING_STREET" "limit_to" "15"}]})

;; Speeds in km/h (85% of car_average_speed, 40 cap); excludes alleys, narrow ways (<2.2 m), and <2.5 t limits.
(def ^:private vn-truck-model-map
  {"distance_influence" 15
   "priority"
   [{"if" "hgv == NO" "multiply_by" "0"}
    {"if" "!car_access" "multiply_by" "0"}
    {"if" "road_access == PRIVATE" "multiply_by" "0"}
    {"if" "road_class == SERVICE || road_class == LIVING_STREET" "multiply_by" "0"}
    {"if" "max_width < 2.2 || max_weight < 2.5" "multiply_by" "0"}]
   "speed"
   [{"if" "true" "limit_to" "car_average_speed * 0.85"}
    {"if" "true" "limit_to" "40"}]})

;; Appends a zero-priority GeoJSON polygon rule so vn_truck_ban avoids the active ban zone.
(defn- build-truck-ban-model-map
  [{:keys [ban-zone-id ring] :or {ban-zone-id "ban_zone"}}]
  (-> vn-truck-model-map
      (update "priority" conj {"if" (str "in_" ban-zone-id) "multiply_by" "0"})
      (assoc "areas"
             {"type" "FeatureCollection"
              "features"
              [{"id" ban-zone-id
                "type" "Feature"
                "properties" {}
                "geometry" {"type" "Polygon"
                            "coordinates" [ring]}}]})))

(defn haversine-m
  "Returns the great-circle distance in metres (primitive double) between two WGS84
  points (`lat1`, `lon1`) and (`lat2`, `lon2`) in decimal degrees, using a spherical
  Earth radius of 6,371,000 m. Clamps the intermediate radicand at 1.0 to avoid NaN
  on antipodal coordinates."
  ^double [^double lat1 ^double lon1 ^double lat2 ^double lon2]
  (let [r 6371000.0
        p1 (Math/toRadians lat1)
        p2 (Math/toRadians lat2)
        dp (Math/toRadians (- lat2 lat1))
        dl (Math/toRadians (- lon2 lon1))
        s1 (Math/sin (/ dp 2.0))
        s2 (Math/sin (/ dl 2.0))
        a (+ (* s1 s1) (* (Math/cos p1) (Math/cos p2) s2 s2))]
    (* 2.0 r (Math/asin (Math/sqrt (min 1.0 a))))))

(defn- build-custom-model ^CustomModel [^ObjectMapper om model-map]
  (let [^String json-str (json/write-value-as-string model-map)]
    ^CustomModel (.readValue om json-str CustomModel)))

(defn- build-profile ^Profile [^ObjectMapper om ^String profile-name model-map]
  (let [^Profile p (Profile. profile-name)]
    (.setCustomModel p (build-custom-model om model-map))
    (.setTurnCostsConfig p (TurnCostsConfig/car))
    p))

(defn select-profile
  "Returns the GraphHopper profile name (`\"vn_motorbike\"`, `\"vn_truck\"`, or
  `\"vn_truck_ban\"`) for a request map (`:vehicle`, `:city`, `:truck-class`,
  `:departure-hour-min`) against dated vehicle-fit `board`.

  `:vehicle/motorbike` always selects `\"vn_motorbike\"`. `:vehicle/truck` defaults
  `:truck-class` to `:light` when nil or absent, and selects `\"vn_truck_ban\"` when
  `:departure-hour-min` is non-nil and `vehicle-fit/truck-banned?` is true, else
  `\"vn_truck\"`. Throws ex-info (`{:vehicle vehicle}`) on any other `:vehicle`.

  Non-goal: does not inspect `:in-ban-zone?`; GraphHopper enforces the ban polygon
  spatially when routing with `\"vn_truck_ban\"`."
  [board {:keys [vehicle city truck-class departure-hour-min]}]
  (case vehicle
    :vehicle/motorbike "vn_motorbike"
    :vehicle/truck
    (let [tc (or truck-class :light)]
      (if (and (some? departure-hour-min)
               (vf/truck-banned? board city tc departure-hour-min))
        "vn_truck_ban"
        "vn_truck"))
    (throw (ex-info (str "Unsupported vehicle for routing: " vehicle)
                    {:vehicle vehicle}))))

(defn open-router!
  "Imports (on first run) or loads an OSM `.pbf` extract into an in-process GraphHopper
  11.1 instance with `vn_motorbike`, `vn_truck`, and `vn_truck_ban` profiles (car turn
  costs enabled), returning `{:hopper :snap-threshold-m :osm-pbf :graph-cache-dir}`.

  Option map keys:
  - `:osm-pbf`          path to the `.osm.pbf` extract
  - `:graph-cache-dir`  directory for GraphHopper's persisted graph cache (keep
                        gitignored; use a distinct directory per extract/ban-area or
                        delete it to force re-import after profile changes)
  - `:ban-area`         map with non-empty `:ring` (GeoJSON outer ring `[[lon lat] ...]`)
                        and optional `:ban-zone-id` (default `\"ban_zone\"`), loaded from
                        data/ext/truck-ban-areas.geojson; throws ex-info if invalid
  - `:snap-threshold-m` max allowed endpoint snap distance in metres (default `50.0`)

  Side effects: reads `:osm-pbf` and writes/memory-maps files under `:graph-cache-dir`.
  Caller must release resources with `close-router!`."
  [{:keys [osm-pbf graph-cache-dir ban-area snap-threshold-m]
    :or {snap-threshold-m 50.0}}]
  (when-not (and (map? ban-area) (seq (:ring ban-area)))
    (throw (ex-info "open-router! requires :ban-area {:ban-zone-id :ring} loaded from data/ext/truck-ban-areas.geojson"
                    {:ban-area ban-area})))
  (let [^ObjectMapper om (Jackson/newObjectMapper)
        profiles [(build-profile om "vn_motorbike" vn-motorbike-model-map)
                  (build-profile om "vn_truck" vn-truck-model-map)
                  (build-profile om "vn_truck_ban" (build-truck-ban-model-map ban-area))]
        ^GraphHopperConfig cfg (GraphHopperConfig.)
        ^GraphHopper gh (GraphHopper.)]
    (.putObject cfg "datareader.file" (str osm-pbf))
    (.putObject cfg "graph.location" (str graph-cache-dir))
    (.putObject cfg "import.osm.ignored_highways" "footway,pedestrian,steps")
    (.putObject cfg "graph.encoded_values"
                "road_class,road_access,car_access,hgv,max_width,max_height,max_weight,max_weight_except,car_average_speed,surface,track_type,curvature")
    (.setProfiles cfg ^List profiles)
    (.init gh cfg)
    (.importOrLoad gh)
    {:hopper gh
     :snap-threshold-m (double snap-threshold-m)
     :osm-pbf (str osm-pbf)
     :graph-cache-dir (str graph-cache-dir)}))

(defn close-router!
  "Closes the GraphHopper instance in the router map returned by `open-router!`,
  releasing memory-mapped files. No-op (returns nil) when `:hopper` is nil."
  [{:keys [^GraphHopper hopper]}]
  (when hopper
    (.close hopper)))

(defn- extract-road-classes [^ResponsePath path]
  (let [^Map details (.getPathDetails path)
        ^List rc-list (when details (.get details "road_class"))]
    (if rc-list
      (->> rc-list
           (map (fn [^PathDetail pd]
                  (some-> (.getValue pd) str str/lower-case)))
           (remove nil?)
           distinct
           vec)
      [])))

(defn route
  "Routes `req` through an open router map from `open-router!` and returns one of three
  tagged result maps:
  - `{:status :ok :profile str :distance-m double :duration-ms long :snap-distance-m double
      :origin-snap-m double :dest-snap-m double :road-classes [str ...]}`
    when a path is found and both endpoint snap distances are at or below threshold
    (distances in metres, duration in milliseconds, distinct lowercase `road_class` names)
  - `{:status :snap-rejected :profile str :snap-distance-m double :origin-snap-m double
      :dest-snap-m double :threshold-m double}`
    when `max(origin-snap-m, dest-snap-m)` exceeds `:snap-threshold-m` (guards against
    silent snapping across a ban zone or onto a distant road)
  - `{:status :no-route :profile str :errors [str ...]}`
    when GraphHopper reports routing errors

  `req` requires `:from` and `:to` (`{:lat :lon}` in WGS84 decimal degrees) plus either
  `:profile` (string) or `:board` with `:vehicle`, `:city`, `:truck-class`, and
  `:departure-hour-min` for `select-profile`. Optional `:snap-threshold-m` (metres)
  overrides the router's default for this call. Nil `:lat` or `:lon` throws
  NullPointerException."
  [{:keys [^GraphHopper hopper ^double snap-threshold-m]} req]
  (let [profile (or (:profile req) (select-profile (:board req) req))
        from-lat (double (get-in req [:from :lat]))
        from-lon (double (get-in req [:from :lon]))
        to-lat (double (get-in req [:to :lat]))
        to-lon (double (get-in req [:to :lon]))
        thresh (double (or (:snap-threshold-m req) snap-threshold-m))
        gh-req (doto (GHRequest. from-lat from-lon to-lat to-lon)
                 (.setProfile ^String profile)
                 (.setPathDetails ^List ["road_class"]))
        ^GHResponse rsp (.route hopper gh-req)]
    (if (.hasErrors rsp)
      {:status :no-route
       :profile profile
       :errors (mapv #(.getMessage ^Throwable %) (.getErrors rsp))}
      (let [^ResponsePath best (.getBest rsp)
            ^PointList wps (.getWaypoints best)
            origin-snap (haversine-m from-lat from-lon (.getLat wps 0) (.getLon wps 0))
            dest-snap (haversine-m to-lat to-lon
                                   (.getLat wps (dec (.size wps)))
                                   (.getLon wps (dec (.size wps))))
            max-snap (max origin-snap dest-snap)]
        (if (> max-snap thresh)
          {:status :snap-rejected
           :profile profile
           :snap-distance-m max-snap
           :origin-snap-m origin-snap
           :dest-snap-m dest-snap
           :threshold-m thresh}
          {:status :ok
           :profile profile
           :distance-m (.getDistance best)
           :duration-ms (.getTime best)
           :snap-distance-m max-snap
           :origin-snap-m origin-snap
           :dest-snap-m dest-snap
           :road-classes (extract-road-classes best)})))))
