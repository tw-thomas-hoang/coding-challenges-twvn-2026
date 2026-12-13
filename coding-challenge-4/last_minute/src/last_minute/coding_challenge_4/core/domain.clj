(ns last-minute.coding-challenge-4.core.domain
  "Checked domain value records and wire-name mappings for the quote engine.

  Java-to-Clojure note: defrecord generates raw constructors (->MoneyVnd, map->MoneyVnd)
  that bypass invariants. Always construct values via the checked functions below
  (money-vnd, weight-grams, distance-km), which enforce :pre checks while *assert* is on
  and carry Malli m/=> schemas instrumented during tests. int? accepts fixed-precision
  integers (including Long); ^long is compiler type guidance, not a runtime validator.

  HubKey is declared per ADR 0002 but unused at runtime: core.dispatch-state uses
  3-element vectors [slot hub-name day] as map keys to avoid record-equality overhead."
  (:require [malli.core :as m]))

(set! *warn-on-reflection* true)

;; Units: MoneyVnd (:vnd in VND), WeightGrams (:g in grams), DistanceKm (:km in km).
;; Construct via checked functions below; HubKey is unused at runtime (vector keys are used).
(defrecord MoneyVnd [vnd])
(defrecord WeightGrams [^long g])
(defrecord DistanceKm [^long km])
(defrecord HubKey [slot hub-name day])

(def volume-divisor
  "Cubic centimetres per gram of volumetric weight."
  5)

(defn- non-negative-integer? [n]
  (and (integer? n) (not (neg? n))))

(defn money-vnd
  "Returns MoneyVnd for a non-negative integer `n` in VND.
  Stores fixed-precision inputs as Long and preserves exact larger integers."
  ^MoneyVnd [n]
  {:pre [(non-negative-integer? n)]}
  (->MoneyVnd (if (int? n) (long n) n)))

(defn weight-grams
  "Returns WeightGrams for non-negative fixed-precision integer `n` in grams."
  ^WeightGrams [n]
  {:pre [(int? n) (>= (long n) 0)]}
  (->WeightGrams (long n)))

(defn distance-km
  "Returns DistanceKm for non-negative fixed-precision integer `n` in kilometres."
  ^DistanceKm [n]
  {:pre [(int? n) (>= (long n) 0)]}
  (->DistanceKm (long n)))

(defn hub-key
  "Returns HubKey for `slot` (:motorbike or :truck), string `hub-name`, and non-nil `day`.
  Does not check the type of `day`; runtime dispatch uses vector keys instead."
  ^HubKey [slot hub-name day]
  {:pre [(#{:motorbike :truck} slot) (string? hub-name) (some? day)]}
  (->HubKey slot hub-name day))

;; Malli instance checks only; checked constructor functions own non-negative validation.
(def MoneyVndSchema [:fn {:error/message "expected MoneyVnd"} #(instance? MoneyVnd %)])
(def WeightGramsSchema [:fn {:error/message "expected WeightGrams"} #(instance? WeightGrams %)])
(def DistanceKmSchema [:fn {:error/message "expected DistanceKm"} #(instance? DistanceKm %)])

(m/=> money-vnd [:=> [:cat [:fn {:error/message "expected non-negative whole VND"}
                                 non-negative-integer?]] MoneyVndSchema])
(m/=> weight-grams [:=> [:cat [:int {:min 0}]] WeightGramsSchema])
(m/=> distance-km [:=> [:cat [:int {:min 0}]] DistanceKmSchema])

(def lane->wire
  {:lane/local "LOCAL"
   :lane/same-province "SAME_PROVINCE"
   :lane/same-region "SAME_REGION"
   :lane/cross-region "CROSS_REGION"})

(def wire->lane
  {"LOCAL" :lane/local
   "SAME_PROVINCE" :lane/same-province
   "SAME_REGION" :lane/same-region
   "CROSS_REGION" :lane/cross-region})

(def reason->wire
  {:reason/no-price-board "NO_PRICE_BOARD"
   :reason/unknown-province "UNKNOWN_PROVINCE"
   :reason/missing-district "MISSING_DISTRICT"
   :reason/bad-weight "BAD_WEIGHT"
   :reason/bad-dimensions "BAD_DIMENSIONS"
   :reason/unknown-ward "UNKNOWN_WARD"
   :reason/unknown-new-address "UNKNOWN_NEW_ADDRESS"
   :reason/no-route "NO_ROUTE"
   :reason/too-heavy "TOO_HEAVY"})

(def wire->vehicle
  {"motorbike" :vehicle/motorbike
   "truck" :vehicle/truck})
