(ns last-minute.coding-challenge-4.shell.data
  "Loads and validates all seven challenge data files at startup with Malli (ADR 0003, ADR 0004, ADR 0005)."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [malli.core :as m]
            [malli.error :as me])
  (:import [java.io File]
           [java.math BigDecimal RoundingMode]
           [java.time LocalDate]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper
  (jsonista/object-mapper {:decode-key-fn true}))

(def ^:private capacity-mapper
  (jsonista/object-mapper {:decode-key-fn false :bigdecimals true}))

(def ^:private iso-date-schema
  [:and :string [:fn {:error/message "expected YYYY-MM-DD date"}
                 (fn [s]
                   (try (boolean (LocalDate/parse ^String s))
                        (catch Exception _ false)))]])

(def ^:private pos-int-schema [:int {:min 1}])
(def ^:private non-neg-int-schema [:int {:min 0}])

(def ^:private lane-config-schema
  [:map
   [:first_block non-neg-int-schema]
   [:per_extra_block non-neg-int-schema]
   [:vehicle [:enum "motorbike" "truck"]]
   [:transit_days non-neg-int-schema]])

(def ^:private fees-schema
  [:map
   [:first_block_g pos-int-schema]
   [:extra_block_g pos-int-schema]
   [:lanes [:map
            [:LOCAL lane-config-schema]
            [:SAME_PROVINCE lane-config-schema]
            [:SAME_REGION lane-config-schema]
            [:CROSS_REGION lane-config-schema]]]
   [:fuel [:map
           [:motorbike [:map [:type [:enum "petrol" "diesel"]] [:reference_price non-neg-int-schema]]]
           [:truck [:map [:type [:enum "petrol" "diesel"]] [:reference_price non-neg-int-schema]]]]]
   [:surcharge_percent_per_step non-neg-int-schema]
   [:cap_percent non-neg-int-schema]])

(def ^:private provinces-schema
  [:vector {:min 1} :string])

(def ^:private regions-schema
  [:map-of :string :string])

;; Open map schema (no :closed true) so future bitemporal fields like published_at stay accepted.
(def ^:private fuel-board-schema
  [:map
   [:effective_from iso-date-schema]
   [:petrol non-neg-int-schema]
   [:diesel non-neg-int-schema]])

(def ^:private fuel-prices-schema
  [:vector {:min 1} fuel-board-schema])

(def ^:private ^BigDecimal one-gram-kg (BigDecimal/valueOf 1 3))

;; The first kilogram value whose whole-gram floor is above signed long.
(def ^:private ^BigDecimal capacity-kg-limit (.add (BigDecimal/valueOf Long/MAX_VALUE 3) one-gram-kg))

(defn- capacity-grams
  "Returns the whole-gram floor of non-negative decimal kilograms, or nil if invalid
  or outside the signed-long capacity domain."
  [kg]
  (when (or (integer? kg) (instance? BigDecimal kg))
    (let [^BigDecimal amount (bigdec kg)]
      (when (and (not (neg? (.signum amount)))
                 (neg? (.compareTo amount capacity-kg-limit)))
        ;; A tiny exponent cannot affect a whole-gram comparison. Avoid rescaling it.
        (if (neg? (.compareTo amount one-gram-kg))
          0
          (.longValueExact (.movePointRight (.setScale amount 3 RoundingMode/DOWN) 3)))))))

(def ^:private capacity-kg-schema
  [:fn {:error/message "expected non-negative numeric kg with a signed 64-bit whole-gram floor"}
   (comp some? capacity-grams)])

(def ^:private capacity-board-schema
  [:map
   ["effective_from" iso-date-schema]
   ["motorbike_kg_per_day" [:map-of :string capacity-kg-schema]]
   ["truck_kg_per_day" [:map-of :string capacity-kg-schema]]])

(def ^:private capacity-schema
  [:vector {:min 1} capacity-board-schema])

(def ^:private roads-schema
  [:map
   [:effective_from iso-date-schema]
   [:motorbike_max_km non-neg-int-schema]
   [:extra_day_km pos-int-schema]
   [:roads [:vector [:map
                     [:from :string]
                     [:to :string]
                     [:km pos-int-schema]]]]])

(defn- read-json-file [^File dir ^String fname]
  (let [f (io/file dir fname)]
    (when-not (.isFile f)
      (throw (ex-info (str "Required data file not found: " (.getPath f))
                      {:file (.getPath f)})))
    (try
      (jsonista/read-value f read-mapper)
      (catch Exception e
        (throw (ex-info (str "Malformed JSON in " (.getPath f) ": " (.getMessage e))
                        {:file (.getPath f)} e))))))

(defn- validate! [schema data label]
  (when-not (m/validate schema data)
    (throw (ex-info (str "Startup validation failed for " label ": "
                         (pr-str (me/humanize (m/explain schema data))))
                    {:file label
                     :explanation (me/humanize (m/explain schema data))})))
  data)

