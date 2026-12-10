(ns last-minute.coding-challenge-4.ext.vehicle-fit
  "Pure calculations for the pre-routing two-vehicle gate (motorbike, truck, or flag).

  Owns single-leg vehicle eligibility and flag-reason precedence against a dated
  vehicle-fit board loaded from data/ext/vehicle-fit-boards.json via
  ext.data/vehicle-fit-board-on (see ext.data/load-vehicle-fit-boards for the
  normalized board shape and units). Leaves board selection, ward-level
  :in-ban-zone? lookup, and street routing to callers. Contains no hardcoded
  city names or policy values."
  (:require [last-minute.coding-challenge-4.core.normalize :as norm]))

(set! *warn-on-reflection* true)

(defn hour-min->minutes
  "Returns minutes since midnight as a primitive long for 24-hour `[h m]` (0..23, 0..59).
  Does not validate hour or minute bounds; nil `h` or `m` throws NullPointerException."
  ^long [[h m]]
  (+ (* 60 (long h)) (long m)))

(defn city-ban-config
  "Returns the truck-ban config map for `city` in `board` after normalizing `city`
  via core.normalize/normalize-name, or nil when `city` is nil or absent from
  `:city-truck-bans`."
  [board city]
  (when (some? city)
    (get-in board [:city-truck-bans (norm/normalize-name city)])))

(defn truck-banned?
  "Returns true when `departure-hour-min` (`[h m]`) falls inside any half-open
  `[start end)` ban window (minutes since midnight) for `city` and `truck-class`
  (`:light` or `:heavy`) in `board`, false otherwise.

  Returns false when `city` has no ban config or `truck-class` has no windows.
  Caller must pass a non-nil `[h m]` vector for `departure-hour-min`; nil throws
  NullPointerException before the city lookup runs."
  [board city truck-class departure-hour-min]
  (let [t (hour-min->minutes departure-hour-min)
        windows (get-in (city-ban-config board city) [:windows truck-class])]
    (boolean
     (some (fn [[start-m end-m]]
             (and (>= t (long start-m))
                  (< t (long end-m))))
           windows))))

(defn truck-class-for-weight
  "Returns `:heavy` when `chargeable-weight-g` (grams) is greater than or equal to
  the city's `:heavy-threshold-g` in `board`, else `:light`.

  Falls back to `:light` when `city` is nil or absent from `:city-truck-bans`.
  When a city threshold exists, a nil `chargeable-weight-g` throws NullPointerException."
  [board city chargeable-weight-g]
  (if-let [thresh (:heavy-threshold-g (city-ban-config board city))]
    (if (>= (long chargeable-weight-g) (long thresh))
      :heavy
      :light)
    :light))

;; Parcel rotation is permitted, so sorting both 3-tuples checks fit in any axis-aligned orientation.
(defn- dims-fit?
  [dimensions max-dims-cm]
  (if (or (nil? dimensions) (= :dims/absent dimensions))
    true
    (let [{:keys [length-cm width-cm height-cm]} dimensions
          parcel-sorted (sort [(long length-cm) (long width-cm) (long height-cm)])
          limit-sorted (sort (map long max-dims-cm))]
      (every? true? (map <= parcel-sorted limit-sorted)))))

(defn fits-vehicle-capacity?
  "Returns true when `vehicle-cfg` is `:enabled?` and parcel weight and dimensions fit
  `:max-chargeable-g`, `:max-actual-g` (grams), and `:max-dims-cm` (cm, allowing
  axis-aligned rotation).

  Defaults `:actual-weight-g` to `:chargeable-weight-g` when nil or absent; skips
  dimension checks when `:dimensions` is nil or `:dims/absent`. Ignores road access,
  ban windows, and linehaul distance (evaluated by `decide-vehicle`)."
  [vehicle-cfg {:keys [chargeable-weight-g actual-weight-g dimensions]}]
  (let [cw (long chargeable-weight-g)
        aw (long (or actual-weight-g chargeable-weight-g))]
    (and (boolean (:enabled? vehicle-cfg))
         (<= cw (long (:max-chargeable-g vehicle-cfg)))
         (<= aw (long (:max-actual-g vehicle-cfg)))
         (dims-fit? dimensions (:max-dims-cm vehicle-cfg)))))

;; Missing :linehaul-km defaults to 0; nil :departure-hour-min skips ban-window enforcement.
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
  "Evaluates `parcel` against dated vehicle-fit `board` in `:tier-order` and returns
  a discriminated decision map:
  - {:decision :assign :vehicle vehicle-kw :reason reason-kw} for the first eligible
    vehicle in `:tier-order` (`:reason` is `:fits-motorbike`, `:fits-truck`, or `:fits-vehicle`)
  - {:decision :flag :reason reason-kw} when no single-leg vehicle qualifies, checking
    reasons in order: `:exceeds-max-fleet-capacity`, `:alley-beyond-motorbike-range`,
    `:alley-exceeds-motorbike-cap`, `:truck-ban-active`, `:no-eligible-vehicle`

  `parcel` keys:
  - `:city`                string or nil
  - `:chargeable-weight-g` long, grams (required)
  - `:actual-weight-g`     long, grams (optional; defaults to `:chargeable-weight-g`)
  - `:dimensions`          nil, `:dims/absent`, or {:length-cm :width-cm :height-cm} in cm
  - `:road-access`         `:main` or `:alley`
  - `:departure-hour-min`  `[h m]` or nil (nil disables ban-window checks)
  - `:in-ban-zone?`        boolean
  - `:linehaul-km`         long, km (optional; defaults to 0)

  Non-goal: does not validate non-negative weights or distances; callers validate
  upstream before invoking the gate."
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
