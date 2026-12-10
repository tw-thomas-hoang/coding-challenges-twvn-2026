(ns last-minute.coding-challenge-4.ext.data
  "Startup loader, Malli validator, and snake_case-to-kebab-case normalizer for committed
  extension datasets under `data/ext/`.

  Boundaries: owns UTF-8 disk I/O, schema validation, and key normalization for extension
  data; leaves temporal board lookup rules to `core.temporal` and runtime domain decisions
  to consumer namespaces (`ext.capacity-hold`, `ext.vehicle-fit`, `ext.routing-promise`,
  `ext.routing-address`). Contains no hardcoded city names or policy values.

  Actions: `load-*` functions read files from disk and throw `ex-info` on missing files,
  invalid headers, or schema violations. Calculations: `validate-*`, `truck-ban-area-on`,
  and `vehicle-fit-board-on` are pure."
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
  "Raw JSON schema for `capacity-hold-policy.json`: `:hold_duration_s` (seconds, >= 1),
  `:overbook_percent` (integer 0..100), `:backfill_expired` (boolean), and
  `:max_active_holds_per_account` (>= 1)."
  [:map
   [:hold_duration_s [:int {:min 1}]]
   [:overbook_percent [:int {:min 0 :max 100}]]
   [:backfill_expired :boolean]
   [:max_active_holds_per_account [:int {:min 1}]]])

(def VehicleConfigSchema
  "Raw JSON schema for one vehicle entry in `vehicle-fit-boards.json`: weights in grams
  (`:max_chargeable_g`, `:max_actual_g`), `:max_dims_cm` (`[length width height]` in cm),
  `:max_linehaul_km` in km, and boolean flags (`:enabled`, `:allowed_in_alley`, `:ban_exempt`)."
  [:map
   [:enabled :boolean]
   [:max_chargeable_g [:int {:min 1}]]
   [:max_actual_g [:int {:min 1}]]
   [:max_dims_cm [:tuple [:int {:min 1}] [:int {:min 1}] [:int {:min 1}]]]
   [:max_linehaul_km [:int {:min 1}]]
   [:allowed_in_alley :boolean]
   [:ban_exempt :boolean]])

(def CityBanSchema
  "Raw JSON schema for one city's truck-ban schedule: `:decision_number`,
  `:heavy_threshold_g` (grams), and `:windows` (`:light` and `:heavy` vectors of
  `[start-min end-min]` pairs in minutes from midnight, 0..1440)."
  [:map
   [:decision_number non-empty-str]
   [:heavy_threshold_g [:int {:min 1}]]
   [:windows [:map
              [:light [:vector window-pair]]
              [:heavy [:vector window-pair]]]]])

(def VehicleFitBoardSchema
  "Raw JSON schema for a single dated vehicle-fit board (`:effective_from` ISO
  `YYYY-MM-DD`, `:tier_order`, `:vehicles`, and `:city_truck_bans`)."
  [:map
   [:effective_from iso-date-str]
   [:tier_order [:vector [:enum "motorbike" "truck"]]]
   [:vehicles [:map-of :keyword VehicleConfigSchema]]
   [:city_truck_bans [:map-of :any CityBanSchema]]])

(def VehicleFitBoardsSchema
  "Raw JSON schema for `vehicle-fit-boards.json`: a non-empty vector of
  `VehicleFitBoardSchema`."
  [:vector {:min 1} VehicleFitBoardSchema])

(def RegimeSchema
  "Raw JSON schema for one travel-time regime: `:median_mult` (> 0.0), `:sigma` (>= 0.0),
  and `:add_min` (>= 0.0, minutes)."
  [:map
   [:median_mult [:and :double [:> 0.0]]]
   [:sigma [:and :double [:>= 0.0]]]
   [:add_min [:and :double [:>= 0.0]]]])

(def PromiseModelSchema
  "Raw JSON schema for a linear delivery-promise model: `:slope` (> 0) and `:buffer_min`
  (>= 0, minutes)."
  [:map
   [:slope [:and number? [:> 0]]]
   [:buffer_min [:and number? [:>= 0]]]])

(def PromisePolicySchema
  "Raw JSON schema for `promise-policy.json`: `:default_percentile`, `:calibration_slope`,
  `:control` and `:city_models` (`PromiseModelSchema`), `:multipliers`, `:sla`
  (`:grace_min` in minutes, `:credit_vnd` in VND), `:regimes` (`RegimeSchema`), and
  `:mixed_hub_day_weights`."
  [:map
   [:default_percentile [:enum "shortest_path" "p50" "p80" "p90" "p95"]]
   [:calibration_slope [:and number? [:> 0]]]
   [:control PromiseModelSchema]
   [:city_models [:map-of [:or :keyword non-empty-str] PromiseModelSchema]]
   [:multipliers [:map-of :keyword [:and number? [:> 0]]]]
   [:sla [:map
          [:grace_min [:and number? [:>= 0]]]
          [:credit_vnd [:int {:min 0}]]]]
   [:regimes [:map-of :keyword RegimeSchema]]
   [:mixed_hub_day_weights [:vector {:min 1} [:tuple non-empty-str [:and number? [:> 0]]]]]])

