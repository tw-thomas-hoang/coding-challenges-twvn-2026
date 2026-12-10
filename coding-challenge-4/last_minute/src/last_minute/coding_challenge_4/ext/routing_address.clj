(ns last-minute.coding-challenge-4.ext.routing-address
  "Pure ward-level address-to-coordinate bridge for the routing extension.

  Owns lookup and deterministic bounding-box sampling against a pre-loaded
  `ward-table` (`{[norm-city norm-ward] {:lat :lon :bbox :in-ban-zone? ...}}`,
  loaded from data/ext/wards.csv via ext.data/load-wards-csv), normalizing city
  and ward names through core.normalize/normalize-name. Leaves dataset loading
  and street-level geocoding (house numbers, alley widths, exact ban boundaries)
  to callers. Contains no hardcoded city or ward data.

  Point result shape returned by `ward->point` and `ward->seeded-point`:
  - {:status :ok :ward-key [norm-city norm-ward] :lat double :lon double
     :in-ban-zone? boolean :precision (:ward-centroid | :seeded-ward-point)
     :limitations ward-level-limitations} (WGS84 decimal degrees)
  - {:status :unknown-ward :ward-key [norm-city norm-ward]} when not found"
  (:require [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.util Random]))

(set! *warn-on-reflection* true)

(def ward-level-limitations
  "Keyword markers attached to every `:ok` point result to record street-level facts
  that a ward centroid or bounding-box sample cannot determine."
  [:no-house-number-or-street-side
   :no-alley-width-or-ngo-entry
   :no-exact-ban-boundary-side])

(defn- normalize-ward-key [{:keys [province city ward]}]
  [(norm/normalize-name (or province city)) (norm/normalize-name ward)])

(defn wards-for-city
  "Returns a sorted vector of `[norm-city norm-ward]` keys in `ward-table` matching
  `city` after core.normalize/normalize-name. Returns `[]` when `city` is nil or
  has no rows in `ward-table`."
  [ward-table city]
  (let [nc (norm/normalize-name city)]
    (->> (keys ward-table)
         (filter #(= nc (first %)))
         sort
         vec)))

(defn ward->point
  "Resolves `addr` (`{:province ... :ward ...}` or `{:city ... :ward ...}`, preferring
  `:province` when both are non-nil) to its ward centroid in `ward-table`.

  Returns the `:ok` point map with `:precision :ward-centroid` (shape documented in
  the namespace docstring), or `{:status :unknown-ward :ward-key [norm-city norm-ward]}`
  when `addr` is nil, missing keys, or absent from `ward-table`."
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
  "Resolves `addr` (`{:province ... :ward ...}` or `{:city ... :ward ...}`) and
  `seed-key` to a reproducible point sampled uniformly inside the ward's `:bbox`
  (`[min-lat max-lat min-lon max-lon]`, WGS84 decimal degrees) in `ward-table`.

  Returns the `:ok` point map with `:precision :seeded-ward-point`, or
  `{:status :unknown-ward :ward-key [norm-city norm-ward]}` when absent. Uses a
  per-call `java.util.Random` seeded with `(long (hash [ward-key seed-key]))`, so
  results are deterministic on the same JVM for identical inputs. Bounding-box
  sampling does not guarantee a point lies on a road or inside an irregular ward
  polygon; callers rely on the router's snap guard."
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
