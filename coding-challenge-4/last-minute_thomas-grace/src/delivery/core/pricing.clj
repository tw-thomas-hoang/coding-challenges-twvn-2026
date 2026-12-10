(ns delivery.core.pricing
  "Pure quote evaluation. Parsed input advances through ordered stages; the first
   business rejection is a returned value. Internal enums use qualified keywords."
  (:require [clojure.string :as str]
            [delivery.core.domain :as domain]
            [delivery.core.routes :as routes]
            [delivery.core.temporal :as temporal]
            [malli.core :as m])
  (:import [java.util HashMap]))

(set! *warn-on-reflection* true)

(defn rejected-quote [order-id reason dup?]
  {:order_id order-id :status "rejected" :lane nil :chargeable_g nil
   :base nil :surcharge nil :total nil :distance_km nil :pickup_date nil
   :promised_date nil :duplicate (boolean dup?) :reason (domain/reason-name reason)})

(defn volumetric-weight-g
  "Rounds a parsed centimetre volume up to whole grams."
  [{:keys [length width height]}]
  {:pre [(pos-int? length) (pos-int? width) (pos-int? height)]
   :post [(domain/weight? %)]}
  (domain/weight-grams (quot (+ (* (long length) (long width) (long height)) 4) 5)))

(defn chargeable-weight-g [weight vol]
  {:pre [(domain/weight? weight) (domain/weight? vol)]
   :post [(domain/weight? %)]}
  (if (>= (long (:grams weight)) (long (:grams vol))) weight vol))

(defn determine-lane
  "Compares normalized districts before the merger, mapped wards afterwards."
  [regions from to locality-key]
  (cond
    (= (:province from) (:province to))
    (if (= (get from locality-key) (get to locality-key)) :lane/local :lane/same-province)
    (= (get regions (:province from)) (get regions (:province to))) :lane/same-region
    :else :lane/cross-region))

(defmulti choose-vehicle
  "Dispatches by the order's distance-rule era, never by pickup day."
  (fn [_rules _lane _distance post-roads?]
    (if post-roads? :era/post-roads :era/pre-roads)))

(defmethod choose-vehicle :era/pre-roads [rules lane _distance _post-roads?]
  (:vehicle (get-in rules [:fees :lanes lane])))

(defmethod choose-vehicle :era/post-roads [rules _lane distance _post-roads?]
  (if (<= (long (:km distance)) (long (:km (get-in rules [:roads :motorbike_max_km]))))
    :vehicle/motorbike
    :vehicle/truck))

(defn extra-transit-days [rules distance post-roads?]
  (if post-roads?
    (quot (long (:km distance)) (long (:km (get-in rules [:roads :extra_day_km]))))
    0))

(defn compute-base-fee [fees lane weight]
  {:pre [(domain/weight? weight)]
   :post [(domain/money? %)]}
  (let [cfg (get (:lanes fees) lane)
        first-g (long (:grams (:first_block_g fees)))
        extra-g (long (:grams (:extra_block_g fees)))
        over (max 0 (- (long (:grams weight)) first-g))
        blocks (quot (+ over (dec extra-g)) extra-g)]
    (domain/money-vnd (+ (long (:vnd (:first_block cfg)))
                         (* blocks (long (:vnd (:per_extra_block cfg))))))))

(defn compute-fuel-surcharge
  "Returns exact money values and the breakdown used by the optional trace."
  [fees board vehicle base]
  {:pre [(domain/money? base)]
   :post [(domain/money? (:surcharge %))]}
  (let [cfg (get (:fuel fees) vehicle)
        fuel (:type cfg)
        price (get board fuel)
        reference (:ref cfg)
        steps (max 0 (quot (- (long (:vnd price)) (long (:vnd reference))) 1000))
        pct (min (long (:cap_percent fees))
                 (* steps (long (:surcharge_percent_per_step fees))))]
    {:fuel_type fuel :fuel_price price :fuel_ref reference :fuel_steps steps
     :surcharge_pct pct
     :surcharge (domain/money-vnd (quot (* (long (:vnd base)) pct) 100))}))

