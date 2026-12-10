(ns delivery.core.temporal
  "Unified effective-dated board lookup and pure date predicates.
   Never reads the system clock; every decision depends only on order :created_at and loaded data."
  (:require [delivery.core.domain :as domain]
            [java-time.api :as jt]
            [malli.core :as m])
  (:import [java.time LocalDate]
           [java.util Arrays]))

(set! *warn-on-reflection* true)

(defn make-board-index
  "Builds a sorted vector + LocalDate[] date index for O(log n) lookup.
   Shared by fuel-prices.json and capacity.json. Boards must already carry
   LocalDate values under :effective_from."
  [boards]
  (let [sorted (vec (sort-by :effective_from boards))
        dates (into-array LocalDate (map :effective_from sorted))]
    {:dates dates :boards sorted}))

(defn board-on-or-before
  "Returns the latest board whose :effective_from LocalDate is <= day,
   or nil if day precedes the earliest board."
  [{:keys [^"[Ljava.time.LocalDate;" dates boards]} ^LocalDate day]
  (let [idx (Arrays/binarySearch dates day)]
    (if (>= idx 0)
      (nth boards idx)
      (let [ins (- (- idx) 1)
            prev (dec ins)]
        (when (>= prev 0)
          (nth boards prev))))))

(defn pre-merger?
  "True when day is strictly before the merger date loaded from mapping.csv."
  [rules ^LocalDate day]
  (.isBefore day ^LocalDate (:merger-date rules)))

(defn post-roads?
  "True when day is on or after the distance-rule effective_from loaded from roads.json."
  [rules ^LocalDate day]
  (not (.isBefore day ^LocalDate (get-in rules [:roads :effective_from]))))

(defn parse-date ^LocalDate [^String date-str]
  (jt/local-date date-str))

(defn plus-days ^LocalDate [^LocalDate d n]
  {:pre [(instance? LocalDate d) (integer? n)]
   :post [(instance? LocalDate %)]}
  (.plusDays d (long n)))

(m/=> parse-date [:=> [:cat :string] domain/date-schema])
(m/=> plus-days [:=> [:cat domain/date-schema :int] domain/date-schema])
(m/=> make-board-index
  [:=> [:cat [:sequential [:map [:effective_from domain/date-schema]]]] :map])
(m/=> board-on-or-before
  [:=> [:cat :map domain/date-schema] [:maybe [:map [:effective_from domain/date-schema]]]])
(m/=> pre-merger? [:=> [:cat [:map [:merger-date domain/date-schema]] domain/date-schema] :boolean])
(m/=> post-roads?
  [:=> [:cat [:map [:roads [:map [:effective_from domain/date-schema]]]] domain/date-schema] :boolean])
