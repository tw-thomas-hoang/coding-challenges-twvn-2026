(ns last-minute.coding-challenge-4.ext.data
  "Startup loader and Malli validator for committed extension datasets under data/ext/.
  Mirrors shell.data/load-rules: every ward centroid, truck-ban polygon, dated vehicle-fit
  board, promise policy, and capacity-hold policy is read from data and validated once at
  startup. Contains no hardcoded city names or policy values."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [malli.core :as m]
            [malli.error :as me])
  (:import [java.io File]
           [java.time LocalDate]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (json/object-mapper {:decode-key-fn true}))

(def ^:private non-empty-str [:string {:min 1}])
(def ^:private iso-date-str [:re #"^\d{4}-\d{2}-\d{2}$"])
(def ^:private window-pair [:tuple [:int {:min 0 :max 1440}] [:int {:min 0 :max 1440}]])

(def CapacityHoldPolicySchema
  [:map
   [:hold_duration_s [:int {:min 1}]]
   [:overbook_percent [:int {:min 0 :max 100}]]
   [:backfill_expired :boolean]
   [:max_active_holds_per_account [:int {:min 1}]]])

(def VehicleConfigSchema
  [:map
   [:enabled :boolean]
   [:max_chargeable_g [:int {:min 1}]]
   [:max_actual_g [:int {:min 1}]]
   [:max_dims_cm [:tuple [:int {:min 1}] [:int {:min 1}] [:int {:min 1}]]]
   [:max_linehaul_km [:int {:min 1}]]
   [:allowed_in_alley :boolean]
   [:ban_exempt :boolean]])

(def CityBanSchema
  [:map
   [:decision_number non-empty-str]
   [:heavy_threshold_g [:int {:min 1}]]
   [:windows [:map
              [:light [:vector window-pair]]
              [:heavy [:vector window-pair]]]]])

(def VehicleFitBoardSchema
  [:map
   [:effective_from iso-date-str]
   [:tier_order [:vector [:enum "motorbike" "truck"]]]
   [:vehicles [:map-of :keyword VehicleConfigSchema]]
   [:city_truck_bans [:map-of :any CityBanSchema]]])

(def VehicleFitBoardsSchema
  [:vector {:min 1} VehicleFitBoardSchema])

(def RegimeSchema
  [:map
   [:median_mult [:and :double [:> 0.0]]]
   [:sigma [:and :double [:>= 0.0]]]
   [:add_min [:and :double [:>= 0.0]]]])

(def PromisePolicySchema
  [:map
   [:default_percentile [:enum "shortest_path" "p50" "p80" "p90" "p95"]]
   [:calibration_slope [:and :double [:> 0.0]]]
   [:multipliers [:map-of :keyword [:and :double [:> 0.0]]]]
   [:sla [:map
          [:grace_min [:and :double [:>= 0.0]]]
          [:credit_vnd [:int {:min 0}]]]]
   [:regimes [:map-of :keyword RegimeSchema]]
   [:mixed_hub_day_weights [:vector {:min 1} [:tuple non-empty-str [:and :double [:> 0.0]]]]]])

(def GeoJsonFeatureSchema
  [:map
   [:id non-empty-str]
   [:type [:= "Feature"]]
   [:properties [:map
                 [:city non-empty-str]
                 [:city_slug non-empty-str]
                 [:ban_zone_id non-empty-str]
                 [:decision_number non-empty-str]
                 [:effective_from iso-date-str]
                 [:source_url non-empty-str]]]
   [:geometry [:map
               [:type [:= "Polygon"]]
               [:coordinates [:vector {:min 1}
                              [:vector {:min 4} [:tuple :double :double]]]]]]])

(def TruckBanAreasSchema
  [:map
   [:type [:= "FeatureCollection"]]
   [:features [:vector {:min 1} GeoJsonFeatureSchema]]])

(defn- assert-valid! [schema data label]
  (when-not (m/validate schema data)
    (throw (ex-info (str "Invalid " label ": " (pr-str (me/humanize (m/explain schema data))))
                    {:label label
                     :errors (me/humanize (m/explain schema data))})))
  data)

(defn- read-json-file [^File f]
  (when-not (.isFile f)
    (throw (ex-info (str "Missing extension data file: " (.getPath f)) {:path (.getPath f)})))
  (json/read-value (slurp f :encoding "UTF-8") read-mapper))

(defn validate-capacity-hold-policy
  "Validates raw JSON map `raw` against CapacityHoldPolicySchema and returns normalized
  kebab-case policy keys."
  [raw]
  (assert-valid! CapacityHoldPolicySchema raw "capacity-hold-policy")
  {:hold-duration-s (long (:hold_duration_s raw))
   :overbook-percent (long (:overbook_percent raw))
   :backfill-expired? (boolean (:backfill_expired raw))
   :max-active-holds-per-account (long (:max_active_holds_per_account raw))})

(defn load-capacity-hold-policy
  "Loads and validates `capacity-hold-policy.json` from `path` (file or directory)."
  [path]
  (let [f (io/file path)
        target (if (.isDirectory f) (io/file f "capacity-hold-policy.json") f)]
    (validate-capacity-hold-policy (read-json-file target))))

(defn- kw-snake->kebab [k]
  (keyword (str/replace (name k) "_" "-")))

(defn- normalize-vehicle-cfg [raw]
  {:enabled? (boolean (:enabled raw))
   :max-chargeable-g (long (:max_chargeable_g raw))
   :max-actual-g (long (:max_actual_g raw))
   :max-dims-cm (mapv long (:max_dims_cm raw))
   :max-linehaul-km (long (:max_linehaul_km raw))
   :allowed-in-alley? (boolean (:allowed_in_alley raw))
   :ban-exempt? (boolean (:ban_exempt raw))})

(defn- normalize-city-ban [raw]
  {:decision-number (:decision_number raw)
   :heavy-threshold-g (long (:heavy_threshold_g raw))
   :windows {:light (mapv (fn [[a b]] [(long a) (long b)]) (get-in raw [:windows :light]))
             :heavy (mapv (fn [[a b]] [(long a) (long b)]) (get-in raw [:windows :heavy]))}})

(defn load-vehicle-fit-boards
  "Loads and validates dated `vehicle-fit-boards.json`, sorted by `:effective-from`
  for lookup via `core.temporal/board-on-or-before`."
  [ext-dir]
  (let [raw (read-json-file (io/file ext-dir "vehicle-fit-boards.json"))
        _ (assert-valid! VehicleFitBoardsSchema raw "vehicle-fit-boards")]
    (->> raw
         (mapv (fn [b]
                 {:effective-from (temporal/parse-date (:effective_from b))
                  :tier-order (mapv #(keyword "vehicle" %) (:tier_order b))
                  :vehicles (into {}
                                  (map (fn [[k v]]
                                         [(keyword "vehicle" (name k)) (normalize-vehicle-cfg v)]))
                                  (:vehicles b))
                  :city-truck-bans (into {}
                                         (map (fn [[k v]]
                                                [(norm/normalize-name (name k))
                                                 (normalize-city-ban v)]))
                                         (:city_truck_bans b))}))
         (sort-by :effective-from)
         temporal/make-board-index)))

(defn load-promise-policy
  "Loads and validates `promise-policy.json` from `ext-dir`."
  [ext-dir]
  (let [raw (read-json-file (io/file ext-dir "promise-policy.json"))
        _ (assert-valid! PromisePolicySchema raw "promise-policy")]
    {:percentile (kw-snake->kebab (keyword (:default_percentile raw)))
     :calibration-slope (double (:calibration_slope raw))
     :multipliers (into {} (map (fn [[k v]] [(kw-snake->kebab k) (double v)])) (:multipliers raw))
     :sla {:grace-min (double (get-in raw [:sla :grace_min]))
           :credit-vnd (long (get-in raw [:sla :credit_vnd]))}
     :regimes (into {}
                    (map (fn [[k v]]
                           [(kw-snake->kebab k)
                            {:median-mult (double (:median_mult v))
                             :sigma (double (:sigma v))
                             :add-min (double (:add_min v))}]))
                    (:regimes raw))
     :mixed-hub-day-weights (mapv (fn [[k w]] [(kw-snake->kebab (keyword k)) (double w)])
                                  (:mixed_hub_day_weights raw))}))

(defn load-truck-ban-areas
  "Loads and validates `truck-ban-areas.geojson` from `ext-dir`, grouped by normalized city
  and sorted by `:effective-from` for lookup via `core.temporal/board-on-or-before`."
  [ext-dir]
  (let [raw (read-json-file (io/file ext-dir "truck-ban-areas.geojson"))
        _ (assert-valid! TruckBanAreasSchema raw "truck-ban-areas")
        parsed (mapv (fn [feat]
                       (let [props (:properties feat)
                             city (norm/normalize-name (:city props))]
                         {:id (:id feat)
                          :city city
                          :display-city (:city props)
                          :city-slug (:city_slug props)
                          :ban-zone-id (:ban_zone_id props)
                          :decision-number (:decision_number props)
                          :effective-from (temporal/parse-date (:effective_from props))
                          :source-url (:source_url props)
                          :ring (first (get-in feat [:geometry :coordinates]))}))
                     (:features raw))]
    (into {}
          (map (fn [[city feats]]
                 [city (temporal/make-board-index feats)]))
          (group-by :city parsed))))

(defn truck-ban-area-on
  "Returns the active truck-ban GeoJSON feature for `city` on `date` (LocalDate or ISO string)
  using `core.temporal/board-on-or-before`."
  [ext-data city date]
  (let [nc (norm/normalize-name city)
        ^LocalDate d (if (instance? LocalDate date) date (temporal/parse-date date))
        idx (get-in ext-data [:truck-ban-areas nc])]
    (when idx
      (temporal/board-on-or-before idx d))))

(defn- parse-double-strict [s field]
  (try
    (Double/parseDouble (str/trim (str s)))
    (catch NumberFormatException _
      (throw (ex-info (str "Invalid number in wards.csv field " field ": " s) {:field field :value s})))))

(defn- parse-bool-strict [s field]
  (case (str/lower-case (str/trim (str s)))
    "true" true
    "false" false
    (throw (ex-info (str "Invalid boolean in wards.csv field " field ": " s) {:field field :value s}))))

(defn load-wards-csv
  "Loads and validates `wards.csv` from `ext-dir`. Returns a map of
  {[norm-city norm-ward] {:city :ward :lat :lon :bbox [min-lat max-lat min-lon max-lon] :in-ban-zone?}}."
  [ext-dir]
  (let [f (io/file ext-dir "wards.csv")]
    (when-not (.isFile f)
      (throw (ex-info (str "Missing extension data file: " (.getPath f)) {:path (.getPath f)})))
    (with-open [rdr (io/reader f :encoding "UTF-8")]
      (let [rows (doall (csv/read-csv rdr))
            header (mapv str/trim (first rows))
            expected ["city" "ward" "lat" "lon" "min_lat" "max_lat" "min_lon" "max_lon" "in_ban_zone"]]
        (when-not (= expected header)
          (throw (ex-info "Invalid wards.csv header" {:expected expected :actual header})))
        (into {}
              (map (fn [[city ward lat lon min-lat max-lat min-lon max-lon ban?]]
                     (let [nc (norm/normalize-name city)
                           nw (norm/normalize-name ward)
                           dlat (parse-double-strict lat :lat)
                           dlon (parse-double-strict lon :lon)
                           bmin-lat (parse-double-strict min-lat :min_lat)
                           bmax-lat (parse-double-strict max-lat :max_lat)
                           bmin-lon (parse-double-strict min-lon :min_lon)
                           bmax-lon (parse-double-strict max-lon :max_lon)]
                       (when-not (and (seq nc) (seq nw) (<= bmin-lat dlat bmax-lat) (<= bmin-lon dlon bmax-lon))
                         (throw (ex-info "Invalid ward row in wards.csv"
                                         {:city city :ward ward :lat dlat :lon dlon})))
                       [[nc nw] {:city nc
                                 :ward nw
                                 :display-city (str/trim city)
                                 :display-ward (str/trim ward)
                                 :lat dlat
                                 :lon dlon
                                 :bbox [bmin-lat bmax-lat bmin-lon bmax-lon]
                                 :in-ban-zone? (parse-bool-strict ban? :in_ban_zone)}])))
              (rest rows))))))

(defn load-ext-data
  "Loads and validates all committed extension datasets from `ext-dir` (default \"data/ext\")."
  ([] (load-ext-data "data/ext"))
  ([ext-dir]
   (let [wards (load-wards-csv ext-dir)
         cities (->> (keys wards) (map first) distinct sort vec)]
     {:wards wards
      :cities cities
      :truck-ban-areas (load-truck-ban-areas ext-dir)
      :vehicle-fit-boards (load-vehicle-fit-boards ext-dir)
      :promise-policy (load-promise-policy ext-dir)
      :capacity-hold-policy (load-capacity-hold-policy ext-dir)})))

(defn vehicle-fit-board-on
  "Returns the active vehicle-fit board on `date` (LocalDate or ISO string) using
  `core.temporal/board-on-or-before`."
  [ext-data date]
  (let [^LocalDate d (if (instance? LocalDate date) date (temporal/parse-date date))]
    (temporal/board-on-or-before (:vehicle-fit-boards ext-data) d)))
