(ns delivery.core.stores
  "Single-writer store seams. A hub-day key pairs a HubKey with a LocalDate;
   capacity values are WeightGrams. These in-memory stores provide no durability."
  (:require [delivery.core.domain :as domain])
  (:import [java.util HashMap]))

(set! *warn-on-reflection* true)

(defprotocol CapacityStore
  (used-weight [store hub-day] "Returns the reserved WeightGrams, or zero for an unused hub-day.")
  (record-weight! [store hub-day weight] "Replaces the reserved total; caller owns allocation order."))

(defprotocol DedupStore
  (first-reply [store order-id] "Returns the saved replay payload, or nil for an unseen id.")
  (remember-reply! [store order-id reply] "Saves the first reply after allocation or rejection."))

(deftype MemoryCapacityStore [^HashMap values]
  CapacityStore
  (used-weight [_ hub-day] (.getOrDefault values hub-day domain/zero-weight))
  (record-weight! [_ hub-day weight] (.put values hub-day weight) weight))

(deftype MemoryDedupStore [^HashMap values]
  DedupStore
  (first-reply [_ order-id] (.get values order-id))
  (remember-reply! [_ order-id reply] (.put values order-id reply) reply))

(defn memory-capacity-store [] (MemoryCapacityStore. (HashMap. 1024)))
(defn memory-dedup-store [] (MemoryDedupStore. (HashMap. 16384)))

(def capacity-store-schema [:fn #(satisfies? CapacityStore %)])
(def dedup-store-schema [:fn #(satisfies? DedupStore %)])
