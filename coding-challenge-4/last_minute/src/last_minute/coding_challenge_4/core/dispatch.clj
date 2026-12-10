(ns last-minute.coding-challenge-4.core.dispatch
  "Arrival-ordered single-writer dispatch, slip calendars, deduplication, and pure reference (AC-05, AC-07, AC-08)."
  (:require [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.dispatch-state :as dispatch-state]
            [last-minute.coding-challenge-4.core.temporal :as temporal])
  (:import [java.time LocalDate]
           [java.util LinkedHashMap]
           [last_minute.coding_challenge_4.core.domain DistanceKm MoneyVnd WeightGrams]))

(set! *warn-on-reflection* true)

(defn first-eligible-day
  "Day-one seam for pickup cut-off rules: returns the order's created_at date."
  ^LocalDate [order]
  (:created-at order))

(defn capacity-for-day
  "Day-one seam for capacity calendar rules: returns daily capacity in grams."
  ^long [rules vehicle hub-name day]
  (pricing/daily-capacity-g rules vehicle hub-name day))

(defn- hub-slot [vehicle]
  (if (= vehicle :vehicle/motorbike) :motorbike :truck))

(defn make-wire-quote
  "Returns a 12-key wire quote map from `order-id`, `status`, `lane`, `chargeable-g`,
  `base`, `surcharge`, `total`, `distance-km`, `pickup-date`, `promised-date`,
  `duplicate?` and `reason`. Coerces `duplicate?` to boolean; does not validate other fields."
  [order-id status lane chargeable-g base surcharge total distance-km pickup-date promised-date duplicate? reason]
  {:order_id order-id
   :status status
   :lane lane
   :chargeable_g chargeable-g
   :base base
   :surcharge surcharge
   :total total
   :distance_km distance-km
   :pickup_date pickup-date
   :promised_date promised-date
   :duplicate (boolean duplicate?)
   :reason reason})

(defn wire-map->ordered-java-map
  "Converts a 12-key quote map into a LinkedHashMap in exact brief section 2.7 member order."
  ^LinkedHashMap [q]
  (doto (LinkedHashMap. 16)
    (.put "order_id" (:order_id q))
    (.put "status" (:status q))
    (.put "lane" (:lane q))
    (.put "chargeable_g" (:chargeable_g q))
    (.put "base" (:base q))
    (.put "surcharge" (:surcharge q))
    (.put "total" (:total q))
    (.put "distance_km" (:distance_km q))
    (.put "pickup_date" (:pickup_date q))
    (.put "promised_date" (:promised_date q))
    (.put "duplicate" (:duplicate q))
    (.put "reason" (:reason q))))

(defn make-stream-state
  "Returns a new dispatch state for `rules` with `capacity-book`, `seen-orders`, and a
  captured route-resolver closure. With three arguments, retains `capacity-book` and
  `seen-orders` unchanged. Requires single-writer access; adds no synchronization."
  ([rules]
   (make-stream-state rules (dispatch-state/make-capacity-book) (dispatch-state/make-seen-orders)))
  ([rules capacity-book seen-orders]
   {:capacity-book capacity-book
    :seen-orders seen-orders
    :route-resolver (routes/make-route-resolver (:adjacency rules))}))

(defn- find-and-book-pickup-day!
  "Finds and books the earliest pickup day on or after `start-day` using `rules` and `cap-book`.
  Adds `weight-g` grams to `cap-book` for `vehicle` and the resolved hub (linear scan in slip
  days; at most 6 days on the 1M load set). Requires single-writer access; does not bound
  maximum slip or guard against permanently insufficient future capacity."
  ^LocalDate [rules cap-book vehicle origin-prov post-merger? start-day weight-g]
  (let [slot (hub-slot vehicle)
        wg (long weight-g)]
    (loop [^LocalDate day start-day]
      (let [hub (pricing/hub-name-for-day rules vehicle origin-prov post-merger? day)
            used (long (dispatch-state/used-weight cap-book slot hub day))
            cap (capacity-for-day rules vehicle hub day)]
        (if (<= (+ used wg) cap)
          (do
            (dispatch-state/record-weight! cap-book slot hub day wg)
            day)
          (recur (temporal/plus-days day 1)))))))