(defn compute-total [base surcharge]
  {:pre [(domain/money? base) (domain/money? surcharge)]
   :post [(domain/money? %) (zero? (rem (long (:vnd %)) 1000))]}
  (domain/money-vnd (* (quot (+ (long (:vnd base)) (long (:vnd surcharge)) 500) 1000) 1000)))

(defn resolve-post-merger-address [rules side addr province]
  (let [old-format? (not (str/blank? (:district-raw addr)))
        key (if old-format? [province (:district addr) (:ward addr)] [province (:ward addr)])
        table (if old-format? (:old->new rules) (:new->info rules))]
    (if-let [info (.get ^HashMap table key)]
      {:ok info}
      {:err (if old-format? :reason/unknown-ward :reason/unknown-new-address)
       :check (if old-format? "post_merger_old_ward_mapping" "post_merger_new_ward_mapping")
       :detail (cond-> {:side side :province province :ward (:ward addr)}
                 old-format? (assoc :district (:district addr)))})))

(defn- reject
  [{:keys [order trace? fuel-board chargeable] :as _ctx} reason check detail extra]
  (let [id (:order-id order)
        result {:kind :result/rejected :order-id id :quote (rejected-quote id reason false)}]
    (if-not trace?
      result
      (assoc result :trace
             (merge
              (cond-> {:order_id id :created_at (get-in order [:raw :created_at])
                       :status "rejected" :duplicate false :duplicate_of_line nil
                       :reason (domain/reason-name reason) :fired_check check
                       :fuel_board_date (some-> fuel-board :effective_from str) :detail detail}
                chargeable (assoc :chargeable_g (:grams chargeable)))
              extra)))))

(defn- check-board [{:keys [rules order] :as ctx}]
  (if-let [board (temporal/board-on-or-before (:fuel-boards rules) (:created-at order))]
    (assoc ctx :fuel-board board)
    (reject ctx :reason/no-price-board "fuel_board_lookup"
            (when (:trace? ctx) {:created_at (get-in order [:raw :created_at])}) nil)))

(defn- check-provinces [{:keys [rules order] :as ctx}]
  (let [from (get-in order [:from :province]) to (get-in order [:to :province])]
    (if (and (contains? (:provinces rules) from) (contains? (:provinces rules) to))
      ctx
      (reject ctx :reason/unknown-province "province_membership"
              (when (:trace? ctx) {:from_province from :to_province to}) nil))))

(defn- check-districts [{:keys [order pre-merger?] :as ctx}]
  (let [from (get-in order [:from :district-raw]) to (get-in order [:to :district-raw])]
    (if (and pre-merger? (or (str/blank? from) (str/blank? to)))
      (reject ctx :reason/missing-district "pre_merger_district_required"
              (when (:trace? ctx) {:from_district from :to_district to}) nil)
      ctx)))

(defn- check-weight [{:keys [order] :as ctx}]
  (if (:weight order)
    ctx
    (reject ctx :reason/bad-weight "weight_pos_whole"
            (when (:trace? ctx) {:weight_g (get-in order [:raw :weight_g])}) nil)))

(defn- check-dimensions [{:keys [order] :as ctx}]
  (if (= :dims/invalid (:dims order))
    (reject ctx :reason/bad-dimensions "dimensions_pos_whole"
            (when (:trace? ctx)
              {:length_cm (get-in order [:raw :length_cm])
               :width_cm (get-in order [:raw :width_cm])
               :height_cm (get-in order [:raw :height_cm])}) nil)
    (let [vol (if-let [dims (:dims order)] (volumetric-weight-g dims) domain/zero-weight)]
      (assoc ctx :volumetric vol :chargeable (chargeable-weight-g (:weight order) vol)))))

(defmulti ^:private resolve-addresses
  (fn [ctx] (if (:pre-merger? ctx) :era/pre-merger :era/post-merger)))

(defmethod resolve-addresses :era/pre-merger [ctx] ctx)

(defn- resolve-destination [{:keys [rules order] :as ctx} from]
  (let [to (:to order)
        result (resolve-post-merger-address rules "to" to (:province to))]
    (if (:err result)
      (reject ctx (:err result) (:check result) (when (:trace? ctx) (:detail result)) nil)
      (assoc ctx :mapped {:from from :to (:ok result)}))))