(def GeoJsonFeatureSchema
  "Raw JSON schema for one GeoJSON `Polygon` feature in `truck-ban-areas.geojson`: city
  and decision metadata under `:properties`, plus `:geometry` coordinate rings of `[lon lat]`
  doubles (at least 4 positions per ring)."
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
  "Raw JSON schema for `truck-ban-areas.geojson`: a `FeatureCollection` containing at least
  one `GeoJsonFeatureSchema`."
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
  "Returns a normalized kebab-case capacity-hold policy map (`:hold-duration-s`,
  `:overbook-percent`, `:backfill-expired?`, `:max-active-holds-per-account`) after
  validating `raw` against `CapacityHoldPolicySchema`. Throws `ex-info` with `:label` and
  humanized `:errors` on schema failure."
  [raw]
  (assert-valid! CapacityHoldPolicySchema raw "capacity-hold-policy")
  {:hold-duration-s (long (:hold_duration_s raw))
   :overbook-percent (long (:overbook_percent raw))
   :backfill-expired? (boolean (:backfill_expired raw))
   :max-active-holds-per-account (long (:max_active_holds_per_account raw))})

(defn load-capacity-hold-policy
  "Reads UTF-8 JSON from `path` (if `path` is a directory, reads
  `capacity-hold-policy.json` inside it) and returns the normalized map from
  `validate-capacity-hold-policy`. Throws `ex-info` when the file is missing or fails
  schema validation."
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
  "Reads and validates `vehicle-fit-boards.json` from `ext-dir`, returning a
  `core.temporal/make-board-index` sorted by `:effective-from` (`LocalDate`).
  Throws `ex-info` on missing file or schema violation.

  Normalized board shape (units: grams, cm, km, minutes since midnight `[start end)`):
  {:effective-from  LocalDate
   :tier-order      [:vehicle/motorbike :vehicle/truck ...]
   :vehicles        {vehicle-kw {:enabled? boolean
                                 :max-chargeable-g long
                                 :max-actual-g long
                                 :max-dims-cm [l w h]
                                 :max-linehaul-km long
                                 :allowed-in-alley? boolean
                                 :ban-exempt? boolean}}
   :city-truck-bans {norm-city {:decision-number string
                                :heavy-threshold-g long
                                :windows {:light [[start-min end-min] ...]
                                          :heavy [[start-min end-min] ...]}}}}"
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

(defn- normalize-promise-model [raw]
  {:slope (double (:slope raw))
   :buffer-min (double (:buffer_min raw))})

(defn validate-promise-policy
  "Returns a normalized kebab-case promise policy map (`:percentile`, `:calibration-slope`,
  `:control`, `:city-models`, `:multipliers`, `:sla`, `:regimes`, `:mixed-hub-day-weights`)
  after validating `raw` against `PromisePolicySchema`. Keys in `:city-models` are
  normalized via `core.normalize/normalize-name`. Throws `ex-info` on schema failure."
  [raw]
  (assert-valid! PromisePolicySchema raw "promise-policy")
  {:percentile (kw-snake->kebab (keyword (:default_percentile raw)))
   :calibration-slope (double (:calibration_slope raw))
   :control (normalize-promise-model (:control raw))
   :city-models (into {}
                      (map (fn [[k v]]
                             [(norm/normalize-name (name k))
                              (normalize-promise-model v)]))
                      (:city_models raw))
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
                                (:mixed_hub_day_weights raw))})

(defn load-promise-policy
  "Reads UTF-8 JSON from `path` (if `path` is a directory, reads `promise-policy.json`
  inside it) and returns the normalized map from `validate-promise-policy`. Throws
  `ex-info` when the file is missing or fails schema validation."
  [path]
  (let [f (io/file path)
        target (if (.isDirectory f) (io/file f "promise-policy.json") f)]
    (validate-promise-policy (read-json-file target))))

(defn load-truck-ban-areas
  "Reads and validates `truck-ban-areas.geojson` from `ext-dir`, returning
  `{norm-city board-index}` where each value is a `core.temporal/make-board-index` of
  feature maps (`:id`, `:city`, `:display-city`, `:city-slug`, `:ban-zone-id`,
  `:decision-number`, `:effective-from` as `LocalDate`, `:source-url`, and `:ring`).
  Retains only the exterior polygon ring (`first` of `:coordinates`); interior holes are
  ignored. Throws `ex-info` on missing file or schema violation."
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
  "Returns the active truck-ban feature map for `city` (normalized via
  `core.normalize/normalize-name`) on `date` (`LocalDate` or ISO `YYYY-MM-DD` string)
  from `ext-data`, or `nil` when `city` has no ban-area index or no feature is effective
  on or before `date`."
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
  "Reads and validates `wards.csv` from `ext-dir` eagerly, checking the exact header,
  strict double and boolean fields, non-empty normalized names, and centroid-in-bbox
  bounds. Returns `{[norm-city norm-ward] {:city :ward :display-city :display-ward :lat
  :lon :bbox [min-lat max-lat min-lon max-lon] :in-ban-zone?}}` with coordinates in WGS84
  degrees. Throws `ex-info` on missing file, header mismatch, or invalid row."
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
  "Reads and validates all committed extension datasets from `ext-dir` (default
  `\"data/ext\"`). Returns `{:wards :cities :truck-ban-areas :vehicle-fit-boards
  :promise-policy :capacity-hold-policy}`, where `:cities` is a sorted vector of distinct
  normalized city names from `:wards`. Throws `ex-info` on any missing or invalid file."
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
  "Returns the active vehicle-fit board from `ext-data` on `date` (`LocalDate` or ISO
  `YYYY-MM-DD` string) via `core.temporal/board-on-or-before`, or `nil` when `date`
  precedes every board."
  [ext-data date]
  (let [^LocalDate d (if (instance? LocalDate date) date (temporal/parse-date date))]
    (temporal/board-on-or-before (:vehicle-fit-boards ext-data) d)))
