(ns delivery.core.dispatch
  "Arrival-ordered allocation. Persistent reference state and protocol-backed
   streaming state share pricing rules but keep independent allocation loops."
  (:require [delivery.core.domain :as domain]
            [delivery.core.pricing :as pricing]
            [delivery.core.stores :as stores]
            [delivery.core.temporal :as temporal]
            [malli.core :as m])
  (:import [java.time LocalDate]))

(set! *warn-on-reflection* true)

(defmulti hub-key-for-day
  "Pickup day selects the hub era, independently of the order's pricing era."
  (fn [rules _evaluated day]
    (if (temporal/pre-merger? rules day) :era/pre-merger :era/post-merger)))

(defmethod hub-key-for-day :era/pre-merger [_rules evaluated _day]
  (:order-hub evaluated))

(defmethod hub-key-for-day :era/post-merger [_rules evaluated _day]
  (:post-merger-hub evaluated))

(defn daily-capacity-g [board hub]
  {:pre [(instance? delivery.core.domain.HubKey hub)]
   :post [(domain/weight? %)]}
  (get-in board [(if (= :vehicle/motorbike (:vehicle hub)) :motorbike :truck)
                 (:hub-name hub)]))

(defn- quoted-wire [evaluated ^LocalDate day]
  {:order_id (:order-id evaluated)
   :status "quoted"
   :lane (domain/lane-name (:lane evaluated))
   :chargeable_g (:grams (:chargeable-g evaluated))
   :base (:vnd (:base evaluated))
   :surcharge (:vnd (:surcharge evaluated))
   :total (:vnd (:total evaluated))
   :distance_km (:km (:distance-km evaluated))
   :pickup_date (.toString day)
   :promised_date (str (temporal/plus-days day (:total-transit-days evaluated)))
   :duplicate false
   :reason nil})

(defn empty-pure-state [] {:seen {} :hub-load {}})

(defn- allocate-pure [rules state evaluated]
  (let [weight (long (:grams (:chargeable-g evaluated)))]
    (loop [^LocalDate day (:created-at evaluated)]
      (let [hub (hub-key-for-day rules evaluated day)
            board (temporal/board-on-or-before (:cap-boards rules) day)
            key [hub day]
            used (long (:grams (get-in state [:hub-load key] domain/zero-weight)))
            next-g (+ used weight)]
        (if (<= next-g (long (:grams (daily-capacity-g board hub))))
          [(assoc-in state [:hub-load key] (domain/weight-grams next-g))
           (quoted-wire evaluated day)]
          (recur (.plusDays day 1)))))))

(defn dispatch-pure
  "Returns [new-state wire-quote]; a duplicate leaves state unchanged."
  [rules state order]
  (let [id (:order-id order)]
    (if-let [previous (get-in state [:seen id])]
      [state (assoc previous :duplicate true)]
      (let [evaluated (pricing/evaluate-order rules order)
            [allocated quote] (if (= :result/rejected (:kind evaluated))
                                [state (:quote evaluated)]
                                (allocate-pure rules state evaluated))]
        [(assoc-in allocated [:seen id] quote) quote]))))

(defn quote-orders-pure [rules orders]
  (loop [state (empty-pure-state) remaining (seq orders) out (transient [])]
    (if-not remaining
      (persistent! out)
      (let [[next-state quote] (dispatch-pure rules state (first remaining))]
        (recur next-state (next remaining) (conj! out quote))))))

(defn make-stream-state []
  {:seen (stores/memory-dedup-store) :hub-load (stores/memory-capacity-store)})

(defn- allocate-day! [rules capacity evaluated]
  (let [weight (long (:grams (:chargeable-g evaluated)))]
    (loop [^LocalDate day (:created-at evaluated)]
      (let [hub (hub-key-for-day rules evaluated day)
            board (temporal/board-on-or-before (:cap-boards rules) day)
            key [hub day]
            next-g (+ (long (:grams (stores/used-weight capacity key))) weight)]
        (if (<= next-g (long (:grams (daily-capacity-g board hub))))
          (do (stores/record-weight! capacity key (domain/weight-grams next-g)) day)
          (recur (.plusDays day 1)))))))

