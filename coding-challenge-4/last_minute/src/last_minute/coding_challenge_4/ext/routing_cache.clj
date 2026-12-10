(ns last-minute.coding-challenge-4.ext.routing-cache
  "Last-mile route cache combining pure key-derivation calculations (`point->key`,
  `request->cache-key`) with stateful ConcurrentHashMap caching actions
  (`make-cached-router`, `route!`, `stats`).

  Owns unbounded in-memory caching keyed by `[origin-key dest-key vehicle time-bucket]`
  and atomic hit/miss counters matching core.routes/make-route-resolver. Leaves
  eviction, cache sizing, invalidation across board or map updates, and time-bucket
  classification to callers."
  (:import [java.util.concurrent ConcurrentHashMap]
           [java.util.concurrent.atomic AtomicLong]))

(set! *warn-on-reflection* true)

;; Quantizes to primitive long grid indices so floating-point noise does not split keys.
(defn- quantize-coord
  ^long [^double v ^double scale]
  (Math/round (* v scale)))

(defn point->key
  "Returns a cache-key component for a point map (`{:lat :lon :ward-key}`, WGS84
  decimal degrees) under `key-mode`:
  - `:exact`     [lat-q lon-q] rounded to 6 decimal places (~0.1 m at the equator)
  - `:cell-100m` [lat-q lon-q] rounded to 0.001 deg (~111 m latitude; longitude scales by cos(lat))
  - `:cell-250m` [lat-q lon-q] rounded to 0.0025 deg (~278 m latitude; longitude scales by cos(lat))
  - `:ward`      `:ward-key` when truthy, falling back to `:cell-100m` when nil or absent

  Throws ex-info (`{:key-mode key-mode}`) on an unknown `key-mode`. Throws
  NullPointerException if `:lat` or `:lon` is nil whenever coordinate quantization runs."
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
  "Returns the 4-element cache key `[origin-key dest-key vehicle time-bucket]` for a
  routing request map (`:from`, `:to`, `:vehicle`, `:time-bucket`), delegating `:from`
  and `:to` to `point->key` under `key-mode` and defaulting nil/absent `:time-bucket`
  to `:open`.

  Caller obligation: set `:time-bucket` whenever routing depends on time-of-day policy
  (such as peak truck-ban windows). Does not inspect `:departure-hour-min`, `:profile`,
  or `:board`."
  [key-mode {:keys [from to vehicle time-bucket]}]
  [(point->key key-mode from)
   (point->key key-mode to)
   vehicle
   (or time-bucket :open)])

(defn make-cached-router
  "Returns a stateful cached-router handle wrapping `router-fn` (`(fn [req] -> non-nil)`)
  with an unbounded ConcurrentHashMap and zeroed AtomicLong hit/miss counters.

  Optional second map accepts `:key-mode` (`:cell-100m`, `:cell-250m`, `:exact`, or
  `:ward`; default `:cell-100m`). Does not validate `:key-mode` eagerly; an unsupported
  mode throws on the first `route!` call."
  ([router-fn]
   (make-cached-router router-fn {}))
  ([router-fn {:keys [key-mode] :or {key-mode :cell-100m}}]
   {:router-fn router-fn
    :key-mode key-mode
    :cache (ConcurrentHashMap.)
    :hits (AtomicLong. 0)
    :misses (AtomicLong. 0)}))

(defn route!
  "Looks up `req` in a cached-router handle from `make-cached-router` and returns the
  route result map.

  On a hit, increments `:hits` and returns the cached map without invoking `:router-fn`.
  On a miss, increments `:misses`, invokes `:router-fn`, stores the result with
  `ConcurrentHashMap/putIfAbsent` (including `:no-route` and `:snap-rejected` maps),
  and returns the computed result.

  Concurrency and nil contract: concurrent misses for the same key may invoke
  `:router-fn` more than once (no in-flight deduplication); `:router-fn` must return a
  non-nil value or `putIfAbsent` throws NullPointerException."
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
  "Returns `{:key-mode :hits :misses :total :size :hit-rate}` for a cached-router handle
  from `make-cached-router`, where `:hit-rate` is `(/ hits total)` as a double (`0.0`
  when `:total` is 0).

  Reads `:hits`, `:misses`, and `(.size cache)` without a cross-field lock, so under
  concurrent `route!` traffic `:size` and `:misses` form an approximate snapshot."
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
