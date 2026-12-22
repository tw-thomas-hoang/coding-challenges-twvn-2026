(ns last-minute.coding-challenge-4.ext.http-ring
  "Ring + reitit + Muuntaja HTTP adapter on Jetty 12 (Java virtual threads) for the
  post-baseline capacity-hold extension.

  Boundaries: owns HTTP transport, request validation (64 KiB POST body cap, strict
  `application/json` UTF-8 without BOM, duplicate query-parameter rejection, catch-all
  `Throwable` guard), per-`[vehicle hub]` atom serialization, and server-owned monotonic
  time via `:clock-fn`. Delegates hold transitions to `ext.capacity-hold` (ignoring any
  caller-supplied `now_epoch_s`), capacity lookups to `core.pricing/daily-capacity-g`,
  and quote previews to `core.pricing/evaluate-order`.

  Durability: all hold state lives in volatile in-memory atoms and is lost on restart.
  Every response carries `X-Hold-Durability: volatile-in-memory`.

  Observability for load studies: `GET /health` is always served. Opt-in `:metrics?` adds
  per-route service-time histograms and per-hub `swap!` attempt counters at `/metrics`.
  An optional shared assignment table plus `:replica-id` limits a replica to the hubs the
  table gives it; other hubs answer `421 hub_not_owned`.

  Actions: `start-server!`, `stop-server!`, `run-demo!`, `-main`, and HTTP request
  handling; `make-monotonic-clock` and `make-handler` allocate stateful closures.
  Calculations: `registry-hub-keys`, `assignment-owned-hubs`, `parse-serve-args`."
  (:require [clojure.java.io :as io]
            [clojure.set :as set]
            [clojure.string :as str]
            [jsonista.core :as json]
            [muuntaja.core :as m]
            [reitit.coercion :as coercion]
            [reitit.coercion.malli :as rcm]
            [reitit.ring :as ring]
            [reitit.ring.coercion :as rrc]
            [reitit.ring.middleware.exception :as exception]
            [reitit.ring.middleware.muuntaja :as muuntaja]
            [reitit.ring.middleware.parameters :as parameters]
            [ring.adapter.jetty :as jetty]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.io ByteArrayInputStream ByteArrayOutputStream InputStream]
           [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [java.nio ByteBuffer]
           [java.nio.charset CodingErrorAction StandardCharsets]
           [java.time Duration]
           [java.util.concurrent CountDownLatch Executors Future Semaphore]
           [java.util.concurrent.atomic AtomicLong LongAdder]
           [org.HdrHistogram Histogram Recorder]
           [org.eclipse.jetty.server Server ServerConnector]
           [org.eclipse.jetty.server.handler StatisticsHandler]
           [org.eclipse.jetty.util VirtualThreads]
           [org.eclipse.jetty.util.thread QueuedThreadPool]))

(set! *warn-on-reflection* true)

(def max-body-bytes
  "Maximum POST request body size in bytes (`65536`, 64 KiB). Bodies exceeding this limit
  receive HTTP `413` `payload_too_large` while streaming, before full buffering."
  (* 64 1024))

(def ^:private durability-header "volatile-in-memory")

(defn make-monotonic-clock
  "Returns a zero-arg function yielding non-decreasing Unix epoch seconds (`long`).
  Clamps `System/currentTimeMillis` with `AtomicLong.accumulateAndGet` and `Math/max` so
  backward wall-clock jumps (such as NTP step-backs) cannot move hold expiry backward."
  []
  (let [last-s (AtomicLong. (quot (System/currentTimeMillis) 1000))]
    (fn ^long []
      (let [wall (quot (System/currentTimeMillis) 1000)]
        (.accumulateAndGet last-s wall (reify java.util.function.LongBinaryOperator
                                         (applyAsLong [_ prev cur] (Math/max prev cur))))))))

(def ^:private muuntaja-instance
  (m/create (assoc-in m/default-options [:formats "application/json" :decoder-opts]
                      {:decode-key-fn true :bigdecimals true})))

(defn- json-response [status body-map]
  {:status status
   :headers {"Content-Type" "application/json; charset=utf-8"
             "X-Hold-Durability" durability-header}
   :body (slurp (m/encode muuntaja-instance "application/json" body-map))})

(defn- json-error [status code extra]
  (json-response status (merge {:error code} extra)))

(defn- valid-utf8-no-bom? [^bytes bs]
  (and (not (and (>= (alength bs) 3)
                 (= (aget bs 0) (unchecked-byte 0xEF))
                 (= (aget bs 1) (unchecked-byte 0xBB))
                 (= (aget bs 2) (unchecked-byte 0xBF))))
       (try
         (let [decoder (-> StandardCharsets/UTF_8
                           (.newDecoder)
                           (.onMalformedInput CodingErrorAction/REPORT)
                           (.onUnmappableCharacter CodingErrorAction/REPORT))]
           (.decode decoder (ByteBuffer/wrap bs))
           true)
         (catch Exception _ false))))

