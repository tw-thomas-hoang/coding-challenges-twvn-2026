(ns delivery.shell.data
  "Startup data loader and Malli schema guard for all 7 challenge data files.
   Loads data once per run and parses dates, unit amounts and enum values.
   Names remain normalized strings; counts and percentages remain integers.
   Missing or malformed inputs fail at startup."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.routes :as routes]
            [delivery.core.temporal :as temporal]
            [jsonista.core :as jsonista]
            [malli.core :as m]
            [malli.error :as me])
  (:import [java.util HashMap]))

(set! *warn-on-reflection* true)

(def ^:private iso-date-schema
  [:re #"^\d{4}-\d{2}-\d{2}$"])

(def ^:private pos-int-schema
  [:and int? [:> 0]])

(def ^:private non-neg-int-schema
  [:and int? [:>= 0]])

(def ^:private lane-schema
  [:map
   [:first_block non-neg-int-schema]
   [:per_extra_block non-neg-int-schema]
   [:vehicle [:enum "motorbike" "truck"]]
   [:transit_days non-neg-int-schema]])

(def ^:private fuel-cfg-schema
  [:map
   [:type [:enum "petrol" "diesel"]]
   [:reference_price non-neg-int-schema]])

(def ^:private fees-schema
  [:map
   [:first_block_g pos-int-schema]
   [:extra_block_g pos-int-schema]
   [:lanes [:map
            [:LOCAL lane-schema]
            [:SAME_PROVINCE lane-schema]
            [:SAME_REGION lane-schema]
            [:CROSS_REGION lane-schema]]]
   [:fuel [:map
           [:motorbike fuel-cfg-schema]
           [:truck fuel-cfg-schema]]]
   [:surcharge_percent_per_step non-neg-int-schema]
   [:cap_percent non-neg-int-schema]])

(def ^:private provinces-schema
  [:and vector? [:sequential string?] [:fn seq]])

(def ^:private regions-schema
  [:and [:map-of string? string?] [:fn seq]])

(def ^:private fuel-board-schema
  [:map
   [:effective_from iso-date-schema]
   [:petrol non-neg-int-schema]
   [:diesel non-neg-int-schema]])

(def ^:private fuel-prices-schema
  [:and vector? [:sequential fuel-board-schema] [:fn seq]])

(def ^:private capacity-board-schema
  [:map
   ["effective_from" iso-date-schema]
   ["motorbike_kg_per_day" [:map-of string? pos-int-schema]]
   ["truck_kg_per_day" [:map-of string? pos-int-schema]]])

(def ^:private capacity-schema
  [:and vector? [:sequential capacity-board-schema] [:fn seq]])

(def ^:private roads-schema
  [:map
   [:effective_from iso-date-schema]
   [:motorbike_max_km non-neg-int-schema]
   [:extra_day_km pos-int-schema]
   [:roads [:sequential
            [:map
             [:from string?]
             [:to string?]
             [:km non-neg-int-schema]]]]])

(def ^:private expected-csv-header
  ["old_province" "old_district" "old_ward" "new_province" "new_ward" "effective_from"])

(def ^:private kw-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private str-mapper
  (jsonista/object-mapper {:decode-key-fn false :bigdecimals true}))

(defn- read-json-file [^String path kw?]
  (let [f (io/file path)]
    (when-not (.isFile f)
      (throw (ex-info (str "Required data file not found: " path) {:path path})))
    (jsonista/read-value f (if kw? kw-mapper str-mapper))))

(defn- guard-schema! [label schema data]
  (when-not (m/validate schema data)
    (throw (ex-info (str "Invalid data file " label ": " (pr-str (me/humanize (m/explain schema data))))
                    {:file label
                     :errors (me/humanize (m/explain schema data))}))))

(defn- read-and-validate-mapping [^String path]
  (let [f (io/file path)]
    (when-not (.isFile f)
      (throw (ex-info (str "Required data file not found: " path) {:path path})))
    (let [rows (with-open [r (io/reader f :encoding "UTF-8")]
                 (doall (csv/read-csv r)))
          header (first rows)
          data-rows (vec (rest rows))]
      (when (not= header expected-csv-header)
        (throw (ex-info (str "Invalid mapping.csv header: expected " expected-csv-header ", got " header)
                        {:file path :expected expected-csv-header :actual header})))
      (when (empty? data-rows)
        (throw (ex-info "Invalid mapping.csv: must contain at least one row" {:file path})))
      (let [merger-date (nth (first data-rows) 5)]
        (when-not (m/validate iso-date-schema merger-date)
          (throw (ex-info (str "Invalid merger effective_from date in mapping.csv: " merger-date)
                          {:file path :effective_from merger-date})))
        (doseq [[idx row] (map-indexed vector data-rows)]
          (when (not= (count row) 6)
            (throw (ex-info (str "Invalid mapping.csv row " (+ idx 2) ": expected 6 columns")
                            {:file path :row (+ idx 2) :columns (count row)})))
          (when (not= (nth row 5) merger-date)
            (throw (ex-info (str "Inconsistent effective_from in mapping.csv row " (+ idx 2))
                            {:file path :row (+ idx 2) :expected merger-date :actual (nth row 5)}))))
        {:merger-date merger-date :rows data-rows}))))

(defn load-rules
  "Loads and validates all 7 data files from data-dir once at startup."
  [^String data-dir]
  (let [fees-raw (read-json-file (str data-dir "/fees.json") true)
        provs-raw (read-json-file (str data-dir "/provinces.json") false)
        regions-raw (read-json-file (str data-dir "/regions.json") false)
        fuel-raw (read-json-file (str data-dir "/fuel-prices.json") true)
        cap-raw (read-json-file (str data-dir "/capacity.json") false)
        roads-raw (read-json-file (str data-dir "/roads.json") true)
        _ (guard-schema! "fees.json" fees-schema fees-raw)
        _ (guard-schema! "provinces.json" provinces-schema provs-raw)
        _ (guard-schema! "regions.json" regions-schema regions-raw)
        _ (guard-schema! "fuel-prices.json" fuel-prices-schema fuel-raw)
        _ (guard-schema! "capacity.json" capacity-schema cap-raw)
        _ (guard-schema! "roads.json" roads-schema roads-raw)
        {:keys [merger-date rows]} (read-and-validate-mapping (str data-dir "/mapping.csv"))
        old->new (HashMap.)
        new->info (HashMap.)
        old-prov->new-prov (HashMap.)
        _ (doseq [[op od ow np nw _ef] rows]
            (let [nop (norm/normalize-name op)
                  nod (norm/normalize-name od)
                  now (norm/normalize-name ow)
                  nnp (norm/normalize-name np)
                  nnw (norm/normalize-name nw)
                  info {:province nnp :ward nnw :depot nop}]
              (.put old->new [nop nod now] info)
              (.put new->info [nnp nnw] info)
              (.put old-prov->new-prov nop nnp)))
        provinces (set (map norm/normalize-name provs-raw))
        regions (into {} (map (fn [[p reg]] [(norm/normalize-name p) (norm/normalize-name reg)]) regions-raw))
        fuel-boards (temporal/make-board-index
                     (mapv (fn [b]
                             {:effective_from (temporal/parse-date (:effective_from b))
                              :fuel/petrol (domain/money-vnd (long (:petrol b)))
                              :fuel/diesel (domain/money-vnd (long (:diesel b)))})
                           fuel-raw))
        cap-norm (mapv (fn [b]
                         {:effective_from (temporal/parse-date (get b "effective_from"))
                          :motorbike (into {} (map (fn [[k v]] [(norm/normalize-name k) (domain/weight-grams (* (long v) 1000))])
                                                   (get b "motorbike_kg_per_day")))
                          :truck (into {} (map (fn [[k v]] [(norm/normalize-name k) (domain/weight-grams (* (long v) 1000))])
                                               (get b "truck_kg_per_day")))})
                       cap-raw)
        cap-boards (temporal/make-board-index cap-norm)
        roads (routes/build-road-graph roads-raw)
        lanes (into {} (map (fn [[k v]]
                              [(domain/parse-lane (name k))
                               {:first_block (domain/money-vnd (long (:first_block v)))
                                :per_extra_block (domain/money-vnd (long (:per_extra_block v)))
                                :vehicle (domain/parse-vehicle (:vehicle v))
                                :transit_days (long (:transit_days v))}])
                            (:lanes fees-raw)))
        fuel-cfg (into {} (map (fn [[k v]]
                                 [(domain/parse-vehicle (name k))
                                  {:type (domain/parse-fuel (name (:type v)))
                                   :ref (domain/money-vnd (long (:reference_price v)))}])
                               (:fuel fees-raw)))]
    {:fees {:first_block_g (domain/weight-grams (long (:first_block_g fees-raw)))
            :extra_block_g (domain/weight-grams (long (:extra_block_g fees-raw)))
            :lanes lanes
            :fuel fuel-cfg
            :surcharge_percent_per_step (long (:surcharge_percent_per_step fees-raw))
            :cap_percent (long (:cap_percent fees-raw))}
     :provinces provinces
     :regions regions
     :fuel-boards fuel-boards
     :cap-boards cap-boards
     :merger-date (temporal/parse-date merger-date)
     :old->new old->new
     :new->info new->info
     :old-prov->new-prov old-prov->new-prov
     :roads roads}))
