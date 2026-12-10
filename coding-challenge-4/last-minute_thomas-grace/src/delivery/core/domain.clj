(ns delivery.core.domain
  "Domain values and wire conversions. Checked constructors enforce invariants;
   Clojure's generated record factories do not."
  (:require [malli.core :as m])
  (:import [java.time LocalDate]))

(set! *warn-on-reflection* true)

(defrecord WeightGrams [grams])
(defrecord MoneyVnd [vnd])
(defrecord DistanceKm [km])
(defrecord HubKey [vehicle hub-name])

(defn nonnegative-long? [n]
  (and (integer? n) (<= 0 n Long/MAX_VALUE)))

(defn weight? [x]
  (and (instance? WeightGrams x) (nonnegative-long? (:grams x))))

(defn money? [x]
  (and (instance? MoneyVnd x) (nonnegative-long? (:vnd x))))

(defn distance? [x]
  (and (instance? DistanceKm x) (nonnegative-long? (:km x))))

(def vehicle-schema [:enum :vehicle/motorbike :vehicle/truck])
(def lane-schema [:enum :lane/local :lane/same-province :lane/same-region :lane/cross-region])
(def reason-schema
  [:enum :reason/no-price-board :reason/unknown-province :reason/missing-district
   :reason/bad-weight :reason/bad-dimensions :reason/unknown-ward
   :reason/unknown-new-address :reason/no-route :reason/too-heavy])