(defn- load-mapping [^File dir]
  (let [f (io/file dir "mapping.csv")]
    (when-not (.isFile f)
      (throw (ex-info (str "Required data file not found: " (.getPath f))
                      {:file (.getPath f)})))
    (with-open [rdr (io/reader f :encoding "UTF-8")]
      ;; Realize lazy CSV sequence eagerly before with-open closes the underlying reader.
      (let [rows (doall (csv/read-csv rdr))
            header (first rows)
            body (remove #(every? str/blank? %) (rest rows))]
        (when-not (= header ["old_province" "old_district" "old_ward" "new_province" "new_ward" "effective_from"])
          (throw (ex-info (str "Unexpected header in mapping.csv: " (pr-str header))
                          {:file (.getPath f) :header header})))
        (when (empty? body)
          (throw (ex-info "mapping.csv must contain at least one row" {:file (.getPath f)})))
        (let [dates (set (map #(nth % 5) body))]
          (when-not (= 1 (count dates))
            (throw (ex-info (str "mapping.csv must share one effective_from date, found: " (pr-str dates))
                            {:file (.getPath f) :dates dates})))
          (let [merger-date (temporal/parse-date (first dates))]
            (reduce
             (fn [acc [old-p old-d old-w new-p new-w _]]
               (let [nop (norm/normalize-name old-p)
                     nod (norm/normalize-name old-d)
                     now (norm/normalize-name old-w)
                     nnp (norm/normalize-name new-p)
                     nnw (norm/normalize-name new-w)]
                 (-> acc
                     (assoc-in [:old->new-ward [nop nod now]]
                               {:new-province nnp :new-ward nnw :old-province nop})
                     (assoc-in [:new-ward->depot [nnp nnw]] nop)
                     (assoc-in [:old-prov->new-prov nop] nnp))))
             {:merger-date merger-date
              :old->new-ward {}
              :new-ward->depot {}
              :old-prov->new-prov {}}
             body)))))))

(defn- build-adjacency [roads]
  (reduce
   (fn [adj {:keys [from to km]}]
     (let [a (norm/normalize-name from)
           b (norm/normalize-name to)
           d (long km)]
       (-> adj
           (update a (fnil conj []) [b d])
           (update b (fnil conj []) [a d]))))
   {}
   roads))

(defn- hub-capacities-in-grams [kg-by-hub]
  (into {} (map (fn [[hub kg]] [(norm/normalize-name hub) (capacity-grams kg)])) kg-by-hub))

(defn load-rules
  "Returns normalized rules loaded from the seven files in `data-dir`.
  Normalizes administrative names, converts capacity kg to grams, and indexes effective-date
  boards. Throws on file, parse, or schema errors; does not validate all cross-file
  relationships or unique board dates."
  [^String data-dir]
  (let [dir (io/file data-dir)]
    (when-not (.isDirectory dir)
      (throw (ex-info (str "Data directory not found: " data-dir) {:data-dir data-dir})))
    (let [raw-fees (validate! fees-schema (read-json-file dir "fees.json") "fees.json")
          raw-provs (validate! provinces-schema (read-json-file dir "provinces.json") "provinces.json")
          raw-regions (validate! regions-schema (jsonista/read-value (io/file dir "regions.json") (jsonista/object-mapper {:decode-key-fn false})) "regions.json")
          raw-fuel (validate! fuel-prices-schema (read-json-file dir "fuel-prices.json") "fuel-prices.json")
          raw-cap (validate! capacity-schema (jsonista/read-value (io/file dir "capacity.json") capacity-mapper) "capacity.json")
          raw-roads (validate! roads-schema (read-json-file dir "roads.json") "roads.json")
          mapping (load-mapping dir)

          provinces (set (map norm/normalize-name raw-provs))
          regions (into {} (map (fn [[k v]] [(norm/normalize-name k) (norm/normalize-name v)]) raw-regions))
          lanes (into {}
                      (map (fn [[k cfg]]
                             [(get domain/wire->lane (name k))
                              {:first-block (long (:first_block cfg))
                               :per-extra-block (long (:per_extra_block cfg))
                               :vehicle (get domain/wire->vehicle (:vehicle cfg))
                               :transit-days (long (:transit_days cfg))}])
                           (:lanes raw-fees)))
          fuel-cfg {:vehicle/motorbike {:type (keyword (get-in raw-fees [:fuel :motorbike :type]))
                                        :reference-price (long (get-in raw-fees [:fuel :motorbike :reference_price]))}
                    :vehicle/truck {:type (keyword (get-in raw-fees [:fuel :truck :type]))
                                    :reference-price (long (get-in raw-fees [:fuel :truck :reference_price]))}}
          fuel-boards (mapv (fn [b]
                              {:effective-from (temporal/parse-date (:effective_from b))
                               :petrol (long (:petrol b))
                               :diesel (long (:diesel b))})
                            raw-fuel)
          cap-boards (mapv (fn [b]
                             {:effective-from (temporal/parse-date (get b "effective_from"))
                              :motorbike-g (hub-capacities-in-grams (get b "motorbike_kg_per_day"))
                              :truck-g (hub-capacities-in-grams (get b "truck_kg_per_day"))})
                           raw-cap)]
      {:fees {:first-block-g (long (:first_block_g raw-fees))
              :extra-block-g (long (:extra_block_g raw-fees))
              :lanes lanes
              :fuel fuel-cfg
              :surcharge-percent-per-step (long (:surcharge_percent_per_step raw-fees))
              :cap-percent (long (:cap_percent raw-fees))}
       :provinces provinces
       :regions regions
       :fuel-index (temporal/make-board-index fuel-boards)
       :capacity-index (temporal/make-board-index cap-boards)
       :merger-date (:merger-date mapping)
       :old->new-ward (:old->new-ward mapping)
       :new-ward->depot (:new-ward->depot mapping)
       :old-prov->new-prov (:old-prov->new-prov mapping)
       :roads-date (temporal/parse-date (:effective_from raw-roads))
       :motorbike-max-km (long (:motorbike_max_km raw-roads))
       :extra-day-km (long (:extra_day_km raw-roads))
       :adjacency (build-adjacency (:roads raw-roads))})))
