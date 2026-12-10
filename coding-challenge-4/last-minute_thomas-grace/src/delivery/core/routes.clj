(ns delivery.core.routes
  "Undirected depot routes. Dijkstra computes each unordered pair once; both
   oriented paths and their DistanceKm value are retained for later lookups."
  (:require [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.temporal :as temporal]
            [malli.core :as m])
  (:import [java.util Comparator HashMap PriorityQueue]))

(set! *warn-on-reflection* true)

(defn build-road-graph
  "Builds the normalized undirected adjacency graph and per-pair memoization cache
  from roads.json, converting its effective date and distance thresholds into domain
  values exactly once at load."
  [roads-raw]
  (let [adj (reduce (fn [g {:keys [from to km]}]
                      (let [nf (norm/normalize-name from)
                            nt (norm/normalize-name to)
                            w (long km)]
                        (-> g
                            (update nf (fnil conj []) [nt w])
                            (update nt (fnil conj []) [nf w]))))
                    {}
                    (:roads roads-raw))]
    {:effective_from (temporal/parse-date (:effective_from roads-raw))
     :motorbike_max_km (domain/distance-km (long (:motorbike_max_km roads-raw)))
     :extra_day_km (domain/distance-km (long (:extra_day_km roads-raw)))
     :adj adj
     :nodes (set (keys adj))
     :cache (HashMap.)}))

(defn- dijkstra-with-path [adj ^String src ^String dst]
  (let [dist (HashMap.)
        prev (HashMap.)
        pq (PriorityQueue. 16 (reify Comparator
                                (compare [_ a b]
                                  (Long/compare (long (nth a 0)) (long (nth b 0))))))]
    (.put dist src (long 0))
    (.add pq [(long 0) src])
    (loop []
      (if (.isEmpty pq)
        nil
        (let [cur (.poll pq)
              d (long (nth cur 0))
              u ^String (nth cur 1)]
          (cond
            (= u dst)
            (loop [node dst
                   acc (list dst)]
              (if-let [p (.get prev node)]
                (recur p (conj acc p))
                [d (vec acc)]))

            (> d (long (.getOrDefault dist u Long/MAX_VALUE)))
            (recur)

            :else
            (do
              (doseq [[v w] (get adj u)]
                (let [nd (+ d (long w))]
                  (when (< nd (long (.getOrDefault dist v Long/MAX_VALUE)))
                    (.put dist v nd)
                    (.put prev v u)
                    (.add pq [nd v]))))
              (recur))))))))

(defn- cache-row ^HashMap [^HashMap cache depot]
  (or (.get cache depot)
      (let [row (HashMap.)]
        (.put cache depot row)
        row)))

(defn shortest-route
  "Returns [DistanceKm path] or nil. An absent depot still has a zero-length route
   to itself. Reverse paths are cached too, rather than reversed on every order."
  [{:keys [adj ^HashMap cache nodes]} ^String a ^String b]
  (let [^HashMap row (.get cache a)
        cached (when row (.get row b))]
    (if cached
      (when-not (= ::no-route cached) cached)
      (let [forward? (not (pos? (compare a b)))
            [source target] (if forward? [a b] [b a])
            raw (cond
                  (= a b) [0 [a]]
                  (and (contains? nodes a) (contains? nodes b))
                  (dijkstra-with-path adj source target))
            distance (when raw (domain/distance-km (first raw)))
            forward (when raw [distance (second raw)])
            reverse (when raw [distance (vec (rseq (second raw)))])]
        (.put (cache-row cache source) target (or forward ::no-route))
        (.put (cache-row cache target) source (or reverse ::no-route))
        (if forward? forward reverse)))))

(m/=> build-road-graph [:=> [:cat :map] :map])
(m/=> shortest-route
  [:=> [:cat :map :string :string] [:maybe [:tuple domain/distance-schema [:vector :string]]]])
