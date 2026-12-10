(ns last-minute.coding-challenge-4.ext.routing-address
  "Honest ward-level address-to-point bridge for the routing extension.
  Reuses core.normalize/normalize-name and maps normalized [city ward] pairs against
  the ward table loaded from data/ext/wards.csv. Contains no hardcoded city or ward data."
  (:require [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.util Random]))

(set! *warn-on-reflection* true)

(def ward-level-limitations
  "Facts that a ward centroid or seeded ward point cannot know without street-level geocoding."
  [:no-house-number-or-street-side
   :no-alley-width-or-ngo-entry
   :no-exact-ban-boundary-side])

(defn- normalize-ward-key [{:keys [province city ward]}]
  [(norm/normalize-name (or province city)) (norm/normalize-name ward)])

(defn wards-for-city
  "Returns a vector of [norm-city norm-ward] keys belonging to normalized `city`."
  [ward-table city]
  (let [nc (norm/normalize-name city)]
    (->> (keys ward-table)
         (filter #(= nc (first %)))
         sort
         vec)))

(defn ward->point
  "Maps {:province (or :city) :ward} to its ward centroid in `ward-table` using core.normalize.
  Returns {:status :ok :lat :lon :ward-key :in-ban-zone? :precision :ward-centroid
  :limitations [...]} or {:status :unknown-ward :ward-key ...}."
  [ward-table addr]
  (let [k (normalize-ward-key addr)]
    (if-let [{:keys [lat lon in-ban-zone?]} (get ward-table k)]
      {:status :ok
       :ward-key k
       :lat (double lat)
       :lon (double lon)
       :in-ban-zone? (boolean in-ban-zone?)
       :precision :ward-centroid
       :limitations ward-level-limitations}
      {:status :unknown-ward
       :ward-key k})))

(defn ward->seeded-point
  "Maps {:province (or :city) :ward} and a deterministic `seed-key` to a reproducible
  point inside the ward's bounding box."
  [ward-table addr seed-key]
  (let [k (normalize-ward-key addr)]
    (if-let [{:keys [bbox in-ban-zone?]} (get ward-table k)]
      (let [[min-lat max-lat min-lon max-lon] bbox
            rng (Random. (long (hash [k seed-key])))
            lat (+ (double min-lat) (* (.nextDouble rng) (- (double max-lat) (double min-lat))))
            lon (+ (double min-lon) (* (.nextDouble rng) (- (double max-lon) (double min-lon))))]
        {:status :ok
         :ward-key k
         :lat lat
         :lon lon
         :in-ban-zone? (boolean in-ban-zone?)
         :precision :seeded-ward-point
         :limitations ward-level-limitations})
      {:status :unknown-ward
       :ward-key k})))
