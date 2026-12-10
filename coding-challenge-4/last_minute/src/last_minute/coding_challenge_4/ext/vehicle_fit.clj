(ns last-minute.coding-challenge-4.ext.vehicle-fit
  "Data-driven two-vehicle gate (motorbike or truck, or flag) evaluated before street
  routing. Consumes a dated vehicle-fit board loaded from data/ext/vehicle-fit-boards.json
  via core.temporal/board-on-or-before. Contains no hardcoded city names or policy values."
  (:require [last-minute.coding-challenge-4.core.normalize :as norm]))

(set! *warn-on-reflection* true)

(defn hour-min->minutes
  "Converts [hour minute] (0..23, 0..59) to minutes since midnight."
  ^long [[h m]]
  (+ (* 60 (long h)) (long m)))

(defn city-ban-config
  "Returns the truck-ban config for normalized `city` in `board`, or nil if absent."
  [board city]
  (when (some? city)
    (get-in board [:city-truck-bans (norm/normalize-name city)])))

(defn truck-banned?
  "Returns true when `departure-hour-min` falls inside any half-open [start end) ban window
  for `city` and `truck-class` (:light or :heavy) in `board`."
  [board city truck-class departure-hour-min]
  (let [t (hour-min->minutes departure-hour-min)
        windows (get-in (city-ban-config board city) [:windows truck-class])]
    (boolean
     (some (fn [[start-m end-m]]
             (and (>= t (long start-m))
                  (< t (long end-m))))
           windows))))

(defn truck-class-for-weight
  "Returns :heavy when `chargeable-weight-g` meets or exceeds the city's heavy threshold
  in `board`, else :light."
  [board city chargeable-weight-g]
  (if-let [thresh (:heavy-threshold-g (city-ban-config board city))]
    (if (>= (long chargeable-weight-g) (long thresh))
      :heavy
      :light)
    :light))

(defn- dims-fit?
  [dimensions max-dims-cm]
  (if (or (nil? dimensions) (= :dims/absent dimensions))
    true
    (let [{:keys [length-cm width-cm height-cm]} dimensions
          parcel-sorted (sort [(long length-cm) (long width-cm) (long height-cm)])
          limit-sorted (sort (map long max-dims-cm))]
      (every? true? (map <= parcel-sorted limit-sorted)))))

(defn fits-vehicle-capacity?
  "Returns true when weight and dimensions fit `vehicle-cfg` (ignoring road access, ban
  windows, and linehaul distance)."
  [vehicle-cfg {:keys [chargeable-weight-g actual-weight-g dimensions]}]
  (let [cw (long chargeable-weight-g)
        aw (long (or actual-weight-g chargeable-weight-g))]
    (and (boolean (:enabled? vehicle-cfg))
         (<= cw (long (:max-chargeable-g vehicle-cfg)))
         (<= aw (long (:max-actual-g vehicle-cfg)))
         (dims-fit? dimensions (:max-dims-cm vehicle-cfg)))))

(defn- fits-single-leg?
  [board vehicle-cfg parcel]
  (let [{:keys [city road-access departure-hour-min in-ban-zone? linehaul-km chargeable-weight-g]} parcel
        lh (long (or linehaul-km 0))
        alley? (= :alley road-access)
        banned? (and (boolean in-ban-zone?)
                     (not (:ban-exempt? vehicle-cfg))
                     (some? departure-hour-min)
                     (truck-banned? board
                                    city
                                    (truck-class-for-weight board city chargeable-weight-g)
                                    departure-hour-min))]
    (and (fits-vehicle-capacity? vehicle-cfg parcel)
         (<= lh (long (:max-linehaul-km vehicle-cfg)))
         (or (not alley?) (boolean (:allowed-in-alley? vehicle-cfg)))
         (not banned?))))

(defn- assign-reason [vehicle-kw]
  (case vehicle-kw
    :vehicle/motorbike :fits-motorbike
    :vehicle/truck :fits-truck
    :fits-vehicle))

(defn decide-vehicle
  "Evaluates `parcel` against a dated `board` loaded from data/ext/vehicle-fit-boards.json
  and returns a discriminated decision map:
  - {:decision :assign :vehicle :vehicle/motorbike|:vehicle/truck :reason <kw>}
  - {:decision :flag   :reason <kw>}

  Input keys: :city, :chargeable-weight-g, :actual-weight-g (optional), :dimensions
  (:dims/absent or {:length-cm :width-cm :height-cm}), :road-access (:main or :alley),
  :departure-hour-min ([h m] or nil), :in-ban-zone? (boolean), :linehaul-km (long)."
  [board parcel]
  (let [vehicles (:vehicles board)
        tier-order (:tier-order board)
        direct-match (first
                      (keep (fn [v-kw]
                              (let [cfg (get vehicles v-kw)]
                                (when (and cfg (fits-single-leg? board cfg parcel))
                                  v-kw)))
                            tier-order))]
    (if direct-match
      {:decision :assign
       :vehicle direct-match
       :reason (assign-reason direct-match)}
      (let [bike-cfg (:vehicle/motorbike vehicles)
            truck-cfg (:vehicle/truck vehicles)
            bike-cap? (and bike-cfg (fits-vehicle-capacity? bike-cfg parcel))
            truck-cap? (and truck-cfg (fits-vehicle-capacity? truck-cfg parcel))
            alley? (= :alley (:road-access parcel))
            city (:city parcel)
            banned? (and (boolean (:in-ban-zone? parcel))
                         (some? (:departure-hour-min parcel))
                         (truck-banned? board
                                        city
                                        (truck-class-for-weight board city (:chargeable-weight-g parcel))
                                        (:departure-hour-min parcel)))]
        (cond
          (not truck-cap?)
          {:decision :flag
           :reason :exceeds-max-fleet-capacity}

          (and alley? bike-cap?)
          {:decision :flag
           :reason :alley-beyond-motorbike-range}

          alley?
          {:decision :flag
           :reason :alley-exceeds-motorbike-cap}

          banned?
          {:decision :flag
           :reason :truck-ban-active}

          :else
          {:decision :flag
           :reason :no-eligible-vehicle})))))
