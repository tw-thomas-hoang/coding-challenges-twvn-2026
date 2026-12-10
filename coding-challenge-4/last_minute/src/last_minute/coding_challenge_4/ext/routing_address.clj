(ns last-minute.coding-challenge-4.ext.routing-address
  "Honest ward-level address-to-point bridge for the routing extension.
  The challenge brief stops at ward granularity and no address-nlp parser exists in src/.
  This module reuses core.normalize/normalize-name and maps normalized [province ward]
  pairs to ward centroids or deterministic seeded points inside each ward bounding box.
  Every response carries explicit limitations stating what ward-level lookup cannot know."
  (:require [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.util Random]))

(set! *warn-on-reflection* true)

(def ward-level-limitations
  "Facts that a ward centroid or seeded ward point cannot know without street-level geocoding."
  [:no-house-number-or-street-side
   :no-alley-width-or-ngo-entry
   :no-exact-ban-boundary-side])

(def default-hanoi-wards
  "Central Hanoi ward centroids and inner bounding boxes [min-lat max-lat min-lon max-lon]
  inside the central Hanoi OSM extract (21.006..21.039, 105.821..105.859).
  Includes the Hanoi wards from data/mapping.csv (Hoàn Kiếm, Hàng Bạc, Hàng Đào) plus
  neighboring inner wards for hub-day simulation."
  {["hà nội" "hoàn kiếm"]  {:lat 21.0265 :lon 105.8485 :bbox [21.024 21.033 105.847 105.857] :in-ban-zone? true}
   ["hà nội" "hàng bạc"]   {:lat 21.0338 :lon 105.8528 :bbox [21.032 21.035 105.850 105.855] :in-ban-zone? true}
   ["hà nội" "hàng đào"]   {:lat 21.0334 :lon 105.8501 :bbox [21.032 21.035 105.848 105.852] :in-ban-zone? true}
   ["hà nội" "cửa nam"]    {:lat 21.0268 :lon 105.8432 :bbox [21.024 21.029 105.840 105.846] :in-ban-zone? true}
   ["hà nội" "tràng tiền"] {:lat 21.0245 :lon 105.8560 :bbox [21.022 21.027 105.853 105.858] :in-ban-zone? false}
   ["hà nội" "điện biên"]  {:lat 21.0320 :lon 105.8385 :bbox [21.029 21.035 105.835 105.842] :in-ban-zone? true}
   ["hà nội" "cát linh"]   {:lat 21.0275 :lon 105.8290 :bbox [21.025 21.030 105.825 105.832] :in-ban-zone? false}
   ["hà nội" "kim mã"]     {:lat 21.0315 :lon 105.8240 :bbox [21.029 21.034 105.822 105.828] :in-ban-zone? false}
   ["hà nội" "ô chợ dừa"]  {:lat 21.0185 :lon 105.8280 :bbox [21.015 21.022 105.824 105.832] :in-ban-zone? false}
   ["hà nội" "bạch mai"]   {:lat 21.0085 :lon 105.8510 :bbox [21.006 21.012 105.848 105.855] :in-ban-zone? false}
   ["hà nội" "láng hạ"]    {:lat 21.0135 :lon 105.8235 :bbox [21.010 21.017 105.821 105.827] :in-ban-zone? false}
   ["hà nội" "ngọc khánh"] {:lat 21.0285 :lon 105.8225 :bbox [21.026 21.032 105.821 105.825] :in-ban-zone? false}})

(defn- normalize-ward-key [{:keys [province ward]}]
  [(norm/normalize-name province) (norm/normalize-name ward)])

(defn ward->point
  "Maps {:province :ward} to its ward centroid in `ward-table` using core.normalize.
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
  "Maps {:province :ward} and a deterministic `seed-key` (e.g. order-id) to a reproducible
  point inside the ward's bounding box. Useful for hub-day simulation without inventing
  street-level geocoding accuracy."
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
