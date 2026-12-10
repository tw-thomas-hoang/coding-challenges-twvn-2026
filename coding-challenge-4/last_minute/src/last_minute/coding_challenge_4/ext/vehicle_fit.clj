(ns last-minute.coding-challenge-4.ext.vehicle-fit
  "Data-driven vehicle-fit gate evaluated before street routing.
  Encodes carrier weight/dimension limits and Hanoi Decision 01/2026/QĐ-UBND truck-ban
  windows in an EDN policy table. Every threshold in `default-policy` is a delegated
  default from docs/extensions/vehicle-fit.md and geography.md pending owner confirmation."
  (:require [clojure.edn :as edn]))

(set! *warn-on-reflection* true)

(def default-policy
  "Delegated default vehicle-fit EDN table for the minimal two-vehicle demo (motorbike and
  truck) using carrier and legal figures from vehicle-fit.md and geography.md."
  {:tier-order [:vehicle/motorbike :vehicle/truck]
   :vehicles
   {:vehicle/motorbike
    {:enabled? true
     :max-chargeable-g 20000
     :max-actual-g 20000
     :max-dims-cm [50 40 50]
     :max-linehaul-km 25
     :allowed-in-alley? true
     :ban-exempt? true}
    :vehicle/truck
    {:enabled? true
     :max-chargeable-g 5000000
     :max-actual-g 5000000
     :max-dims-cm [400 200 200]
     :max-linehaul-km 10000
     :allowed-in-alley? false
     :ban-exempt? false}}
   :truck-ban
   {:heavy-threshold-g 2000000
    :windows
    {:light [[360 540] [960 1170]]   ;; 06:00-09:00 and 16:00-19:30 (Hanoi Decision 01/2026)
     :heavy [[360 1260]]}}})         ;; 06:00-21:00 (Hanoi Decision 01/2026)

(defn load-policy-edn
  "Parses a vehicle-fit EDN policy string using `clojure.edn/read-string` and validates
  required top-level keys (:tier-order, :vehicles, :truck-ban)."
  [edn-str]
  (let [p (edn/read-string edn-str)]
    (when-not (and (map? p)
                   (vector? (:tier-order p))
                   (map? (:vehicles p))
                   (map? (:truck-ban p)))
      (throw (ex-info "Invalid vehicle-fit EDN policy: requires :tier-order, :vehicles, :truck-ban"
                      {:keys (when (map? p) (keys p))})))
    p))

(defn hour-min->minutes
  "Converts [hour minute] (0..23, 0..59) to minutes since midnight."
  ^long [[h m]]
  (+ (* 60 (long h)) (long m)))

(defn truck-banned?
  "Returns true when `departure-hour-min` falls inside any half-open [start end) ban window
  for `truck-class` (:light or :heavy) in `policy`."
  [policy truck-class departure-hour-min]
  (let [t (hour-min->minutes departure-hour-min)
        windows (get-in policy [:truck-ban :windows truck-class])]
    (boolean
     (some (fn [[start-m end-m]]
             (and (>= t (long start-m))
                  (< t (long end-m))))
           windows))))

(defn truck-class-for-weight
  "Returns :heavy when `chargeable-weight-g` meets or exceeds the policy heavy threshold,
  else :light."
  [policy chargeable-weight-g]
  (let [thresh (long (get-in policy [:truck-ban :heavy-threshold-g] 2000000))]
    (if (>= (long chargeable-weight-g) thresh)
      :heavy
      :light)))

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
  [policy vehicle-cfg parcel]
  (let [{:keys [road-access departure-hour-min in-ban-zone? linehaul-km chargeable-weight-g]} parcel
        lh (long (or linehaul-km 0))
        alley? (= :alley road-access)
        banned? (and (boolean in-ban-zone?)
                     (not (:ban-exempt? vehicle-cfg))
                     (some? departure-hour-min)
                     (truck-banned? policy
                                    (truck-class-for-weight policy chargeable-weight-g)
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
  "Evaluates `parcel` against `policy` EDN table and returns a discriminated decision map:
  - {:decision :assign :vehicle :vehicle/motorbike|:vehicle/truck :reason <kw>}
  - {:decision :flag   :reason <kw>}

  No split-leg routing lives here; two-leg split policy is owned separately.
  Input keys: :chargeable-weight-g, :actual-weight-g (optional), :dimensions (:dims/absent
  or {:length-cm :width-cm :height-cm}), :road-access (:main or :alley),
  :departure-hour-min ([h m] or nil), :in-ban-zone? (boolean), :linehaul-km (long)."
  [policy parcel]
  (let [vehicles (:vehicles policy)
        tier-order (:tier-order policy)
        direct-match (first
                      (keep (fn [v-kw]
                              (let [cfg (get vehicles v-kw)]
                                (when (and cfg (fits-single-leg? policy cfg parcel))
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
            banned? (and (boolean (:in-ban-zone? parcel))
                         (some? (:departure-hour-min parcel))
                         (truck-banned? policy
                                        (truck-class-for-weight policy (:chargeable-weight-g parcel))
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