(def weight-schema [:fn weight?])
(def money-schema [:fn money?])
(def distance-schema [:fn distance?])
(def date-schema [:fn #(instance? LocalDate %)])
(def hub-schema
  [:and [:fn #(instance? HubKey %)]
   [:map [:vehicle vehicle-schema] [:hub-name [:string {:min 1}]]]])
(def dimensions-schema
  [:map [:length pos-int?] [:width pos-int?] [:height pos-int?]])
(def parsed-order-schema
  [:map
   [:order-id :string] [:created-at date-schema]
   [:from :map] [:to :map] [:weight [:maybe weight-schema]]
   [:dims [:maybe [:or [:= :dims/invalid] dimensions-schema]]] [:raw :map]])
(def evaluated-schema
  [:multi {:dispatch :kind}
   [:result/rejected [:map [:kind [:= :result/rejected]] [:quote :map]]]
   [:result/priced
    [:map [:kind [:= :result/priced]] [:order-id :string] [:created-at date-schema]
     [:lane lane-schema] [:vehicle vehicle-schema] [:chargeable-g weight-schema]
     [:base money-schema] [:surcharge money-schema] [:total money-schema]
     [:distance-km [:maybe distance-schema]] [:total-transit-days nat-int?]]]])

(defn weight-grams
  "Checked WeightGrams constructor. Accepts any nonnegative whole number of grams.
   Zero is legal: the volumetric weight of an unmeasured parcel and an empty hub load."
  [g]
  {:post [(instance? WeightGrams %)]}
  (when-not (nonnegative-long? g)
    (throw (ex-info "WeightGrams requires a nonnegative long gram count" {:grams g})))
  (let [v (long g)]
    (->WeightGrams v)))

(def zero-weight (weight-grams 0))

(defn money-vnd
  "Checked MoneyVnd constructor. Accepts any nonnegative whole number of dong."
  [vnd]
  {:post [(instance? MoneyVnd %)]}
  (when-not (nonnegative-long? vnd)
    (throw (ex-info "MoneyVnd requires a nonnegative long dong amount" {:vnd vnd})))
  (let [v (long vnd)]
    (->MoneyVnd v)))

(defn distance-km
  "Checked DistanceKm constructor. Accepts any nonnegative whole number of kilometres.
   Zero is legal: the distance between a depot and itself."
  [km]
  {:post [(instance? DistanceKm %)]}
  (when-not (nonnegative-long? km)
    (throw (ex-info "DistanceKm requires a nonnegative long kilometre count" {:km km})))
  (let [v (long km)]
    (->DistanceKm v)))

(defn hub-key
  "Checked HubKey constructor for one dispatch hub: a :vehicle/ enum keyword and the
   already-normalized hub name (a motorbike origin province or a truck origin region).
   Name normalization happens at the parse and load boundaries, never here."
  [vehicle hub-name]
  {:post [(instance? HubKey %)]}
  (when-not (and (#{:vehicle/motorbike :vehicle/truck} vehicle)
                 (string? hub-name) (seq hub-name))
    (throw (ex-info "HubKey requires a vehicle enum and a nonempty normalized name"
                    {:vehicle vehicle :hub-name hub-name})))
  (->HubKey vehicle hub-name))

(defn parse-lane
  "Converts a wire lane name (fees.json, traces) into the :lane/ enum."
  [s]
  (case s
    "LOCAL" :lane/local
    "SAME_PROVINCE" :lane/same-province
    "SAME_REGION" :lane/same-region
    "CROSS_REGION" :lane/cross-region
    (throw (ex-info "Unknown wire lane name" {:lane s}))))

(defn lane-name
  "Converts a :lane/ enum into its contract wire name (quotes, traces)."
  [lane]
  (case lane
    :lane/local "LOCAL"
    :lane/same-province "SAME_PROVINCE"
    :lane/same-region "SAME_REGION"
    :lane/cross-region "CROSS_REGION"
    (throw (ex-info "Unknown lane enum" {:lane lane}))))

(defn parse-vehicle
  "Converts a wire vehicle name (fees.json, traces) into the :vehicle/ enum."
  [s]
  (case s
    "motorbike" :vehicle/motorbike
    "truck" :vehicle/truck
    (throw (ex-info "Unknown wire vehicle name" {:vehicle s}))))

(defn vehicle-name
  "Converts a :vehicle/ enum into its contract wire name (quotes, traces)."
  [vehicle]
  (case vehicle
    :vehicle/motorbike "motorbike"
    :vehicle/truck "truck"
    (throw (ex-info "Unknown vehicle enum" {:vehicle vehicle}))))

(defn parse-reason
  "Converts a wire rejection reason (quotes, traces) into the :reason/ enum."
  [s]
  (case s
    "NO_PRICE_BOARD" :reason/no-price-board
    "UNKNOWN_PROVINCE" :reason/unknown-province
    "MISSING_DISTRICT" :reason/missing-district
    "BAD_WEIGHT" :reason/bad-weight
    "BAD_DIMENSIONS" :reason/bad-dimensions
    "UNKNOWN_WARD" :reason/unknown-ward
    "UNKNOWN_NEW_ADDRESS" :reason/unknown-new-address
    "NO_ROUTE" :reason/no-route
    "TOO_HEAVY" :reason/too-heavy
    (throw (ex-info "Unknown wire rejection reason" {:reason s}))))

(defn reason-name
  "Converts a :reason/ enum into its contract wire name (quotes, traces)."
  [reason]
  (case reason
    :reason/no-price-board "NO_PRICE_BOARD"
    :reason/unknown-province "UNKNOWN_PROVINCE"
    :reason/missing-district "MISSING_DISTRICT"
    :reason/bad-weight "BAD_WEIGHT"
    :reason/bad-dimensions "BAD_DIMENSIONS"
    :reason/unknown-ward "UNKNOWN_WARD"
    :reason/unknown-new-address "UNKNOWN_NEW_ADDRESS"
    :reason/no-route "NO_ROUTE"
    :reason/too-heavy "TOO_HEAVY"
    (throw (ex-info "Unknown rejection reason enum" {:reason reason}))))

(defn parse-status
  "Converts a wire quote status (quotes, traces) into the :status/ enum."
  [s]
  (case s
    "quoted" :status/quoted
    "rejected" :status/rejected
    (throw (ex-info "Unknown wire status name" {:status s}))))

(defn status-name
  "Converts a :status/ enum into its contract wire name (quotes, traces)."
  [status]
  (case status
    :status/quoted "quoted"
    :status/rejected "rejected"
    (throw (ex-info "Unknown status enum" {:status status}))))

(defn parse-fuel
  "Converts a wire fuel name (fees.json) into the :fuel/ enum."
  [s]
  (case s
    "petrol" :fuel/petrol
    "diesel" :fuel/diesel
    (throw (ex-info "Unknown wire fuel name" {:fuel s}))))

(defn fuel-name
  "Converts a :fuel/ enum into its contract wire name (traces)."
  [fuel]
  (case fuel
    :fuel/petrol "petrol"
    :fuel/diesel "diesel"
    (throw (ex-info "Unknown fuel enum" {:fuel fuel}))))

(m/=> weight-grams [:=> [:cat [:fn nonnegative-long?]] weight-schema])
(m/=> money-vnd [:=> [:cat [:fn nonnegative-long?]] money-schema])
(m/=> distance-km [:=> [:cat [:fn nonnegative-long?]] distance-schema])
(m/=> hub-key [:=> [:cat vehicle-schema [:string {:min 1}]] hub-schema])