(defn dispatch-stream-fast!
  "Stores only the serialized duplicate line. No trace metadata is allocated."
  [rules state order write-json-fn]
  (let [seen (:seen state) id (:order-id order)]
    (if-let [previous (stores/first-reply seen id)]
      previous
      (let [evaluated (pricing/evaluate-order rules order)
            quote (if (= :result/rejected (:kind evaluated))
                    (:quote evaluated)
                    (quoted-wire evaluated (allocate-day! rules (:hub-load state) evaluated)))
            first-line (write-json-fn quote)
            duplicate-line (write-json-fn (assoc quote :duplicate true))]
        (stores/remember-reply! seen id duplicate-line)
        first-line))))

(defn- allocate-traced! [rules capacity evaluated]
  (let [weight (long (:grams (:chargeable-g evaluated)))
        pre-merger? (temporal/pre-merger? rules (:created-at evaluated))]
    (loop [^LocalDate day (:created-at evaluated) slipped []]
      (let [hub (hub-key-for-day rules evaluated day)
            board (temporal/board-on-or-before (:cap-boards rules) day)
            key [hub day]
            used (long (:grams (stores/used-weight capacity key)))
            next-g (+ used weight)
            cap (long (:grams (daily-capacity-g board hub)))
            crossed? (and pre-merger? (not (temporal/pre-merger? rules day)))
            hub-wire [(domain/vehicle-name (:vehicle hub)) (:hub-name hub)]]
        (if (<= next-g cap)
          (do
            (stores/record-weight! capacity key (domain/weight-grams next-g))
            {:day day
             :trace (assoc (:trace-base evaluated)
                           :hub hub-wire :pickup_date (str day)
                           :promised_date (str (temporal/plus-days day (:total-transit-days evaluated)))
                           :pickup_capacity_board_date (str (:effective_from board))
                           :hub_used_before_g used :hub_used_after_g next-g :hub_cap_g cap
                           :crossed_merger crossed? :slipped_days slipped)})
          (recur (.plusDays day 1)
                 (conj slipped {:date (str day) :hub hub-wire
                                :cap_board_date (str (:effective_from board))
                                :cap_g cap :used_g used :needed_g next-g
                                :crossed_merger crossed?})))))))

(defn- duplicate-trace [line-num order previous]
  (let [[_ first-line status reason payload-hash] previous]
    {:line line-num :order_id (:order-id order) :created_at (get-in order [:raw :created_at])
     :status status :duplicate true :duplicate_of_line first-line
     :payload_changed (not= (hash (:raw order)) payload-hash)
     :reason reason :fired_check "duplicate_order_id"}))

(defn dispatch-stream-traced!
  "Returns [wire-quote-line trace-map]; stdout matches the trace-off path."
  [rules state line-num order write-json-fn]
  (let [seen (:seen state) id (:order-id order)]
    (if-let [previous (stores/first-reply seen id)]
      [(first previous) (duplicate-trace line-num order previous)]
      (let [evaluated (pricing/evaluate-order rules order true)
            rejected? (= :result/rejected (:kind evaluated))
            allocation (when-not rejected? (allocate-traced! rules (:hub-load state) evaluated))
            quote (if rejected? (:quote evaluated) (quoted-wire evaluated (:day allocation)))
            trace (if rejected? (:trace evaluated) (:trace allocation))
            first-line (write-json-fn quote)
            duplicate-line (write-json-fn (assoc quote :duplicate true))]
        (stores/remember-reply! seen id
                               [duplicate-line line-num (:status quote) (:reason quote) (hash (:raw order))])
        [first-line (assoc trace :line line-num)]))))

(def stream-state-schema
  [:map [:seen stores/dedup-store-schema] [:hub-load stores/capacity-store-schema]])

(m/=> hub-key-for-day [:=> [:cat :map domain/evaluated-schema domain/date-schema] domain/hub-schema])
(m/=> daily-capacity-g [:=> [:cat :map domain/hub-schema] domain/weight-schema])
(m/=> empty-pure-state [:=> [:cat] [:map [:seen :map] [:hub-load :map]]])
(m/=> dispatch-pure [:=> [:cat :map :map domain/parsed-order-schema] [:tuple :map :map]])
(m/=> quote-orders-pure [:=> [:cat :map [:sequential domain/parsed-order-schema]] [:vector :map]])
(m/=> make-stream-state [:=> [:cat] stream-state-schema])
(m/=> dispatch-stream-fast! [:=> [:cat :map stream-state-schema domain/parsed-order-schema ifn?] :any])
(m/=> dispatch-stream-traced!
  [:=> [:cat :map stream-state-schema pos-int? domain/parsed-order-schema ifn?] [:tuple :any :map]])