(defn dispatch-order-with-trace!
  "Dispatches `order` using `rules` and `state`, returning [wire-quote trace-map].
  Remembers the first result for each order ID, including rejections; subsequent duplicates
  replay with :duplicate true and do not book capacity. Requires parsed `order` and
  single-writer access to `state`; pickup search has no maximum-slip guard."
  [rules state order]
  (let [seen (:seen-orders state)
        order-id (:order-id order)]
    (if-let [first-res (dispatch-state/lookup-first seen order-id)]
      (let [dup-q (assoc first-res :duplicate true)]
        [dup-q {:order_id order-id
                :duplicate true
                :status (:status dup-q)
                :reason (:reason dup-q)}])
      (let [eval-res (pricing/evaluate-order rules order (:route-resolver state))]
        (if (= :rejected (:status eval-res))
          (let [reason-str (get domain/reason->wire (:reason eval-res))
                q (make-wire-quote order-id "rejected" nil nil nil nil nil nil nil nil false reason-str)]
            (dispatch-state/remember-first! seen order-id q)
            [q {:order_id order-id
                :duplicate false
                :status "rejected"
                :reason reason-str}])
          (let [^WeightGrams chg (:chargeable eval-res)
                ^MoneyVnd base (:base eval-res)
                ^MoneyVnd sur (:surcharge eval-res)
                ^MoneyVnd tot (:total eval-res)
                ^DistanceKm dist (:distance eval-res)
                pickup-day (find-and-book-pickup-day! rules
                                            (:capacity-book state)
                                            (:vehicle eval-res)
                                            (:origin-province eval-res)
                                            (:post-merger? eval-res)
                                            (first-eligible-day order)
                                            (.g chg))
                promised-day (temporal/plus-days pickup-day (long (:total-transit-days eval-res)))
                pickup-s (.toString pickup-day)
                promised-s (.toString promised-day)
                lane-s (get domain/lane->wire (:lane eval-res))
                q (make-wire-quote order-id
                                   "quoted"
                                   lane-s
                                   (.g chg)
                                   (.vnd base)
                                   (.vnd sur)
                                   (.vnd tot)
                                   (when dist (.km dist))
                                   pickup-s
                                   promised-s
                                   false
                                   nil)]
            (dispatch-state/remember-first! seen order-id q)
            [q {:order_id order-id
                :duplicate false
                :status "quoted"
                :lane lane-s
                :lane_transit_days (:lane-transit-days eval-res)
                :extra_days (:extra-days eval-res)
                :pickup_date pickup-s
                :promised_date promised-s
                :fuel_board_date (.toString ^LocalDate (:fuel-board-date eval-res))
                :base (.vnd base)
                :surcharge (.vnd sur)
                :total (.vnd tot)}]))))))

(defn dispatch-order!
  "Dispatches one parsed order against single-writer state and returns the 12-key wire quote map.
  Note: delegates to dispatch-order-with-trace! and discards the trace map, so trace-off
  skips trace I/O rather than trace map allocation."
  [rules state order]
  (first (dispatch-order-with-trace! rules state order)))

(defn quote-orders-pure
  "Observationally pure reference dispatcher over a sequence of parsed orders (for tests
  and property checks only; retains all outputs in memory and uses a local memoized route cache)."
  [rules orders]
  (let [route-resolver (routes/make-route-resolver (:adjacency rules))]
    (:out
     (reduce
      (fn [{:keys [cap dedup out] :as acc} order]
        (let [order-id (:order-id order)]
          (if-let [first-res (get dedup order-id)]
            (update acc :out conj (assoc first-res :duplicate true))
            (let [eval-res (pricing/evaluate-order rules order route-resolver)]
              (if (= :rejected (:status eval-res))
                (let [q (make-wire-quote order-id "rejected" nil nil nil nil nil nil nil nil false
                                         (get domain/reason->wire (:reason eval-res)))]
                  {:cap cap
                   :dedup (assoc dedup order-id q)
                   :out (conj out q)})
                (let [^WeightGrams chg (:chargeable eval-res)
                      ^MoneyVnd base (:base eval-res)
                      ^MoneyVnd sur (:surcharge eval-res)
                      ^MoneyVnd tot (:total eval-res)
                      ^DistanceKm dist (:distance eval-res)
                      slot (hub-slot (:vehicle eval-res))
                      [pickup-day next-cap]
                      (loop [^LocalDate day (first-eligible-day order)]
                        (let [hub (pricing/hub-name-for-day rules (:vehicle eval-res) (:origin-province eval-res) (:post-merger? eval-res) day)
                              k [slot hub day]
                              used (long (get cap k 0))
                              limit (capacity-for-day rules (:vehicle eval-res) hub day)]
                          (if (<= (+ used (.g chg)) limit)
                            [day (assoc cap k (+ used (.g chg)))]
                            (recur (temporal/plus-days day 1)))))
                      promised-day (temporal/plus-days pickup-day (long (:total-transit-days eval-res)))
                      q (make-wire-quote order-id
                                         "quoted"
                                         (get domain/lane->wire (:lane eval-res))
                                         (.g chg)
                                         (.vnd base)
                                         (.vnd sur)
                                         (.vnd tot)
                                         (when dist (.km dist))
                                         (.toString pickup-day)
                                         (.toString promised-day)
                                         false
                                         nil)]
                  {:cap next-cap
                   :dedup (assoc dedup order-id q)
                   :out (conj out q)}))))))
      {:cap {} :dedup {} :out []}
      orders))))