(defmethod resolve-addresses :era/post-merger [{:keys [rules order] :as ctx}]
  (let [from (:from order)
        result (resolve-post-merger-address rules "from" from (:province from))]
    (if (:err result)
      (reject ctx (:err result) (:check result) (when (:trace? ctx) (:detail result)) nil)
      (resolve-destination ctx (:ok result)))))

(defn- route-order [{:keys [rules mapped post-roads?] :as ctx}]
  (if-not post-roads?
    ctx
    (let [from (get-in mapped [:from :depot]) to (get-in mapped [:to :depot])]
      (if-let [route (routes/shortest-route (:roads rules) from to)]
        (assoc ctx :route route)
        (reject ctx :reason/no-route "depot_shortest_path"
                (when (:trace? ctx) {:from_depot from :to_depot to})
                (when (:trace? ctx) {:depots {:from from :to to}}))))))

(defn- price-order [{:keys [rules order mapped pre-merger? post-roads? chargeable
                            fuel-board route] :as ctx}]
  (let [from (if pre-merger? (:from order) (:from mapped))
        to (if pre-merger? (:to order) (:to mapped))
        lane (determine-lane (:regions rules) from to (if pre-merger? :district :ward))
        distance (first route)
        vehicle (choose-vehicle rules lane distance post-roads?)
        base (compute-base-fee (:fees rules) lane chargeable)
        fuel (compute-fuel-surcharge (:fees rules) fuel-board vehicle base)
        origin (:province from)
        merged (or (.get ^HashMap (:old-prov->new-prov rules) origin) origin)
        region (get (:regions rules) origin)
        hub (domain/hub-key vehicle (if (= vehicle :vehicle/truck) region origin))
        merged-hub (if (or (= vehicle :vehicle/truck) (= origin merged))
                     hub (domain/hub-key vehicle merged))
        transit (long (get-in rules [:fees :lanes lane :transit_days]))
        extra (extra-transit-days rules distance post-roads?)]
    (assoc ctx :fuel fuel :extra-days extra :lane-transit transit
           :priced {:kind :result/priced :order-id (:order-id order)
                    :created-at (:created-at order) :lane lane :vehicle vehicle
                    :chargeable-g chargeable :base base :surcharge (:surcharge fuel)
                    :total (compute-total base (:surcharge fuel)) :distance-km distance
                    :origin-prov-on-order origin :origin-prov-post-merger merged
                    :origin-region region :order-hub hub :post-merger-hub merged-hub
                    :total-transit-days (+ transit extra)})))

(defn- route-trace [{:keys [mapped route]}]
  {:depots (when mapped {:from (get-in mapped [:from :depot]) :to (get-in mapped [:to :depot])})
   :shortest_path (second route) :distance_km (:km (first route))})

(defn- check-capacity [{:keys [rules order priced chargeable] :as ctx}]
  (let [board (temporal/board-on-or-before (:cap-boards rules) (:created-at order))
        hub (:order-hub priced)
        slot (if (= :vehicle/motorbike (:vehicle hub)) :motorbike :truck)
        cap (get-in board [slot (:hub-name hub)])]
    (if (<= (long (:grams chargeable)) (long (:grams cap)))
      (assoc ctx :capacity-board board)
      (reject ctx :reason/too-heavy "origin_hub_daily_capacity"
              (when (:trace? ctx)
                {:chargeable_g (:grams chargeable) :cap_g (:grams cap)
                 :hub [(domain/vehicle-name (:vehicle hub)) (:hub-name hub)]})
              (when (:trace? ctx)
                (merge (route-trace ctx)
                       {:order_capacity_board_date (str (:effective_from board))
                        :lane (domain/lane-name (:lane priced))
                        :vehicle (domain/vehicle-name (:vehicle priced))
                        :hub [(domain/vehicle-name (:vehicle hub)) (:hub-name hub)]}))))))