(defn- parse-content-type [^String ct]
  (when-not (str/blank? ct)
    (let [parts (map str/trim (str/split ct #";"))
          media (str/lower-case (first parts))
          charset (some (fn [^String p]
                          (let [lp (str/lower-case p)]
                            (when (str/starts-with? lp "charset=")
                              (-> (subs lp 8) (str/replace "\"" "") str/trim))))
                        (rest parts))]
      {:media media :charset charset})))

(defn- wrap-durability-header [handler]
  (fn [req]
    (let [resp (handler req)]
      (if (map? resp)
        (assoc-in resp [:headers "X-Hold-Durability"] durability-header)
        resp))))

(defn- wrap-in-flight-limit
  "Bounds concurrent in-flight requests using a non-blocking `Semaphore`. Bypasses GET
  `/health` and all `/metrics` requests so readiness and metrics remain reachable.
  Returns HTTP `503` `overloaded` before reading the body when all permits are busy.
  Releases the permit in `finally` on any outcome."
  [handler ^Semaphore sem max-in-flight ^LongAdder shed-counter]
  (fn [{:keys [uri request-method] :as req}]
    (if (or (and (= :get request-method) (= "/health" uri)) (= "/metrics" uri))
      (handler req)
      (if (.tryAcquire sem)
        (try
          (handler req)
          (finally
            (.release sem)))
        (do
          (when shed-counter (.increment shed-counter))
          (json-error 503 "overloaded" {:max_in_flight max-in-flight}))))))

(defn- wrap-catch-throwable
  "Catches every `Throwable` (including `AssertionError` and JVM `Error`) and returns
  HTTP `500` `internal_error` so clients receive a JSON response instead of a dropped
  connection."
  [handler]
  (fn [req]
    (try
      (handler req)
      (catch Throwable _
        (json-error 500 "internal_error" {})))))

(defn- wrap-strict-json-and-size
  "Enforces `max-body-bytes`, `application/json` (optional `charset=utf-8`), and non-empty
  valid UTF-8 without BOM on POST requests, then replaces `:body` with a buffered
  `ByteArrayInputStream`."
  [handler]
  (fn [{:keys [request-method headers ^InputStream body] :as req}]
    (if (= :post request-method)
      (let [ct (or (get headers "content-type") (get headers "Content-Type"))
            parsed (parse-content-type ct)]
        (cond
          (not= "application/json" (:media parsed))
          (json-error 415 "unsupported_media_type" {:expected "application/json"})

          (and (:charset parsed) (not= "utf-8" (:charset parsed)))
          (json-error 415 "unsupported_charset" {:expected "utf-8"})

          (nil? body)
          (json-error 400 "malformed_json" {})

          :else
          (let [buf (byte-array 8192)
                out (ByteArrayOutputStream.)
                too-large? (loop []
                             (let [n (.read body buf)]
                               (cond
                                 (neg? n) false
                                 (> (+ (.size out) n) (long max-body-bytes)) true
                                 :else (do (.write out buf 0 n) (recur)))))]
            (if too-large?
              (json-error 413 "payload_too_large" {:max_bytes max-body-bytes})
              (let [bs (.toByteArray out)]
                (cond
                  (zero? (alength bs))
                  (json-error 400 "malformed_json" {})

                  (not (valid-utf8-no-bom? bs))
                  (json-error 400 "malformed_json" {:detail "invalid UTF-8 or BOM"})

                  :else
                  (handler (assoc req :body (ByteArrayInputStream. bs)))))))))
      (handler req))))

(defn- wrap-reject-duplicate-query-params [handler]
  (fn [{:keys [query-params] :as req}]
    (if (some (fn [[_ v]] (vector? v)) query-params)
      (json-error 400 "duplicate_query_param" {})
      (handler req))))

(def ^:private exception-middleware
  (exception/create-exception-middleware
   {:muuntaja/decode (fn [_ _] (json-error 400 "malformed_json" {}))
    ::coercion/request-coercion
    (fn [e _]
      (json-error 400 "invalid_request"
                  {:fields (-> e ex-data coercion/encode-error :humanized)}))
    ::exception/default (fn [_ _] (json-error 500 "internal_error" {}))}))

(def ^:private non-blank-str
  [:and :string [:fn {:error/message "must be non-blank"} (fn [s] (not (str/blank? s)))]])

(def ^:private canonical-day-schema
  [:and :string [:fn {:error/message "must be valid YYYY-MM-DD"} hold/canonical-day?]])

(def ^:private hold-create-body
  [:map
   [:hold_id non-blank-str]
   [:vehicle :string]
   [:hub non-blank-str]
   [:day canonical-day-schema]
   [:account_id {:optional true} :string]
   [:weight_g any?]])

(def ^:private hold-action-body
  [:map
   [:hold_id non-blank-str]
   [:vehicle :string]
   [:hub non-blank-str]
   [:day canonical-day-schema]])

(def ^:private preview-body
  [:map
   [:order_id non-blank-str]
   [:created_at canonical-day-schema]
   [:from [:map [:province :string]]]
   [:to [:map [:province :string]]]])

(defn- hub-registry-keys
  "Returns the set of `[vehicle norm-hub]` keys declared across all effective-dated boards
  in `(:capacity-index rules)`."
  [rules]
  (into #{}
        (for [b (seq (:boards (:capacity-index rules)))
              [v field] [[:vehicle/motorbike :motorbike-g]
                         [:vehicle/truck :truck-g]]
              hub (keys (get b field))]
          [v hub])))

(defn- build-hub-registry
  "Returns an immutable persistent map of `[vehicle norm-hub]` -> `(atom (hold/empty-hub-state))`
  for every key from `hub-registry-keys`.

  The registry itself is never mutated after `make-handler` returns, so runtime lookups have
  no registry-write contention. Each `[vehicle norm-hub]` owns an independent atom, so
  commands on different hubs do not share a CAS while same-hub commands serialize on that
  hub's atom. `with-hub` rejects hubs absent from `rules` before lookup, so dynamic runtime
  registration is not required."
  [rules]
  (into {} (map (fn [k] [k (atom (hold/empty-hub-state))])) (hub-registry-keys rules)))

(def ^:private vehicle->wire (set/map-invert domain/wire->vehicle))

(defn- hub-label
  "Returns the wire label `\"<vehicle>:<norm-hub>\"` for a `[vehicle norm-hub]` key."
  [[v hub]]
  (str (vehicle->wire v) ":" hub))

(defn registry-hub-keys
  "Returns every hub with capacity on any board in `rules` as a vector of
  `[vehicle-wire norm-hub]` pairs, sorted. This is the complete set an assignment table
  must cover exactly once."
  [rules]
  (vec (sort (map (fn [[v hub]] [(vehicle->wire v) hub]) (hub-registry-keys rules)))))

(defn assignment-owned-hubs
  "Validates a shared assignment table against the hubs in `rules` and returns the set of
  `[vehicle norm-hub]` keys that `replica-id` owns (possibly empty).

  `table` is `{:replicas [<id> ...] :hubs [{:vehicle <wire> :hub <name> :replica <id>} ...]}`,
  the same table every replica and the load balancer read. Hub names are normalized before
  matching; other row keys (such as a routing key for the balancer) are ignored. Throws
  `ex-info` with `:unknown` (rows with an unknown vehicle or hub, or a replica id not in
  `:replicas`), `:overlaps` (hubs listed more than once, even for one replica) and `:gaps`
  (registry hubs never listed) when any is non-empty. Also throws when `replica-id` is not
  in `:replicas`. A declared replica may own no hub; it then serves only quote previews.
  Validation proves the table is a partition; it does not prove that every deployed
  replica read the same table."
  [rules {:keys [replicas hubs]} replica-id]
  (let [registry (hub-registry-keys rules)
        declared (set replicas)
        keyed (map (fn [{:keys [vehicle hub replica] :as e}]
                     (let [v (get domain/wire->vehicle vehicle)
                           k (when (and v (string? hub)) [v (norm/normalize-name hub)])]
                       (assoc e ::key (when (and (contains? registry k) (contains? declared replica)) k))))
                   hubs)
        unknown (vec (keep (fn [e] (when-not (::key e) (dissoc e ::key))) keyed))
        listed (keep ::key keyed)
        overlaps (vec (sort (keep (fn [[k n]] (when (> (long n) 1) (hub-label k))) (frequencies listed))))
        gaps (vec (sort (map hub-label (set/difference registry (set listed)))))]
    (when (or (seq unknown) (seq overlaps) (seq gaps))
      (throw (ex-info "Invalid hub assignment table: every hub must appear exactly once"
                      {:unknown unknown :overlaps overlaps :gaps gaps})))
    (when-not (contains? declared replica-id)
      (throw (ex-info (str "Replica " (pr-str replica-id) " is not listed in the assignment table")
                      {:replica-id replica-id :replicas replicas})))
    (into #{} (keep (fn [e] (when (= replica-id (:replica e)) (::key e)))) keyed)))

(defn- make-hub-counters
  "Returns `[vehicle norm-hub]` -> `{:attempts LongAdder :commands LongAdder}` for `ks`."
  [ks]
  (into {} (map (fn [k] [k {:attempts (LongAdder.) :commands (LongAdder.)}])) ks))

(defn- swap-command!
  "Applies `cmd` to `hub-a` via `swap!` and returns the winning attempt's result map.
  Uses a thread-local `res-atom` so retries on CAS contention overwrite earlier results.
  Book and release reject a day mismatch inside the same atomic update without changing
  hub state. When `counters` is non-nil, adds one to `:attempts` per update-function call
  and one to `:commands` per completed command, so `attempts - commands` counts CAS retries."
  [hub-a counters policy cap-g cmd]
  (let [res-atom (atom nil)
        ^LongAdder attempts (:attempts counters)
        ^LongAdder commands (:commands counters)]
    (swap! hub-a (fn [st]
                   (when attempts (.increment attempts))
                   (let [existing (when (#{:book-hold :release-hold} (:op cmd))
                                    (get-in st [:holds (:hold-id cmd)]))
                         [next-st r] (if (and existing (not= (:day cmd) (:day existing)))
                                       [st {:status :rejected-conflict :hold-id (:hold-id cmd)}]
                                       (hold/apply-command st policy cap-g cmd))]
                     (reset! res-atom r)
                     next-st)))
    (when commands (.increment commands))
    @res-atom))

(def ^:private invalid-vehicle
  {:status 400 :body {:error "invalid_vehicle" :expected ["motorbike" "truck"]}})

(defn- with-hub
  "Validates vehicle, canonical day, that the capacity board on or before `day` declares
  the hub (a declared hub may have zero whole grams) and, when `owned` is non-nil,
  ownership, then invokes `(f norm-hub cap-g hub-a counters)`. A hub outside `owned`
  answers `421 hub_not_owned` before any state is read."
  [rules {:keys [atoms counters owned]} {:keys [vehicle hub day]} f]
  (if-let [v (get domain/wire->vehicle vehicle)]
    (if-not (hold/canonical-day? day)
      {:status 400 :body {:error "invalid_day" :day day}}
      (let [norm-hub (norm/normalize-name hub)
            k [v norm-hub]
            date (temporal/parse-date day)
            board (temporal/board-on-or-before (:capacity-index rules) date)
            declared? (contains? (if (= v :vehicle/motorbike) (:motorbike-g board) (:truck-g board))
                                 norm-hub)
            cap-g (pricing/daily-capacity-g rules v norm-hub date)]
        (cond
          (not declared?)
          {:status 400 :body {:error "unknown_hub_or_board" :vehicle vehicle :hub norm-hub :day day}}

          (and owned (not (contains? owned k)))
          {:status 421 :body {:error "hub_not_owned" :vehicle vehicle :hub norm-hub}}

          :else
          (if-let [hub-a (get atoms k)]
            (f norm-hub cap-g hub-a (get counters k))
            (throw (ex-info "Hub missing from pre-built registry"
                            {:vehicle v :hub norm-hub :day day}))))))
    invalid-vehicle))

(def ^:private timed-routes
  #{"GET /health" "GET /hub-state" "POST /holds" "POST /holds/book" "POST /holds/release"
    "POST /quote-preview"})

(defn- make-route-histograms
  "Returns route label -> `{:recorder Recorder :total Histogram}` for every timed route plus
  `\"other\"`. Values are nanoseconds with 3 significant digits; both auto-resize."
  []
  (into {} (map (fn [route] [route {:recorder (Recorder. 3) :total (Histogram. 3)}]))
        (conj timed-routes "other")))

(defn- wrap-service-time
  "Records the nanoseconds from Ring handler entry to return into the route's `Recorder`.
  The span includes body reading, validation and the hold command; it excludes Jetty's
  accept and parse queues and the response write. Requests to `/metrics` are not recorded."
  [handler route-hists]
  (fn [{:keys [request-method ^String uri] :as req}]
    (if (= "/metrics" uri)
      (handler req)
      (let [t0 (System/nanoTime)
            resp (handler req)
            label (str (str/upper-case (name request-method)) " " uri)
            ^Recorder rec (:recorder (get route-hists (if (contains? timed-routes label) label "other")))]
        (.recordValue rec (- (System/nanoTime) t0))
        resp))))

(defn- ns->ms [v] (/ (double v) 1e6))

(defn- metrics-snapshot
  "Returns the `/metrics` body: per-route count, mean and p50/p90/p99/p99.9/max in
  milliseconds since the last reset, per-hub `commands`, `attempts` and `retries`,
  `shed_count`, and `interval_ms`. With `reset?`, returns the drained snapshot and starts a
  new interval. Hub counters are summed without a lock, so a command in flight can show an
  attempt without its completion; quiesce load before reading exact retry counts."
  [route-hists hub-counters ^LongAdder shed-counter ^AtomicLong interval-start reset?]
  (locking route-hists
    (let [routes (into (sorted-map)
                       (map (fn [[route {:keys [^Recorder recorder ^Histogram total]}]]
                              (.add total (.getIntervalHistogram recorder))
                              (let [stats {:count (.getTotalCount total)
                                           :mean_ms (ns->ms (.getMean total))
                                           :p50_ms (ns->ms (.getValueAtPercentile total 50.0))
                                           :p90_ms (ns->ms (.getValueAtPercentile total 90.0))
                                           :p99_ms (ns->ms (.getValueAtPercentile total 99.0))
                                           :p999_ms (ns->ms (.getValueAtPercentile total 99.9))
                                           :max_ms (ns->ms (.getMaxValue total))}]
                                (when reset? (.reset total))
                                [route stats])))
                       route-hists)
          hubs (into (sorted-map)
                     (map (fn [[k {:keys [^LongAdder attempts ^LongAdder commands]}]]
                            (let [a (if reset? (.sumThenReset attempts) (.sum attempts))
                                  c (if reset? (.sumThenReset commands) (.sum commands))]
                              [(hub-label k) {:commands c :attempts a :retries (- a c)}])))
                     hub-counters)
          shed (if reset? (.sumThenReset shed-counter) (.sum shed-counter))
          now (System/nanoTime)
          start (if reset? (.getAndSet interval-start now) (.get interval-start))]
      {:routes routes :hubs hubs :shed_count shed :interval_ms (quot (- now start) 1000000)})))

(defn- status->http-code [status]
  (case status
    :held 201
    :booked 200
    :released 200
    :rejected-not-found 404
    (:rejected-invalid-weight :rejected-invalid-day :rejected-invalid-hold-id :rejected-invalid-time) 400
    409))

(defn make-handler
  "Returns a Ring handler over `rules` (from `shell.data/load-rules`) with an immutable
  pre-built hub registry mapping each `[vehicle hub]` across all effective-dated capacity
  boards to its own volatile in-memory atom (no lazy registry creation), server-owned
  monotonic time via `:clock-fn` (zero-arg fn returning monotonic epoch seconds as `long`,
  never milliseconds; defaults to `(make-monotonic-clock)`), and hold `:policy` (default
  `ext.capacity-hold/default-policy`).

  Routes:
  - `POST /holds`: request a hold (`201` held, `409` conflict/no-capacity/account-cap, `400` invalid)
  - `POST /holds/book`: book a held reservation (`200` booked, `404` not found, `409` rejected)
  - `POST /holds/release`: release a held reservation (`200` released, `404` not found, `409` rejected)
    Book and release require the stored hold's day; a mismatch returns `409` without mutation.
  - `GET /hub-state`: return capacity, confirmed, active-held, and remaining grams
  - `POST /quote-preview`: evaluate an order via `core.pricing/evaluate-order` without mutating holds
  - `GET /health`: `200 {\"status\":\"ok\"}` for load-balancer readiness; always served
  - `GET /metrics` and `DELETE /metrics`: only with `:metrics? true` (default `false`, since
    recording costs a clock read per request and a counter add per `swap!` attempt). `GET`
    reads per-route service time and per-hub `commands`/`attempts`/`retries` since the last
    reset; `DELETE` returns that snapshot and starts a new interval. See `metrics-snapshot`.

  Ownership: with `:assignment` (the shared table; see `assignment-owned-hubs`) and
  `:replica-id`, hold and hub-state requests for hubs this replica does not own answer
  `421 hub_not_owned`. Quote previews read no hold state and are served everywhere. Pass
  both options or neither; the table is validated before the handler is built.

  `:max-in-flight` defaults to nil (disabled). A positive integer enables non-blocking
  admission; excess requests receive 503 before their body or hub state is read.

  Enforces `max-body-bytes`, strict JSON UTF-8 without BOM on POST, duplicate query-param
  rejection, `X-Hold-Durability: volatile-in-memory` on every response, and a catch-all
  `500` `internal_error` wrapper."
  [rules {:keys [policy clock-fn metrics? assignment replica-id max-in-flight]
          :or {policy hold/default-policy}}]
  (when (not= (nil? assignment) (nil? replica-id))
    (throw (ex-info "Pass :assignment and :replica-id together, or neither"
                    {:assignment? (some? assignment) :replica-id replica-id})))
  (when (and (some? max-in-flight)
             (not (and (integer? max-in-flight) (<= 1 max-in-flight Integer/MAX_VALUE))))
    (throw (ex-info ":max-in-flight must be a positive integer"
                    {:max-in-flight max-in-flight})))
  (let [clock (or clock-fn (make-monotonic-clock))
        hub-atoms (build-hub-registry rules)
        route-hists (when metrics? (make-route-histograms))
        hub-counters (when metrics? (make-hub-counters (keys hub-atoms)))
        shed-counter (when metrics? (LongAdder.))
        in-flight-sem (when max-in-flight (Semaphore. (int max-in-flight)))
        interval-start (AtomicLong. (System/nanoTime))
        hubs {:atoms hub-atoms
              :counters hub-counters
              :owned (when assignment (assignment-owned-hubs rules assignment replica-id))}
        route-resolver (routes/make-route-resolver (:adjacency rules))
        run-action (fn [{:keys [hold_id day] :as b} op]
                     (with-hub rules hubs b
                       (fn [_ cap-g a counters]
                         (let [now-s (long (clock))
                               r (swap-command! a counters policy cap-g
                                                {:op op :hold-id hold_id :day day :now-epoch-s now-s})]
                           {:status (status->http-code (:status r))
                            :body {:status (name (:status r)) :hold_id (:hold-id r)}}))))
        metrics-routes (when metrics?
                         [["/metrics"
                           {:get {:handler (fn [_] {:status 200
                                                    :body (metrics-snapshot route-hists hub-counters shed-counter interval-start false)})}
                            :delete {:handler (fn [_] {:status 200
                                                       :body (metrics-snapshot route-hists hub-counters shed-counter interval-start true)})}}]])]
    (cond-> (ring/ring-handler
             (ring/router
              (into
               [["/health" {:get {:handler (fn [_] {:status 200 :body {:status "ok"}})}}]
                ["/holds"
                {:post {:parameters {:body hold-create-body}
                        :handler
                        (fn [{{b :body} :parameters}]
                          (with-hub rules hubs b
                            (fn [_ cap-g a counters]
                              (if-let [wg (norm/parse-pos-whole (:weight_g b))]
                                (let [now-s (long (clock))
                                      r (swap-command! a counters policy cap-g
                                                       {:op :request-hold
                                                        :hold-id (:hold_id b)
                                                        :account-id (or (:account_id b) "anon")
                                                        :day (:day b)
                                                        :weight-g wg
                                                        :now-epoch-s now-s})
                                      code (status->http-code (:status r))]
                                  {:status code
                                   :body (cond-> {:status (name (:status r)) :hold_id (:hold-id r)}
                                           (:expires-at r) (assoc :expires_at (:expires-at r)))})
                                {:status 400 :body {:error "invalid_weight_g"
                                                    :message "weight_g must be a positive whole number"}}))))}}]
               ["/holds/book"
                {:post {:parameters {:body hold-action-body}
                        :handler (fn [req] (run-action (-> req :parameters :body) :book-hold))}}]
               ["/holds/release"
                {:post {:parameters {:body hold-action-body}
                        :handler (fn [req] (run-action (-> req :parameters :body) :release-hold))}}]
               ["/hub-state"
                {:get {:parameters {:query [:map
                                            [:vehicle :string]
                                            [:hub non-blank-str]
                                            [:day canonical-day-schema]]}
                       :handler
                       (fn [{{q :query} :parameters}]
                         (with-hub rules hubs q
                           (fn [norm-hub cap-g a _]
                             (let [now-s (long (clock))
                                   eff (hold/effective-cap-g policy cap-g)
                                   st @a
                                   conf (hold/confirmed-weight-g st (:day q))
                                   held (hold/active-held-weight-g st (:day q) now-s)]
                               {:status 200
                                :body {:vehicle (:vehicle q)
                                       :hub norm-hub
                                       :day (:day q)
                                       :capacity_g cap-g
                                       :effective_capacity_g eff
                                       :confirmed_g conf
                                       :active_held_g held
                                       :remaining_g (- eff conf held)
                                       :durability durability-header}}))))}}]
           ["/quote-preview"
            {:post {:parameters {:body preview-body}
                    :handler
                    (fn [{raw :body-params}]
                      (let [order (norm/parse-order raw)
                            r (pricing/evaluate-order rules order route-resolver)]
                        {:status 200
                         :body (if (= :rejected (:status r))
                                 {:status "rejected"
                                  :order_id (:order-id order)
                                  :reason (get domain/reason->wire (:reason r))}
                                 {:status "preview"
                                  :order_id (:order-id order)
                                  :lane (get domain/lane->wire (:lane r))
                                  :total (:vnd (:total r))})}))}}]]
               metrics-routes)
              {:data {:coercion rcm/coercion
                      :muuntaja muuntaja-instance
                      :middleware [parameters/parameters-middleware
                                   wrap-reject-duplicate-query-params
                                   muuntaja/format-negotiate-middleware
                                   muuntaja/format-response-middleware
                                   exception-middleware
                                   muuntaja/format-request-middleware
                                   rrc/coerce-request-middleware]}})
             (ring/create-default-handler
              {:not-found (constantly (json-error 404 "not_found" {}))
               :method-not-allowed (constantly (json-error 405 "method_not_allowed" {}))
               :not-acceptable (constantly (json-error 406 "not_acceptable" {}))}))
      true (wrap-durability-header)
      true (wrap-strict-json-and-size)
      max-in-flight (wrap-in-flight-limit in-flight-sem (int max-in-flight) shed-counter)
      true (wrap-catch-throwable)
      metrics? (wrap-service-time route-hists))))

(defn start-server!
  "Starts a non-blocking Jetty 12 HTTP server on `127.0.0.1` at `port` (`0` picks an
  ephemeral port) using Java virtual threads, connector `idle-timeout-ms` (default
  `10000` ms), and `StatisticsHandler` with `stop-timeout-ms` (default `5000` ms) for
  graceful drain on stop. Passes `opts` (`:policy`, `:clock-fn`, `:metrics?`, `:assignment`,
  `:replica-id`, `:max-in-flight`) to `make-handler`.
  Returns `{:server ^Server :port int}`. Caller is responsible for calling `stop-server!`."
  [rules {:keys [port idle-timeout-ms stop-timeout-ms]
          :or {port 0 idle-timeout-ms 10000 stop-timeout-ms 5000}
          :as opts}]
  (let [pool (doto (QueuedThreadPool.)
               (.setVirtualThreadsExecutor (VirtualThreads/getDefaultVirtualThreadsExecutor)))
        configurator (fn [^Server server]
                       (let [stats (StatisticsHandler.)]
                         (.setHandler stats (.getHandler server))
                         (.setHandler server stats)
                         (.setStopTimeout server (long stop-timeout-ms))
                         (doseq [^ServerConnector conn (.getConnectors server)]
                           (.setIdleTimeout conn (long idle-timeout-ms)))))
        ^Server server (jetty/run-jetty (make-handler rules opts)
                                        {:host "127.0.0.1"
                                         :port port
                                         :join? false
                                         :thread-pool pool
                                         :configurator configurator})]
    {:server server
     :port (.getLocalPort ^ServerConnector (first (.getConnectors server)))}))

(defn stop-server!
  "Drains in-flight requests up to `stop-timeout-ms` and stops the Jetty `server`
  returned by `start-server!`. No-op when `:server` is `nil`."
  [{:keys [^Server server]}]
  (when server
    (.stop server)))

(defn run-demo!
  "Loads baseline rules from `data-dir`, starts a loopback Jetty 12 server on an ephemeral
  port, runs a 16-shop concurrent last-room race against the first motorbike hub/day in
  `rules`, books the first winning hold, queries `/hub-state`, prints the observed summary
  to stdout, and stops the server in `finally`. Prints counts only; does not assert."
  [data-dir]
  (let [rules (data/load-rules data-dir)
        first-board (first (:boards (:capacity-index rules)))
        demo-day (str (:effective-from first-board))
        [demo-hub demo-cap] (first (:motorbike-g first-board))
        srv (start-server! rules {:port 0})
        base (str "http://127.0.0.1:" (:port srv))
        mapper (json/object-mapper {:decode-key-fn true})
        client (-> (HttpClient/newBuilder)
                   (.version HttpClient$Version/HTTP_1_1)
                   (.connectTimeout (Duration/ofSeconds 5))
                   (.build))
        post! (fn [path m]
                (let [req (-> (HttpRequest/newBuilder (URI/create (str base path)))
                              (.timeout (Duration/ofSeconds 5))
                              (.header "Content-Type" "application/json")
                              (.POST (HttpRequest$BodyPublishers/ofString (json/write-value-as-string m)))
                              (.build))
                      ^HttpResponse resp (.send client req (HttpResponse$BodyHandlers/ofString))]
                  {:status (.statusCode resp)
                   :body (json/read-value (.body resp) mapper)}))]
    (try
      (let [latch (CountDownLatch. 1)
            pool (Executors/newVirtualThreadPerTaskExecutor)
            futs (mapv (fn [i]
                         (.submit pool ^Callable
                                  (fn []
                                    (.await latch)
                                    (post! "/holds"
                                           {:hold_id (str "demo-race-" i)
                                            :account_id (str "shop-" i)
                                            :vehicle "motorbike"
                                            :hub demo-hub
                                            :day demo-day
                                            :weight_g demo-cap}))))
                       (range 16))
            _ (.countDown latch)
            results (mapv #(.get ^Future %) futs)
            _ (.shutdown pool)
            winners (filter #(= 201 (:status %)) results)
            conflicts (filter #(= 409 (:status %)) results)
            winner-id (:hold_id (:body (first winners)))
            book-res (post! "/holds/book" {:hold_id winner-id :vehicle "motorbike"
                                           :hub demo-hub :day demo-day})
            state-req (-> (HttpRequest/newBuilder
                           (URI/create (str base "/hub-state?vehicle=motorbike&hub="
                                            (java.net.URLEncoder/encode ^String demo-hub "UTF-8")
                                            "&day=" demo-day)))
                          (.GET) (.build))
            state-body (json/read-value (.body (.send client state-req (HttpResponse$BodyHandlers/ofString))) mapper)]
        (println (format "Jetty 12 capacity-hold last-room race (16 shops x %d g on %s %s): winners=%d conflicts=%d book=%d confirmed_g=%d remaining_g=%d durability=%s"
                         demo-cap demo-hub demo-day (count winners) (count conflicts) (:status book-res)
                         (:confirmed_g state-body) (:remaining_g state-body) (:durability state-body))))
      (finally
        (stop-server! srv)))))

(def ^:private usage
  (str "Usage: clojure -M:ext-http -m last-minute.coding-challenge-4.ext.http-ring "
       "demo [data-dir] | serve [port] [data-dir] [--metrics] [--assignment <file> --replica-id <id>] [--max-in-flight <n>]"))

(defn parse-serve-args
  "Parses `serve` arguments into `{:port :data-dir :metrics? :assignment-path :replica-id :max-in-flight}`.
  Positional `port` (default `8080`) and `data-dir` (default `\"../data\"`) keep their
  historical meaning. `--metrics` enables `/metrics`. `--assignment <file>` and
  `--replica-id <id>` must appear together. `--max-in-flight <n>` enables opt-in
  concurrency shedding (positive integer). Throws `ex-info` for an unknown flag, a flag
  without its value, a third positional argument, invalid `--max-in-flight`, or only one of
  the ownership flags."
  [args]
  (loop [[a & more :as xs] args
         positional []
         opts {:metrics? false :assignment-path nil :replica-id nil :max-in-flight nil}]
    (cond
      (empty? xs)
      (let [[port data-dir & extra] positional]
        (when (seq extra)
          (throw (ex-info "Too many positional arguments" {:extra extra})))
        (when (not= (nil? (:assignment-path opts)) (nil? (:replica-id opts)))
          (throw (ex-info "Pass --assignment and --replica-id together" opts)))
        (assoc opts :port (if port (Integer/parseInt port) 8080) :data-dir (or data-dir "../data")))

      (= "--metrics" a) (recur more positional (assoc opts :metrics? true))

      (= "--max-in-flight" a)
      (if (seq more)
        (let [raw (first more)
              n (try (Integer/parseInt raw) (catch NumberFormatException _ nil))]
          (if (and n (pos? n))
            (recur (rest more) positional (assoc opts :max-in-flight n))
            (throw (ex-info "--max-in-flight must be a positive integer" {:value raw}))))
        (throw (ex-info "--max-in-flight needs a value" {:flag a})))

      (#{"--assignment" "--replica-id"} a)
      (if (seq more)
        (recur (rest more) positional
               (assoc opts (if (= "--assignment" a) :assignment-path :replica-id) (first more)))
        (throw (ex-info (str a " needs a value") {:flag a})))

      (str/starts-with? a "--") (throw (ex-info (str "Unknown flag " a) {:flag a}))

      :else (recur more (conj positional a) opts))))

(defn -main
  "CLI entrypoint for the capacity-hold HTTP adapter.
  Supports `\"demo\" [data-dir]` (runs `run-demo!` and calls `shutdown-agents`) and
  `\"serve\" [port] [data-dir] [flags]` (see `parse-serve-args`; binds `127.0.0.1:port` and
  blocks indefinitely on `@(promise)`). An assignment file is a JSON array of
  `{\"vehicle\", \"hub\", \"replica\"}` objects, validated by `assignment-owned-hubs` before
  the server binds. Prints usage and exits with status 2 for bad arguments or any other `cmd`."
  [& [cmd & args]]
  (case cmd
    "demo" (do (run-demo! (or (first args) "../data")) (shutdown-agents))
    "serve" (let [{:keys [port data-dir metrics? assignment-path replica-id max-in-flight]}
                  (try (parse-serve-args args)
                       (catch Exception e
                         (println (str "error: " (ex-message e)))
                         (println usage)
                         (System/exit 2)))
                  rules (data/load-rules data-dir)
                  assignment (when assignment-path
                               (json/read-value (io/file assignment-path)
                                                (json/object-mapper {:decode-key-fn true})))
                  srv (start-server! rules {:port port :metrics? metrics?
                                            :assignment assignment :replica-id replica-id
                                            :max-in-flight max-in-flight})]
              (println (str "capacity-hold Jetty 12 server listening on http://127.0.0.1:" (:port srv)
                            " (volatile-in-memory"
                            (when metrics? ", metrics")
                            (when replica-id (str ", replica " replica-id))
                            (when max-in-flight (str ", max-in-flight " max-in-flight))
                            ")"))
              @(promise))
    (do (println usage)
        (System/exit 2))))
