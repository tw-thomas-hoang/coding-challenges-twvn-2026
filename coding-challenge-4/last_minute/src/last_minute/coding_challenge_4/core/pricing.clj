(ns last-minute.coding-challenge-4.core.pricing
  "Pure pricing pipeline, three independent roundings, merger-day address mapping,
  and brief-ordered input validation (AC-01 through AC-04, AC-06, AC-10)."
  (:require [clojure.string :as str]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [malli.core :as m])
  (:import [last_minute.coding_challenge_4.core.domain DistanceKm MoneyVnd WeightGrams]))

(set! *warn-on-reflection* true)

(defn volumetric-weight-g
  "Returns ceil(`length-cm` * `width-cm` * `height-cm` / 5) in grams.
  Requires exact positive integer centimetre dimensions. Returns an exact integer;
  multiplication promotes beyond signed long only when needed."
  [{:keys [length-cm width-cm height-cm]}]
  (let [prod (*' length-cm width-cm height-cm)
        whole (quot prod domain/volume-divisor)]
    (if (zero? (rem prod domain/volume-divisor)) whole (inc whole))))

(defn chargeable-weight-g
  "Returns chargeable WeightGrams, or :weight/above-long-range when unrepresentable.
  Requires `weight` to be WeightGrams or that marker and `dimensions` to be :dims/absent
  or a valid DimensionsSchema map. Callers must reject invalid intake first."
  [weight dimensions]
  {:pre [(or (instance? WeightGrams weight) (= :weight/above-long-range weight))]}
  (if (or (= :weight/above-long-range weight) (= :dims/absent dimensions))
    weight
    (let [vol (volumetric-weight-g dimensions)
          act (.g ^WeightGrams weight)]
      (cond
        (> vol Long/MAX_VALUE) :weight/above-long-range
        (> vol act) (domain/weight-grams (long vol))
        :else weight))))

(defn compute-base-fee
  "Returns MoneyVnd base fee for `lane` and `chargeable` using normalized `fees`.
  Charges the first block plus one fee per started extra block.
  Requires a configured `lane` and positive block sizes in grams."
  ^MoneyVnd [fees lane ^WeightGrams chargeable]
  {:pre [(instance? WeightGrams chargeable)]}
  (let [cfg (get-in fees [:lanes lane])
        g (.g chargeable)
        first-g (long (:first-block-g fees))
        extra-g (long (:extra-block-g fees))
        first-fee (long (:first-block cfg))
        per-extra (long (:per-extra-block cfg))]
    (if (<= g first-g)
      (domain/money-vnd first-fee)
      (let [over (- g first-g)
            blocks (quot (+' over (dec extra-g)) extra-g)]
        (domain/money-vnd (+' first-fee (*' blocks per-extra)))))))

(defn compute-fuel-surcharge
  "Returns MoneyVnd surcharge on `base-money` using normalized `fees`, `vehicle`, and
  `fuel-board`. Each full 1,000-VND rise above reference adds :surcharge-percent-per-step
  up to :cap-percent, floored to whole VND. Requires matching fee and board entries."
  ^MoneyVnd [fees vehicle fuel-board ^MoneyVnd base-money]
  {:pre [(instance? MoneyVnd base-money)]}
  (let [fcfg (get-in fees [:fuel vehicle])
        price (long (get fuel-board (:type fcfg)))
        ref-price (long (:reference-price fcfg))]
    (if (<= price ref-price)
      (domain/money-vnd 0)
      (let [steps (quot (- price ref-price) 1000)
            pct (min (long (:cap-percent fees))
                     (*' steps (long (:surcharge-percent-per-step fees))))]
        (domain/money-vnd (quot (*' (.vnd base-money) pct) 100))))))

(defn compute-total
  "Returns MoneyVnd for the sum of `base-money` and `surcharge-money`,
  rounded half up to the nearest 1,000 VND. Both arguments must be MoneyVnd."
  ^MoneyVnd [^MoneyVnd base-money ^MoneyVnd surcharge-money]
  {:pre [(instance? MoneyVnd base-money) (instance? MoneyVnd surcharge-money)]}
  (let [raw (+' (.vnd base-money) (.vnd surcharge-money))]
    (domain/money-vnd (*' 1000 (quot (+' raw 500) 1000)))))

(m/=> compute-total [:=> [:cat domain/MoneyVndSchema domain/MoneyVndSchema] domain/MoneyVndSchema])

(defn determine-lane
  "Returns a lane keyword for resolved `from-addr` and `to-addr` using `regions` and
  `post-merger?`. Within one province, equal districts are :lane/local before merger and
  equal wards are :lane/local after merger. Requires complete `regions` entries."
  [regions post-merger? from-addr to-addr]
  (let [fp (:province from-addr)
        tp (:province to-addr)]
    (if (= fp tp)
      (if post-merger?
        (if (= (:ward from-addr) (:ward to-addr)) :lane/local :lane/same-province)
        (if (= (:district from-addr) (:district to-addr)) :lane/local :lane/same-province))
      (if (= (get regions fp) (get regions tp))
        :lane/same-region
        :lane/cross-region))))

(defn- resolve-post-merger-address [rules raw-addr]
  (let [norm-prov (norm/normalize-name (:province raw-addr))
        dist (:district raw-addr)
        has-dist? (and (some? dist) (not (str/blank? dist)))
        norm-ward (norm/normalize-name (or (:ward raw-addr) ""))]
    (if has-dist?
      (let [norm-dist (norm/normalize-name dist)]
        (if-let [entry (get (:old->new-ward rules) [norm-prov norm-dist norm-ward])]
          {:ok {:province (:new-province entry)
                :ward (:new-ward entry)
                :depot (:old-province entry)}}
          {:error :reason/unknown-ward}))
      (if-let [depot (get (:new-ward->depot rules) [norm-prov norm-ward])]
        {:ok {:province norm-prov
              :ward norm-ward
              :depot depot}}
        {:error :reason/unknown-new-address}))))

(defn- reject [order reason]
  {:status :rejected
   :order-id (:order-id order)
   :reason reason})

(defn hub-name-for-day
  "Returns the normalized province or region hub for `vehicle`, `origin-province`, and
  `pickup-day` using `rules`. When a pre-merger motorbike order slips past merger day,
  maps to its new province (falling back to `origin-province` if unmapped). `post-merger-order?`
  describes the order's era, not `pickup-day`."
  [rules vehicle origin-province post-merger-order? pickup-day]
  (if (= vehicle :vehicle/truck)
    (get (:regions rules) origin-province)
    (if (or post-merger-order?
            (not (temporal/on-or-after? pickup-day (:merger-date rules))))
      origin-province
      (get (:old-prov->new-prov rules) origin-province origin-province))))

(defn daily-capacity-g
  "Returns daily capacity in grams for `vehicle` and `hub-name` on `day` using `rules`
  (latest board on or before `day`, or 0 when absent). Requires a supported `vehicle`
  keyword; any value other than :vehicle/motorbike selects the truck table."
  ^long [rules vehicle hub-name day]
  (let [board (temporal/board-on-or-before (:capacity-index rules) day)
        table (if (= vehicle :vehicle/motorbike) (:motorbike-g board) (:truck-g board))]
    (long (get table hub-name 0))))

(defn- stage-fuel-board [{:keys [rules order] :as ctx}]
  (if-let [fuel-board (temporal/board-on-or-before (:fuel-index rules) (:created-at order))]
    (assoc ctx :fuel-board fuel-board)
    (reject order :reason/no-price-board)))

(defn- stage-provinces [{:keys [rules order] :as ctx}]
  (let [provinces (:provinces rules)
        from-prov (norm/normalize-name (:province (:from order)))
        to-prov (norm/normalize-name (:province (:to order)))]
    (if (and (contains? provinces from-prov)
             (contains? provinces to-prov))
      (assoc ctx :from-prov from-prov :to-prov to-prov)
      (reject order :reason/unknown-province))))

(defn- stage-pre-merger-districts [{:keys [order post-merger?] :as ctx}]
  (if (and (not post-merger?)
           (or (str/blank? (:district (:from order)))
               (str/blank? (:district (:to order)))))
    (reject order :reason/missing-district)
    ctx))

(defn- stage-weight [{:keys [order] :as ctx}]
  (if (nil? (:weight order))
    (reject order :reason/bad-weight)
    ctx))

(defn- stage-dimensions [{:keys [order] :as ctx}]
  (if (= :dims/invalid (:dimensions order))
    (reject order :reason/bad-dimensions)
    ctx))

(defn- stage-resolve-addresses [{:keys [rules order post-merger? from-prov to-prov] :as ctx}]
  (if post-merger?
    (let [from-res (resolve-post-merger-address rules (:from order))
          to-res (resolve-post-merger-address rules (:to order))]
      (cond
        (:error from-res) (reject order (:error from-res))
        (:error to-res) (reject order (:error to-res))
        :else (assoc ctx :from-addr (:ok from-res) :to-addr (:ok to-res))))
    (assoc ctx
           :from-addr {:province from-prov
                       :district (norm/normalize-name (:district (:from order)))
                       :depot from-prov}
           :to-addr {:province to-prov
                     :district (norm/normalize-name (:district (:to order)))
                     :depot to-prov})))

(defn- stage-route
  "Returns `ctx` with :distance (or NO_ROUTE) after roads effective date; invokes
  `route-resolver`, which may mutate its captured cache. Before roads date, sets :distance nil."
  [{:keys [order post-roads? from-addr to-addr route-resolver] :as ctx}]
  (if-not post-roads?
    (assoc ctx :distance nil)
    (if-let [dist-rec (route-resolver (:depot from-addr) (:depot to-addr))]
      (assoc ctx :distance dist-rec)
      (reject order :reason/no-route))))

(defn- stage-price-and-check-order-day-limit
  "Checks order-day TOO_HEAVY eligibility only (actual capacity booking happens later
  in core.dispatch/find-pickup-day) and computes final pricing fields."
  [{:keys [rules order post-merger? post-roads? fuel-board from-addr to-addr distance]}]
  (let [fees (:fees rules)
        created (:created-at order)
        lane (determine-lane (:regions rules) post-merger? from-addr to-addr)
        lane-cfg (get-in fees [:lanes lane])
        ^DistanceKm dist-rec distance
        vehicle (if post-roads?
                  (if (<= (.km dist-rec) (long (:motorbike-max-km rules)))
                    :vehicle/motorbike
                    :vehicle/truck)
                  (:vehicle lane-cfg))
        chargeable (chargeable-weight-g (:weight order) (:dimensions order))
        origin-prov (:province from-addr)
        order-day-hub (hub-name-for-day rules vehicle origin-prov post-merger? created)
        order-day-cap (daily-capacity-g rules vehicle order-day-hub created)]
    (if (or (= :weight/above-long-range chargeable)
            (> (.g ^WeightGrams chargeable) order-day-cap))
      (reject order :reason/too-heavy)
      (let [base (compute-base-fee fees lane chargeable)
            surcharge (compute-fuel-surcharge fees vehicle fuel-board base)
            total (compute-total base surcharge)
            lane-transit (long (:transit-days lane-cfg))
            extra-days (if post-roads?
                         (quot (.km dist-rec) (long (:extra-day-km rules)))
                         0)]
        {:status :quoted
         :order-id (:order-id order)
         :created-at created
         :post-merger? post-merger?
         :origin-province origin-prov
         :lane lane
         :vehicle vehicle
         :chargeable chargeable
         :base base
         :surcharge surcharge
         :total total
         :distance dist-rec
         :lane-transit-days lane-transit
         :extra-days extra-days
         :total-transit-days (+ lane-transit extra-days)
         :fuel-board-date (:effective-from fuel-board)}))))

;; Ordered validation and pricing pipeline matching brief section 2.2 step 5, 2.4, 2.5, and 2.3.
;; Stage context progression (short-circuits on {:status :rejected :order-id :reason}):
;;   init-ctx -> :fuel-board -> :from-prov/:to-prov -> district/weight/dims checks
;;            -> :from-addr/:to-addr -> :distance -> final {:status :quoted ...} map.
(def ^:private evaluation-stages
  [stage-fuel-board
   stage-provinces
   stage-pre-merger-districts
   stage-weight
   stage-dimensions
   stage-resolve-addresses
   stage-route
   stage-price-and-check-order-day-limit])

(defn evaluate-order
  "Returns {:status :rejected :order-id ... :reason ...} or {:status :quoted ...} for
  parsed `order` using `rules` and `route-resolver`. Does not mutate hub or dedup state;
  `route-resolver` may mutate its captured cache without affecting pricing results.
  The 2-arity form uses (:route-resolver rules) or creates a fresh resolver."
  ([rules order]
   (evaluate-order rules order (or (:route-resolver rules)
                                   (routes/make-route-resolver (:adjacency rules)))))
  ([rules order route-resolver]
   (let [created (:created-at order)
         init-ctx {:rules rules
                   :order order
                   :route-resolver route-resolver
                   :post-merger? (temporal/on-or-after? created (:merger-date rules))
                   :post-roads? (temporal/on-or-after? created (:roads-date rules))}]
     ;; A rejected stage returns `reduced` so `reduce` stops at the first brief-ordered rejection.
     (reduce (fn [ctx stage-fn]
               (let [next-ctx (stage-fn ctx)]
                 (if (= :rejected (:status next-ctx))
                   (reduced next-ctx)
                   next-ctx)))
             init-ctx
             evaluation-stages))))