(defn- priced-result [{:keys [order priced trace? pre-merger? post-roads? fuel-board
                             capacity-board fuel volumetric lane-transit extra-days] :as ctx}]
  (if-not trace?
    priced
    (let [hub (:order-hub priced)]
      (assoc priced :trace-base
             (merge
              {:order_id (:order-id order) :created_at (get-in order [:raw :created_at])
               :status "quoted" :duplicate false :duplicate_of_line nil
               :pre_merger pre-merger? :post_roads post-roads?
               :fuel_board_date (str (:effective_from fuel-board))
               :order_capacity_board_date (str (:effective_from capacity-board))
               :lane (domain/lane-name (:lane priced))
               :vehicle (domain/vehicle-name (:vehicle priced))
               :weight_g (:grams (:weight order)) :volumetric_g (:grams volumetric)
               :chargeable_g (:grams (:chargeable-g priced)) :base (:vnd (:base priced))
               :fuel_type (domain/fuel-name (:fuel_type fuel))
               :fuel_price (:vnd (:fuel_price fuel)) :fuel_ref (:vnd (:fuel_ref fuel))
               :fuel_steps (:fuel_steps fuel) :surcharge_pct (:surcharge_pct fuel)
               :surcharge (:vnd (:surcharge priced)) :total (:vnd (:total priced))
               :order_hub [(domain/vehicle-name (:vehicle hub)) (:hub-name hub)]
               :lane_transit_days lane-transit :extra_days extra-days
               :reason nil :fired_check nil}
              (route-trace ctx))))))

(defn- railway-pipe [context steps]
  (reduce (fn [ctx step]
            (let [next-ctx (step ctx)]
              (if (= :result/rejected (:kind next-ctx)) (reduced next-ctx) next-ctx)))
          context steps))

(def ^:private evaluation-steps
  [#'check-board #'check-provinces #'check-districts #'check-weight #'check-dimensions
   #'resolve-addresses #'route-order #'price-order #'check-capacity #'priced-result])

(defn evaluate-order
  "Runs first-failure stages in contract order. Invalid measurements remain parsed
   failure values until their stage; optional traces preserve the original input."
  ([rules order] (evaluate-order rules order false))
  ([rules order trace?]
   {:pre [(instance? java.time.LocalDate (:created-at order))]
    :post [(#{:result/priced :result/rejected} (:kind %))]}
   (railway-pipe {:rules rules :order order :trace? trace?
                  :pre-merger? (temporal/pre-merger? rules (:created-at order))
                  :post-roads? (temporal/post-roads? rules (:created-at order))}
                 evaluation-steps)))

(m/=> rejected-quote [:=> [:cat :string domain/reason-schema :boolean] :map])
(m/=> volumetric-weight-g [:=> [:cat domain/dimensions-schema] domain/weight-schema])
(m/=> chargeable-weight-g [:=> [:cat domain/weight-schema domain/weight-schema] domain/weight-schema])
(m/=> determine-lane [:=> [:cat :map :map :map [:enum :district :ward]] domain/lane-schema])
(m/=> choose-vehicle [:=> [:cat :map domain/lane-schema [:maybe domain/distance-schema] :boolean] domain/vehicle-schema])
(m/=> extra-transit-days [:=> [:cat :map [:maybe domain/distance-schema] :boolean] nat-int?])
(m/=> compute-base-fee [:=> [:cat :map domain/lane-schema domain/weight-schema] domain/money-schema])
(m/=> compute-fuel-surcharge
  [:=> [:cat :map :map domain/vehicle-schema domain/money-schema]
   [:map [:surcharge domain/money-schema] [:fuel_price domain/money-schema]
    [:fuel_ref domain/money-schema] [:fuel_steps nat-int?] [:surcharge_pct nat-int?]]])
(m/=> compute-total [:=> [:cat domain/money-schema domain/money-schema] domain/money-schema])
(m/=> resolve-post-merger-address [:=> [:cat :map :string :map :string] :map])
(m/=> evaluate-order
  [:function
   [:=> [:cat :map domain/parsed-order-schema] domain/evaluated-schema]
   [:=> [:cat :map domain/parsed-order-schema :boolean] domain/evaluated-schema]])
