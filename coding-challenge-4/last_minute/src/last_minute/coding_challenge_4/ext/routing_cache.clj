(ns last-minute.coding-challenge-4.ext.routing-cache
  "Thread-safe last-mile route cache keyed by origin/destination cell (or ward/exact),
  vehicle, and time bucket. Uses ConcurrentHashMap + AtomicLong counters matching
  core.routes/make-route-resolver so repeated pairs never hit the routing engine."
  (:import [java.util.concurrent ConcurrentHashMap]
           [java.util.concurrent.atomic AtomicLong]))

(set! *warn-on-reflection* true)

(defn- quantize-coord
  ^long [^double v ^double scale]
  (Math/round (* v scale)))

(defn point->key
  "Converts {:lat :lon :ward-key} to a cache key component according to `key-mode`:
  - :exact      -> [lat lon] rounded to 6 decimals (~0.1 m)
  - :cell-100m  -> ~100 m grid cell (0.001 deg rounding)
  - :cell-250m  -> ~250 m grid cell (0.0025 deg rounding)
  - :ward       -> :ward-key (falls back to :cell-100m if absent)"
  [key-mode {:keys [lat lon ward-key]}]
  (case key-mode
    :exact [(quantize-coord (double lat) 1000000.0)
            (quantize-coord (double lon) 1000000.0)]
    :cell-100m [(quantize-coord (double lat) 1000.0)
                (quantize-coord (double lon) 1000.0)]
    :cell-250m [(quantize-coord (double lat) 400.0)
                (quantize-coord (double lon) 400.0)]
    :ward (or ward-key
              [(quantize-coord (double lat) 1000.0)
               (quantize-coord (double lon) 1000.0)])
    (throw (ex-info (str "Unsupported cache key-mode: " key-mode)
                    {:key-mode key-mode}))))

(defn request->cache-key
  "Builds the deterministic cache key [origin-key dest-key vehicle time-bucket]."
  [key-mode {:keys [from to vehicle time-bucket]}]
  [(point->key key-mode from)
   (point->key key-mode to)
   vehicle
   (or time-bucket :open)])

(defn make-cached-router
  "Wraps `router-fn` (fn [req] -> route-result) in a ConcurrentHashMap cache.
  Options: {:key-mode :cell-100m|:cell-250m|:exact|:ward} (default :cell-100m)."
  ([router-fn]
   (make-cached-router router-fn {}))
  ([router-fn {:keys [key-mode] :or {key-mode :cell-100m}}]
   {:router-fn router-fn
    :key-mode key-mode
    :cache (ConcurrentHashMap.)
    :hits (AtomicLong. 0)
    :misses (AtomicLong. 0)}))

(defn route!
  "Looks up `req` in `cached-router`. On hit, returns the cached map without invoking
  the underlying router. On miss, computes via `:router-fn`, stores the result (including
  blocked/snap-rejected responses), and returns it."
  [{:keys [router-fn key-mode ^ConcurrentHashMap cache ^AtomicLong hits ^AtomicLong misses]} req]
  (let [k (request->cache-key key-mode req)
        cached (.get cache k)]
    (if (some? cached)
      (do
        (.incrementAndGet hits)
        cached)
      (do
        (.incrementAndGet misses)
        (let [res (router-fn req)]
          (.putIfAbsent cache k res)
          res)))))

(defn stats
  "Returns {:hits :misses :total :size :hit-rate :key-mode} for `cached-router`."
  [{:keys [key-mode ^ConcurrentHashMap cache ^AtomicLong hits ^AtomicLong misses]}]
  (let [h (.get hits)
        m (.get misses)
        total (+ h m)]
    {:key-mode key-mode
     :hits h
     :misses m
     :total total
     :size (.size cache)
     :hit-rate (if (pos? total) (/ (double h) (double total)) 0.0)}))
