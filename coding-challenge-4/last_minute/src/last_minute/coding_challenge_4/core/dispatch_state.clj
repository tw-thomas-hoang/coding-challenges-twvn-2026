(ns last-minute.coding-challenge-4.core.dispatch-state
  "Single-writer run-scoped dispatch state protocols: hub daily capacity bookings
  and first-seen order deduplication (ADR 0006, ADR 0007)."
  (:import [java.util HashMap]))

(set! *warn-on-reflection* true)

(defprotocol HubCapacityBook
  "Single-writer storage of booked grams keyed by [hub-slot hub-name day].
  Does not enforce capacity limits; core.dispatch owns capacity checks."
  (used-weight [this hub-slot hub-name day]
    "Returns total grams already booked for [hub-slot hub-name day], or 0 when absent.")
  (record-weight! [this hub-slot hub-name day delta-g]
    "Adds delta-g grams to [hub-slot hub-name day] and returns the new total."))

(defprotocol SeenOrders
  "Single-writer storage of the first wire result for each order ID.
  Does not enforce first-write-only recording; callers must record each ID once."
  (lookup-first [this order-id]
    "Returns the first recorded wire result for order-id, or nil if unseen.")
  (remember-first! [this order-id result]
    "Records and returns result for order-id.
    Caller precondition (owned by core.dispatch): single-writer access and order-id unseen;
    implementations may overwrite unconditionally."))

;; Mutable HashMap-backed HubCapacityBook; does not synchronize access or validate limits.
(deftype HashMapCapacityBook [^HashMap m]
  HubCapacityBook
  (used-weight [_ hub-slot hub-name day]
    (long (or (.get m [hub-slot hub-name day]) 0)))
  (record-weight! [_ hub-slot hub-name day delta-g]
    (let [k [hub-slot hub-name day]
          next-g (+ (long (or (.get m k) 0)) (long delta-g))]
      (.put m k (Long/valueOf next-g))
      next-g)))

;; Mutable HashMap-backed SeenOrders; remember-first! overwrites existing entries.
(deftype HashMapSeenOrders [^HashMap m]
  SeenOrders
  (lookup-first [_ order-id]
    (.get m order-id))
  (remember-first! [_ order-id result]
    (.put m order-id result)
    result))

(defn make-capacity-book
  "Returns a new empty mutable HubCapacityBook for one writer and one dispatch run."
  []
  (->HashMapCapacityBook (HashMap. 64)))

(defn make-seen-orders
  "Returns a new empty mutable SeenOrders store for one writer and one dispatch run."
  []
  (->HashMapSeenOrders (HashMap. 1024)))
