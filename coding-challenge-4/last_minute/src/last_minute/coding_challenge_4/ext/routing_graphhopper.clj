(ns last-minute.coding-challenge-4.ext.routing-graphhopper
  "In-process GraphHopper 11.1 routing adapter for last-mile routing.
  Isolated behind the :ext-routing deps.edn alias so the judged uberjar never includes
  GraphHopper. Reads truck-ban polygons from data/ext/truck-ban-areas.geojson and dated
  ban windows from data/ext/vehicle-fit-boards.json; contains no hardcoded city names."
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
  "Great-circle distance in metres between two WGS84 coordinates."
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
  "Selects the GraphHopper profile name for `vehicle`, `city`, `truck-class` (:light or
  :heavy), and `departure-hour-min` using a dated vehicle-fit `board`."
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
  "Loads or imports an OSM `.pbf` extract into an in-process GraphHopper instance with
  `vn_motorbike`, `vn_truck`, and `vn_truck_ban` profiles (turn costs enabled).
  Options:
  - :osm-pbf          path to .osm.pbf extract
  - :graph-cache-dir  directory for GraphHopper graph cache (must be gitignored)
  - :ban-area         GeoJSON feature map {:ban-zone-id :ring ...} from data/ext/truck-ban-areas.geojson
  - :snap-threshold-m max allowed endpoint snap distance in metres (default 50.0)"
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
  "Closes the in-process GraphHopper instance and releases memory-mapped files."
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
  "Routes `req` ({:from {:lat :lon} :to {:lat :lon} :profile ... or :board+:city+:vehicle})
  through the in-process GraphHopper instance.
  Applies the silent-snap guard: if either snapped endpoint exceeds `:snap-threshold-m`
  (overridable per request), returns {:status :snap-rejected ...} instead of a route."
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
