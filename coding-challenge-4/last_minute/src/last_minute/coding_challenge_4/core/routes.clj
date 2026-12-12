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
  "Returns an empty min-heap of [dist depot] object arrays ordered by exact kilometres."
  ^PriorityQueue []
  (PriorityQueue. 16 (reify Comparator
                       (compare [_ a b]
                         (clojure.core/compare (aget ^objects a 0) (aget ^objects b 0))))))

(defn- relax-neighbors!
  [^HashMap dist ^PriorityQueue pq neighbors d]
  (doseq [[v w] neighbors]
    (let [nd (+' d (long w))
          cur (.get dist v)]
      (when (or (nil? cur) (< nd cur))
        (.put dist v nd)
        (.add pq (object-array [nd v]))))))

(defn- dijkstra-km [adjacency ^String a ^String b]
  (let [dist (HashMap.)
        pq (make-min-queue)]
    (.put dist a (Long/valueOf 0))
    (.add pq (object-array [(Long/valueOf 0) a]))
    (loop []
      (when-not (.isEmpty pq)
        (let [^objects top (.poll pq)
              d (aget top 0)
              ^String u (aget top 1)]
          (cond
            (= u b) d
            (> d (.get dist u)) (recur)
            :else (do (relax-neighbors! dist pq (get adjacency u) d)
                      (recur))))))))

(defn shortest-route-km
  "Returns shortest distance in kilometres from `a` to `b` in `adjacency`, nil if unreachable,
  or 0 when `a` equals `b` even if absent from `adjacency`.
  Requires normalized depot strings and a symmetric `adjacency` map with non-negative long
  kilometre weights. Candidate distances can exceed signed long. Throws if the
  shortest distance itself exceeds signed long."
  [adjacency ^String a ^String b]
  {:post [(or (nil? %) (and (int? %) (>= (long %) 0)))]}
  (cond
    (= a b) 0
    (or (nil? (get adjacency a)) (nil? (get adjacency b))) nil
    :else (when-let [distance (dijkstra-km adjacency a b)]
            (long distance))))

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
