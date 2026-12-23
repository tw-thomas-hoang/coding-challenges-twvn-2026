;; Scene 1: 1,000,000-order stream, merger day, duplicate replay, and scaling to 20M.
;; Aliases:      -A:test:ext-http (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.01-one-million), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 2 seconds per form (5d streams 100,000 rows in ~1 second)
;; Outputs:      sections 1-4 recorded against a283444 (committed in bf8b2bd);
;;               section 5 recorded against bfa99c5 (race timings vary slightly per run)

(ns last-minute.coding-challenge-4.dev.demo.scratch.01-one-million
  "Scene 1 scratchpad illustrating ADR 0006 (one writer and ordered output) and ADR 0007 (from 1M to 20M orders)."
  (:require [clojure.java.io :as io]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.dispatch-state :as ds]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.pricing :as pricing]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as sdata])
  (:import [java.io ByteArrayInputStream]
           [java.time LocalDate]
           [java.util.concurrent CountDownLatch TimeUnit]
           [java.util.zip GZIPInputStream]))

(comment
  ;; 1. RECALL: brief rules and streaming contract.
  ;; Acceptance Criterion 8 (duplicate replay, ../README.md:211):
  ;;   "When an order_id was already seen in this run, quoted or rejected, print its
  ;;    first output line again with duplicate: true, even if the rest of the order is
  ;;    different. A duplicate takes no capacity."
  ;; Acceptance Criterion 9 (throughput, ../README.md:212):
  ;;   "On the 11.11 sale day the shops send 1,000,000 orders.
  ;;    ./run.sh load/data < load/orders-1m.jsonl must finish in under 60 seconds."
  ;; Acceptance Criteria 6 & 7 (merger day, ../README.md:103,114-115):
  ;;   "The merger date is the effective_from of mapping.csv."
  ;;   "Old orders keep their price." / "Old addresses still work."
  {:fn       'dispatch/dispatch-order!
   :args     '[rules state parsed-order]
   :output   '{:order_id str :status "quoted|rejected" :lane str :chargeable_g int
               :base int :surcharge int :total int :distance_km int-or-nil
               :pickup_date "YYYY-MM-DD" :promised_date "YYYY-MM-DD"
               :duplicate bool :reason str-or-nil}
   :glossary {:chargeable-weight "max(actual weight_g, ceil(L*W*H / 5))"
              :pickup-slip       "when a hub is full on order day, pickup moves to the next day with room"
              :duplicate         "a repeated order_id in the same run; replays first output, books 0 g"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:fn dispatch/dispatch-order!, :args [rules state parsed-order], :output {...}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: stream the first 10,000 rows from ../load/orders-1m.jsonl.gz with clojure.core.
  ;; Scope: all numbers below describe the first 10,000 rows only (not all 1,000,000).
  ;; Note: every sampled row is dated 2025-11-11 (after both transitions), so this file cannot show a pre-merger slip.
  ;; Quality finding: 49 rows in the 10,000-row sample have weight_g = 0 (triggers BAD_WEIGHT).
  ;; with-open + line-seq = scoped close + lazy line stream (realize inside scope; closes on block exit).
  ;;   C#: using var r = new StreamReader(...); + IEnumerable<string>.  Go: defer r.Close() (function-scoped, not block) + bufio.Scanner.
  (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
              r  (io/reader gz)]
    ;; into + comp = fused transducer pipeline with no intermediate collections allocated.
    ;;   C#: xs.Take(10000).Select(f).ToList() (LINQ iterator).  Go: single for loop appending to a slice (no built-in transducer).
    (let [rows (into [] (comp (take 10000) (map json/read-value)) (line-seq r))
          ws   (sort (map #(get % "weight_g") rows))
          ids  (map #(get % "order_id") rows)]
      {:sample-rows    (count rows)
       :unique-ids     (count (set ids))
       :duplicates     (- (count rows) (count (set ids)))
       ;; frequencies = count occurrences into an immutable map.
       ;;   C#: xs.GroupBy(f).ToDictionary(g => g.Key, g => g.Count()).  Go: for _, x := range xs { m[k]++ } (mutates map).
       :dates          (frequencies (map #(get % "created_at") rows))
       :weight-g-stats {:min (first ws) :median (nth ws 5000) :max (last ws)}
       :with-dims      (count (filter #(contains? % "length_cm") rows))
       :zero-weight    (count (filter #(zero? (get % "weight_g" -1)) rows))}))
  ;; => (baseline a283444, committed in bf8b2bd) {:sample-rows 10000, :unique-ids 9580, :duplicates 420, :dates {"2025-11-11" 10000}, :weight-g-stats {:min 0, :median 2505, :max 5000}, :with-dims 1981, :zero-weight 49}

  ;; Inspect 3 sample rows from the start of ../load/orders-1m.jsonl.gz.
  (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
              r  (io/reader gz)]
    (into [] (comp (take 3) (map json/read-value)) (line-seq r)))
  ;; => (baseline a283444, committed in bf8b2bd) [{"order_id" "sale-0000001", "created_at" "2025-11-11", "weight_g" 1882, "from" {"ward" "Tân Phú", "district" "Đồng Xoài", "province" "Bình Phước"}, "to" {"ward" "Hàng Đào", "district" "Hoàn Kiếm", "province" "Hà Nội"}, "length_cm" 37, "width_cm" 10, "height_cm" 7} ...]

  ;; Quality check on the 10,000-row sample: do any repeated order_ids change their payload?
  (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
              r  (io/reader gz)]
    (let [rows  (into [] (comp (take 10000) (map json/read-value)) (line-seq r))
          ;; group-by = partition items into an immutable {key -> [items]} map.
          ;;   C#: xs.GroupBy(keyFn) (deferred IGrouping).  Go: map[K][]V built in a loop (no stdlib GroupBy).
          dups  (filter #(> (count (val %)) 1) (group-by #(get % "order_id") rows))]
      {:sample-rows         10000
       :duplicate-id-groups (count dups)
       :changed-payloads    (count (filter #(> (count (set (val %))) 1) dups))
       :example-dup-id      (key (first dups))}))
  ;; => (baseline a283444, committed in bf8b2bd) {:sample-rows 10000, :duplicate-id-groups 405, :changed-payloads 0, :example-dup-id "sale-0005539"}

  ;; Same data outside the JVM with Babashka (run from last_minute/):
  ;;   mise exec -- bb -e '(with-open [r (clojure.java.io/reader (java.util.zip.GZIPInputStream. (clojure.java.io/input-stream "../load/orders-1m.jsonl.gz")))] (let [rows (into [] (comp (take 10000) (map #(cheshire.core/parse-string % true))) (line-seq r))] {:rows (count rows) :dups (- (count rows) (count (set (map :order_id rows)))) :dates (frequencies (map :created_at rows))}))'
  ;; => (baseline a283444, committed in bf8b2bd) {:rows 10000, :dups 420, :dates {"2025-11-11" 10000}}

  ;; 3. PICK ONE ROW: quote row 1 from ../load/orders-1m.jsonl.gz against ../load/data.
  ;; same data, same REPL, now the production function
  ;; Why: row 1 is a real 2025-11-11 sale order (post-merger and post-distance-rule).
  ;; Prediction: returns status "quoted", duplicate false, non-nil distance_km, pickup_date "2025-11-11".
  (let [rules  (sdata/load-rules "../load/data")
        state  (dispatch/make-stream-state rules)
        mapper (json/object-mapper {:decode-key-fn true})
        raw    (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
                           r  (io/reader gz)]
                 (json/read-value (first (line-seq r)) mapper))]
    (dispatch/dispatch-order! rules state (norm/parse-order raw)))
  ;; => (baseline a283444, committed in bf8b2bd) {:duplicate false, :chargeable_g 1882, :lane "CROSS_REGION", :pickup_date "2025-11-11", :reason nil, :total 53000, :order_id "sale-0000001", :status "quoted", :promised_date "2025-11-17", :distance_km 1515, :base 50000, :surcharge 3000}

  ;; 4. CHANGE ONE THING: resend row 1 with 10x weight (changed payload) and verify full replay equality.
  ;; Prediction: retry equals (assoc first-q :duplicate true) across every field.
  (let [rules   (sdata/load-rules "../load/data")
        state   (dispatch/make-stream-state rules)
        mapper  (json/object-mapper {:decode-key-fn true})
        raw     (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
                            r  (io/reader gz)]
                  (json/read-value (first (line-seq r)) mapper))
        first-q (dispatch/dispatch-order! rules state (norm/parse-order raw))
        ;; persistent map (update / assoc) = returns a new map sharing structure; original stays unchanged.
        ;;   C#: ImmutableDictionary.SetItem / record with { ... }.  Go: maps are mutable references; must maps.Clone first.
        retry-q (dispatch/dispatch-order! rules state
                                          (norm/parse-order (update raw :weight_g * 10)))]
    {:exact-replay? (= retry-q (assoc first-q :duplicate true))
     :duplicate     [(:duplicate first-q) (:duplicate retry-q)]})
  ;; => (baseline a283444, committed in bf8b2bd) {:exact-replay? true, :duplicate [false true]}

  ;; Optional check on ../data (20 kg Bình Dương hub on 2025-06-30) through the production writer:
  ;; Proves a duplicate takes 0 g (all 3 stay on 2025-06-30), while a distinct 15 kg order C slips across merger day to 2025-07-01.
  (let [rules (sdata/load-rules "../data")
        base  {:created_at "2025-06-30"
               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
               :to   {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}}
        run   (fn [orders]
                (let [state (dispatch/make-stream-state rules)]
                  (mapv #(:pickup_date (dispatch/dispatch-order! rules state (norm/parse-order %))) orders)))]
    {:with-duplicate (run [(assoc base :order_id "A" :weight_g 15000)
                           (assoc base :order_id "A" :weight_g 15000)
                           (assoc base :order_id "B" :weight_g 5000)])
     :with-new-id    (run [(assoc base :order_id "A" :weight_g 15000)
                           (assoc base :order_id "C" :weight_g 15000)
                           (assoc base :order_id "B" :weight_g 5000)])})
  ;; => (baseline a283444, committed in bf8b2bd) {:with-duplicate ["2025-06-30" "2025-06-30" "2025-06-30"], :with-new-id ["2025-06-30" "2025-07-01" "2025-06-30"]}

  ;; 5. SCALE TO 20M: what keeps it correct, and what breaks when you add machines.
  ;; Source paths below live under src/last_minute/coding_challenge_4/ unless noted.
  ;; Mechanism                                    | What it prevents                                                    | Where in repo
  ;; ---------------------------------------------|---------------------------------------------------------------------|--------------------------------------------------
  ;; Immutable values                             | Torn reads; gives one stable snapshot of a value                    | ext/capacity_hold.clj:51-68,175-248
  ;; One writer (serial loop)                     | Races and arrival-order inversion                                   | shell/stream.clj:73-92, core/dispatch.clj:62-104
  ;; swap! on one hub atom                        | Lost updates on one hub inside one JVM                              | ext/http_ring.clj:245-255,309-324
  ;; Replicated durable log + single-owner        | Losing acknowledged orders on host loss (a local log dies with the  | docs/decisions/0007-from-1m-to-20m-orders.md:46-50
  ;; takeover (not built)                         | host; acknowledgement timing is part of the failure contract)       |

  ;; 5a. Updating a shared value: can two threads double-book an immutable hub map?
  ;; Spike probe: dev/spikes/scale-ownership-counterexamples/src/scale_ownership/c1.clj
  ;; Terms: atom (holder for a changing value), reset! (replace it unconditionally),
  ;; swap! (retry an update function against the current value until it wins).
  ;; Prediction: publishing with reset! grants two 60 kg holds on a 60 kg hub (only one survives);
  ;; running the same race through http/make-handler (swap! on one hub atom) grants one 201 and rejects one 409.
  (let [rules  (sdata/load-rules "../data")
        mapper (json/object-mapper {:decode-key-fn true})
        ;; atom = thread-safe reference cell holding one immutable value (uncoordinated single-identity state).
        ;;   C#: Interlocked.CompareExchange on an immutable ref.  Go: atomic.Pointer[T] (channels are not the model here).
        a      (atom (hold/empty-hub-state))
        ;; CountDownLatch = one-shot barrier releasing waiting threads when count hits zero.
        ;;   C#: CountdownEvent (Signal / Wait).  Go: sync.WaitGroup (Done / Wait) or closing a broadcast chan struct{}.
        both   (CountDownLatch. 2)
        ;; future + deref/@ = run on a JVM thread pool; @ blocks for result (rethrows failures on deref).
        ;;   C#: Task.Run(...) + task.Result / await.  Go: go func() + 1-slot chan (goroutines are lighter than JVM threads).
        reset-answers (mapv deref
                            (mapv (fn [id]
                                    (future
                                      (let [[nst ans] (hold/apply-command @a hold/default-policy 60000
                                                                          {:op :request-hold :hold-id id :account-id id
                                                                           :day "2025-06-01" :weight-g 60000 :now-epoch-s 1000})]
                                        (.countDown both) (.await both 5 TimeUnit/SECONDS)
                                        ;; reset! = unconditional overwrite (loses concurrent updates); swap! (inside handler below) = CAS retry loop (must be pure).
                                        ;;   C#: Interlocked.Exchange (reset!) vs ImmutableInterlocked.Update (swap!).  Go: atomic.Pointer.Store vs CompareAndSwap loop.
                                        (reset! a nst) (:status ans))))
                                  ["A" "B"]))
        h      (http/make-handler rules {:clock-fn (constantly 1000)})
        start  (CountDownLatch. 1)
        post   (fn [id]
                 (let [bs (.getBytes (json/write-value-as-string
                                      {:vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-06-01"
                                       :hold_id id :account_id id :weight_g 60000}) "UTF-8")
                       r  (h {:request-method :post :uri "/holds"
                              :headers {"content-type" "application/json"} :body (ByteArrayInputStream. bs)})]
                   [(:status r) (:status (json/read-value (:body r) mapper))]))
        futs   (mapv (fn [id] (future (.await start 5 TimeUnit/SECONDS) (post id))) ["A" "B"])]
    (.countDown start)
    {:immutable-with-reset! {:answers reset-answers :stored-active-g (hold/active-held-weight-g @a "2025-06-01" 1000)}
     :real-handler-swap!    (frequencies (mapv deref futs))})
  ;; => (bfa99c5) {:immutable-with-reset! {:answers [:held :held], :stored-active-g 60000}, :real-handler-swap! {[201 "held"] 1, [409 "rejected-no-capacity"] 1}}
  ;; Means: immutable values preserve a snapshot; swap! prevents lost updates on one hub; the baseline intake-ordered loop preserves arrival order.

  ;; 5b. Wrong partition key (the field used to pick which replica handles an order):
  ;; Spike probe: dev/spikes/scale-ownership-counterexamples/src/scale_ownership/c2.clj
  ;; Independent-state simulation in one JVM using real dispatch/dispatch-order!.
  ;; Prediction: hub-keyed partition books both changed-hub retries (15 kg each); pre-merger province
  ;; partition books 95,000 g onto Hồ Chí Minh's 80,000 g 2025-07-01 cap while one writer slips hcmc-1 to 2025-07-02.
  (let [rules  (sdata/load-rules "../data")
        bd     {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
        hn     {:ward "Hàng Bạc" :district "Hoàn Kiếm" :province "Hà Nội"}
        hcm    {:ward "Sài Gòn" :province "Hồ Chí Minh"}
        ord    (fn [id addr day w] (norm/parse-order {:order_id id :created_at day :weight_g w :from addr :to addr}))
        d0630  (LocalDate/parse "2025-06-30")
        d0701  (LocalDate/parse "2025-07-01")
        p-bd   (dispatch/make-stream-state rules)
        p-hn   (dispatch/make-stream-state rules)
        q1     (dispatch/dispatch-order! rules p-bd (ord "dup-1" bd "2025-06-30" 15000))
        q2     (dispatch/dispatch-order! rules p-hn (ord "dup-1" hn "2025-06-30" 15000))
        sw1    (dispatch/make-stream-state rules)
        sq1    (dispatch/dispatch-order! rules sw1 (ord "dup-1" bd "2025-06-30" 15000))
        sq2    (dispatch/dispatch-order! rules sw1 (ord "dup-1" hn "2025-06-30" 15000))
        m-bd   (dispatch/make-stream-state rules)
        m-hcm  (dispatch/make-stream-state rules)
        _      (dispatch/dispatch-order! rules m-bd (ord "bd-1" bd "2025-06-30" 15000))
        mbd2   (dispatch/dispatch-order! rules m-bd (ord "bd-2" bd "2025-06-30" 15000))
        mhcm1  (dispatch/dispatch-order! rules m-hcm (ord "hcmc-1" hcm "2025-07-01" 80000))
        sw2    (dispatch/make-stream-state rules)
        _      (dispatch/dispatch-order! rules sw2 (ord "bd-1" bd "2025-06-30" 15000))
        sbd2   (dispatch/dispatch-order! rules sw2 (ord "bd-2" bd "2025-06-30" 15000))
        shcm1  (dispatch/dispatch-order! rules sw2 (ord "hcmc-1" hcm "2025-07-01" 80000))]
    {:hub-partition-dup {:dups          [(:duplicate q1) (:duplicate q2)]
                         :statuses      [(:status q1) (:status q2)]
                         :booked-bd-hn  [(ds/used-weight (:capacity-book p-bd) :motorbike "bình dương" d0630)
                                         (ds/used-weight (:capacity-book p-hn) :motorbike "hà nội" d0630)]
                         :single-writer {:dups [(:duplicate sq1) (:duplicate sq2)]
                                         :booked-hn (ds/used-weight (:capacity-book sw1) :motorbike "hà nội" d0630)}}
     :pre-merger-split  {:split-pickups       [(:pickup_date mbd2) (:pickup_date mhcm1)]
                         :split-hcm-07-01-g   (+ (ds/used-weight (:capacity-book m-bd) :motorbike "hồ chí minh" d0701)
                                                 (ds/used-weight (:capacity-book m-hcm) :motorbike "hồ chí minh" d0701))
                         :hcm-07-01-cap-g     (pricing/daily-capacity-g rules :vehicle/motorbike "hồ chí minh" d0701)
                         :single-writer-picks [(:pickup_date sbd2) (:pickup_date shcm1)]}})
  ;; => (bfa99c5) {:hub-partition-dup {:dups [false false], :statuses ["quoted" "quoted"], :booked-bd-hn [15000 15000], :single-writer {:dups [false true], :booked-hn 0}}, :pre-merger-split {:split-pickups ["2025-07-01" "2025-07-01"], :split-hcm-07-01-g 95000, :hcm-07-01-cap-g 80000, :single-writer-picks ["2025-07-01" "2025-07-02"]}}
  ;; Means: safe partitioning requires deduplicating by order_id first, then owning each hub by its post-merger key.

  ;; 5c. Storage seam: can you just swap the mutable maps for a database without changing dispatch?
  ;; Spike probe: dev/spikes/scale-ownership-counterexamples/src/scale_ownership/c3.clj
  ;; Injected write failure in one JVM (models a crash between separate writes, not a killed process or live database).
  ;; Prediction: if SeenOrders fails after record-weight! succeeds, retrying the same order_id sees
  ;; :duplicate false and books 20,000 g instead of 10,000 g.
  ;; Takeover note: multi-host failover also needs an epoch (owner version number) and fencing (the store
  ;; rejecting writes from older epochs); see docs/decisions/0007-from-1m-to-20m-orders.md:46-50.
  (let [rules  (sdata/load-rules "../data")
        cap    (ds/make-capacity-book)
        real-s (ds/make-seen-orders)
        fail?  (atom true)
        ;; reify = anonymous object implementing a protocol (interface) in place, closing over locals.
        ;;   C#: small class implementing an interface (no inline anonymous class).  Go: struct satisfying an interface (no inline closure type).
        flaky  (reify ds/SeenOrders
                 (lookup-first [_ id] (ds/lookup-first real-s id))
                 (remember-first! [_ id res]
                   (if @fail?
                     ;; ex-info + try/catch = structured exception carrying a data map (unlike Go's returned error values).
                     ;;   C#: throw new Exception(...) + try/catch.  Go: return fmt.Errorf(...) (panic/recover is not for normal errors).
                     (do (reset! fail? false) (throw (ex-info "Simulated crash after record-weight!" {:id id})))
                     (ds/remember-first! real-s id res))))
        st     (dispatch/make-stream-state rules cap flaky)
        order  (norm/parse-order {:order_id "crash-1" :created_at "2025-06-30" :weight_g 10000
                                  :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                                  :to   {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
        err    (try (dispatch/dispatch-order! rules st order) nil (catch Exception e (ex-message e)))
        retry  (dispatch/dispatch-order! rules st order)]
    {:first-error err :retry-duplicate? (:duplicate retry)
     :booked-g    (ds/used-weight cap :motorbike "bình dương" (LocalDate/parse "2025-06-30"))
     :expected-g  10000})
  ;; => (bfa99c5) {:first-error "Simulated crash after record-weight!", :retry-duplicate? false, :booked-g 20000, :expected-g 10000}
  ;; Means: pure pricing stays the same, but durable storage must commit capacity and first-seen ID together atomically.

  ;; 5d. Is 20M orders/day a throughput problem, or a skew, memory, and failover problem?
  ;; Spike probe: dev/spikes/scale-ownership-counterexamples/src/scale_ownership/c4.clj
  ;; Single-JVM prefix (100,000 rows from ../load/orders-1m.jsonl.gz; excludes stdout flush and full-retention GC).
  ;; Denominator: unique dispatched orders (excludes duplicates and rejections, matching ADR 0007:30).
  ;; Note: inverse share is an ideal dispatch-only equal-cost estimate, not a universal horizontal scaling bound
  ;; (ADR 0007:30,32). Bytes/ID (386 B) is reported from prototype 8179b68 on JDK 21, excluding JVM overhead/headroom
  ;; (docs/experiments/duplicate-store-memory-per-order-id.md:23-25,49-55).
  ;; Prediction: prefix rate >> 231/s daily average; busiest hub ~33.7% (~2.97x ideal factor); 7.7 GB/1d vs 231.6 GB/30d.
  (let [rules    (sdata/load-rules "../load/data")
        state    (dispatch/make-stream-state rules)
        resolver (routes/make-route-resolver (:adjacency rules))
        mapper   (json/object-mapper {:decode-key-fn true})
        n        100000
        t0       (System/nanoTime)
        hub-freq (with-open [gz (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
                             r  (io/reader gz)]
                   ;; reduce = strict left fold returning a new accumulator each step (fnil supplies a default for nil).
                   ;;   C#: xs.Aggregate(seed, fn).  Go: plain for-range loop mutating an accumulator map.
                   (reduce (fn [acc line]
                             (let [o (norm/parse-order (json/read-value line mapper))
                                   q (dispatch/dispatch-order! rules state o)]
                               (if (and (not (:duplicate q)) (= "quoted" (:status q)))
                                 (let [e (pricing/evaluate-order rules o resolver)
                                       h [(:vehicle e) (pricing/hub-name-for-day rules (:vehicle e) (:origin-province e) (:post-merger? e) (:created-at o))]]
                                   (update acc h (fnil inc 0)))
                                 acc)))
                           {} (take n (line-seq r))))
        sec      (/ (- (System/nanoTime) t0) 1e9)
        unique-n (reduce + (vals hub-freq))
        [top-hub top-n] (apply max-key val hub-freq)
        share    (/ (double top-n) unique-n)
        bytes-per-id 386.0]
    {:observed {:prefix-rows n :unique-dispatched unique-n
                :prefix-orders-per-s (Math/round (/ n sec))
                :busiest-hub top-hub :busiest-share (Double/parseDouble (format "%.4f" share))}
     :inferred {:daily-20m-avg-per-s (Math/round (/ 20000000.0 86400.0))
                :ideal-dispatch-equal-cost-factor (Double/parseDouble (format "%.2f" (/ 1.0 share)))
                :mem-gb-distinct-ids-from-reported-386b
                {:one-day-20m (Double/parseDouble (format "%.1f" (/ (* bytes-per-id 20000000.0) 1e9)))
                 :thirty-days-600m (Double/parseDouble (format "%.1f" (/ (* bytes-per-id 600000000.0) 1e9)))}}})
  ;; => (bfa99c5) {:observed {:prefix-rows 100000, :unique-dispatched 94171, :prefix-orders-per-s 99664, :busiest-hub [:vehicle/truck "nam"], :busiest-share 0.3365}, :inferred {:daily-20m-avg-per-s 231, :ideal-dispatch-equal-cost-factor 2.97, :mem-gb-distinct-ids-from-reported-386b {:one-day-20m 7.7, :thirty-days-600m 231.6}}}
  ;; Means: this single-JVM prefix runs faster than the 20M/day average (not proof of 20M service or burst latency); failover, multi-week ID retention, or read bursts are what push off one host.

  ;; 6. NOT SHOWN: real Kafka or Postgres servers, network round-trips, host failure recovery, or a full 20,000,000-order run.
  ;; Open questions for Thomas (no experiment settles these; each changes the architecture):
  ;; - Retention: must order_id deduplication last one batch run, one 24-hour sale day (~7.7 GB), or 30 days (~232 GB)?
  ;; - Failure contract: how many seconds of acknowledged-order loss and downtime are acceptable if the active host dies?
  ;; - Ordering: must global output stay in strict arrival order across all hubs, or is per-hub order enough?
  )
