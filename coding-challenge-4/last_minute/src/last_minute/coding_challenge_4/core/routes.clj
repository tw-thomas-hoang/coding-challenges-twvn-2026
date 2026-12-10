(ns last-minute.coding-challenge-4.core.routes
  "Undirected shortest-path lookup between old-province depots (AC-10).
  Within a single resolver's lifetime, sequential lookups search each pair once;
  concurrent misses may compute before putIfAbsent publishes the shared result."
  (:require [last-minute.coding-challenge-4.core.domain :as domain]
            [malli.core :as m])
  (:import [java.util Comparator HashMap PriorityQueue]
           [java.util.concurrent ConcurrentHashMap]))

(set! *warn-on-reflection* true)

(defn- make-min-queue
  "Returns an empty min-heap of [dist depot] object arrays, ordered by the long
  distance in slot 0.

  Boxing: slot 0 holds a boxed java.lang.Long, because an object array also carries
  the depot name; each comparison unboxes it with (long ...). The key fn is hinted
  ^long, so Clojure compiles it with a primitive return (it implements IFn$OL).
  Clojure 1.12 wraps the fn in a lambda adapter for ToLongFunction; whether that
  adapter calls the primitive path or reboxes is not verified here. With the brief's
  16 depots per search, either way does not affect run time."
  ^PriorityQueue []
  (PriorityQueue. 16 (Comparator/comparingLong
                       (fn ^long [^objects entry] (long (aget entry 0))))))

(defn- relax-neighbors!
  [^HashMap dist ^PriorityQueue pq neighbors ^long d]
  (doseq [[v w] neighbors]
    (let [nd (+ d (long w))
          cur (.get dist v)]
      (when (or (nil? cur) (< nd (long cur)))
        (.put dist v (Long/valueOf nd))
        (.add pq (object-array [(Long/valueOf nd) v]))))))

(defn- dijkstra-km [adjacency ^String a ^String b]
  (let [dist (HashMap.)
        pq (make-min-queue)]
    (.put dist a (Long/valueOf 0))
    (.add pq (object-array [(Long/valueOf 0) a]))
    (loop []
      (when-not (.isEmpty pq)
        (let [^objects top (.poll pq)
              d (long (aget top 0))
              ^String u (aget top 1)]
          (cond
            (= u b) d
            (> d (long (.get dist u))) (recur)
            :else (do (relax-neighbors! dist pq (get adjacency u) d)
                      (recur))))))))

(defn shortest-route-km
  "Returns shortest distance in kilometres from `a` to `b` in `adjacency`, nil if unreachable,
  or 0 when `a` equals `b` even if absent from `adjacency`.
  Requires normalized depot strings and a symmetric `adjacency` map with non-negative long
  kilometre weights. Uses mutable Java HashMap/PriorityQueue locally instead of allocating
  a persistent map per relaxation (distances are still boxed in the Java containers)."
  [adjacency ^String a ^String b]
  {:post [(or (nil? %) (and (int? %) (>= (long %) 0)))]}
  (cond
    (= a b) 0
    (or (nil? (get adjacency a)) (nil? (get adjacency b))) nil
    :else (dijkstra-km adjacency a b)))

(m/=> shortest-route-km [:=> [:cat :map :string :string] [:maybe [:int {:min 0}]]])

(defn- undirected-pair-key [^String a ^String b]
  (if (neg? (.compareTo a b)) [a b] [b a]))

(defn make-route-resolver
  "Returns a memoized (fn [from-depot to-depot] -> DistanceKm or nil) over adjacency.

  Hot path (1 call per post-roads order across 1,000,000 orders): uses ConcurrentHashMap
  with a private miss sentinel so unreachable pairs are also cached without re-running
  Dijkstra (ConcurrentHashMap rejects nil values). Cache lifetime equals the returned
  closure; concurrent misses are thread-safe to publish but not single-flight."
  [adjacency]
  (let [cache (ConcurrentHashMap.)
        miss (Object.)
        compute-and-cache (fn [k ^String a ^String b]
                            (let [d (shortest-route-km adjacency a b)
                                  res (when (some? d) (domain/distance-km d))]
                              (.putIfAbsent cache k (if (some? res) res miss))
                              res))]
    (fn [^String a ^String b]
      (if (= a b)
        (domain/distance-km 0)
        (let [k (undirected-pair-key a b)
              cached (.get cache k)]
          (cond
            (identical? cached miss) nil
            (some? cached) cached
            :else (compute-and-cache k a b)))))))
