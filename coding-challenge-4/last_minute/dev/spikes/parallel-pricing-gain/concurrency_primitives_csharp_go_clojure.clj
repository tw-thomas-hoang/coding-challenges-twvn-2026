(ns concurrency-primitives-csharp-go-clojure
  "Deliverable 5: Runnable Clojure concurrency primitives scratchpad mapped to C# and Go.
   Every block inside (comment ...) can be evaluated directly in a Clojure REPL,
   or run end-to-end via `clojure -M -m concurrency-primitives-csharp-go-clojure`."
  (:require [clojure.core.async :as async]
            [clojure.core.reducers :as r])
  (:import [java.util.concurrent Callable ConcurrentHashMap ExecutorService Executors Future Semaphore]))

;; ============================================================================
;; 1. ATOM (Uncoordinated, Synchronous, Lock-Free CAS Retry)
;; ============================================================================
;; C#:  Interlocked.CompareExchange loop over an immutable snapshot reference
;;      (NOT ConcurrentDictionary, which mutates buckets in place).
;; Go:  atomic.Pointer[State] + CompareAndSwap retry loop.
;; Diff: swap! may call your update fn MULTIPLE times on contention, so the fn
;;       MUST be pure (no I/O, no side effects). Reads via @a never block writers.

(defn demo-atom []
  (let [counter (atom {:count 0})
        futs (doall (repeatedly 8 #(future (dotimes [_ 1000] (swap! counter update :count inc)))))]
    (run! deref futs)
    @counter)) ;; => {:count 8000}

;; ============================================================================
;; 2. REF + DOSYNC (Coordinated, Synchronous, MVCC Software Transactional Memory)
;; ============================================================================
;; C#:  No built-in equivalent! Closest manual pattern is taking multiple locks
;;      in a fixed global order (lock(a) { lock(b) { ... } }) to prevent deadlocks.
;; Go:  No built-in equivalent! Closest manual pattern is ordered sync.Mutex locks.
;; Diff: dosync gives ACID (minus Durability) across MULTIPLE refs atomically,
;;       with MVCC snapshot isolation and automatic deadlock-free retries.
;;       - alter:   strict conflict check on commit
;;       - commute: commutative update (e.g. +) re-run at commit for less contention
;;       - ensure:  protects a read-only ref from write skew
;;       Never do I/O inside dosync (wrap impure fns with io! to fail fast).

;; ============================================================================
;; 3. AGENT (Uncoordinated, Asynchronous, Per-Entity FIFO Mailbox)
;; ============================================================================
;; C#:  Single-reader System.Threading.Channels.Channel<Func<S,S>> worker loop
;;      (or Akka.NET actor).
;; Go:  One goroutine owning private state, reading actions from a buffered chan.
;; Diff: send uses a fixed CPU thread pool (size = cores + 2);
;;       send-off uses an unbounded cached pool for blocking I/O.
;;       FAILURE GOTCHA: default :error-mode is :fail! Once an action throws,
;;       the agent STOPS accepting new actions (throws on send!) until you inspect
;;       (agent-error a) and call (restart-agent a new-state).

(defn demo-agent-failure-and-restart []
  ;; GOTCHA: NEVER call (await a) on an agent whose action may throw!
  ;; If the action fails before await's latch runs, await can block forever or throw.
  ;; Capture failures via :error-handler (which runs asynchronously when the action throws)
  ;; or inspect (agent-error a).
  (let [err-p (promise)
        a (agent 10 :error-mode :fail :error-handler (fn [_ ex] (deliver err-p ex)))]
    (send a (fn [_] (throw (ex-info "boom" {:code :bad-state}))))
    (let [err (deref err-p 2000 :timeout)
          ;; Note: :error-handler alone puts agent in :continue mode unless :error-mode :fail is explicit.
          ;; Here :error-mode :fail is explicit, so subsequent sends throw until restart-agent!
          err-before (agent-error a)
          rejected? (try (send a inc) false (catch Exception _ true))]
      (restart-agent a 10 :clear-actions true)
      (send a inc)
      (await a)
      {:caught-msg (ex-message err)
       :agent-error-before-restart? (= err err-before)
       :agent-error-cleared-after-restart? (nil? (agent-error a))
       :rejected-while-failed? rejected?
       :after-restart @a}))) ;; => {:caught-msg "boom", :rejected-while-failed? true, :after-restart 11}

;; ============================================================================
;; 4. TINY TWO-HUB MODEL: ATOM vs REF (STM) vs AGENT SIDE BY SIDE
;; ============================================================================
;; Scenario: Two hubs (:hcm and :bd) + a :seen dedup set.
;; Suppose an order moves from :bd to :hcm (or dedup + hub load must update together)
;; under concurrent writers.

(defn demo-two-hub-atom-vs-ref-vs-agent []
  ;; (A) TWO SEPARATE ATOMS: uncoordinated! Another thread can observe :seen updated
  ;;     before :hub-load is updated (or vice versa), breaking cross-entity invariants.
  ;;     Fix with atom: merge BOTH into ONE atom {:seen #{} :hubs {:bd 0 :hcm 0}}.
  (let [single-atom (atom {:seen #{} :hubs {:bd 0 :hcm 0}})
        _ (swap! single-atom
                 (fn [st]
                   (if (contains? (:seen st) "o-1")
                     st
                     (-> st
                         (update :seen conj "o-1")
                         (update-in [:hubs :bd] + 15000)))))

        ;; (B) TWO SEPARATE REFS (STM): coordinated! Even with separate refs for
        ;;     seen-ref and each hub-ref, dosync commits BOTH atomically or retries both.
        seen-ref (ref #{})
        bd-ref (ref 15000)
        hcm-ref (ref 0)
        _ (dosync
           (when-not (contains? (ensure seen-ref) "o-2")
             (alter seen-ref conj "o-2")
             ;; Move 15,000 g from :bd to :hcm atomically (no reader ever sees 0 total or 30,000 total)
             (alter bd-ref - 15000)
             (alter hcm-ref + 15000)))

        ;; (C) AGENT PER HUB: async FIFO per hub! Great when each hub is independent,
        ;;     but coordinating TWO hub agents needs message passing (no atomic multi-agent tx).
        bd-agent (agent 0)
        hcm-agent (agent 0)]
    (send bd-agent + 15000)
    (send hcm-agent + 25000)
    (await bd-agent hcm-agent)
    {:atom-single @single-atom
     :stm-refs {:seen @seen-ref :bd @bd-ref :hcm @hcm-ref}
     :agents {:bd @bd-agent :hcm @hcm-agent}}))

;; ============================================================================
;; 5. VOLATILE! & TRANSIENTS (Low-Level Single-Writer / Stateful Transducer Speed)
;; ============================================================================
;; volatile!
;;   C#:  `volatile` field (visibility guarantee, NO atomicity on read-modify-write!)
;;   Go:  atomic.Value for publication (NO CAS retry on vswap!).
;;   Diff: Faster than atom because no CAS loop; ONLY safe inside one thread
;;         (e.g., inside a stateful transducer) or single-writer/multi-reader publication.
;;
;; transient / persistent!
;;   C#:  ImmutableList<T>.Builder / ImmutableDictionary<K,V>.Builder.
;;   Go:  Building a local slice/map inside one goroutine before sharing read-only.
;;   Diff: O(1) conversion to/from persistent collection; throws if mutated after persistent!.

(defn demo-volatile-and-transient []
  (let [v (volatile! 0)
        _ (dotimes [_ 5] (vswap! v inc))
        built (persistent!
               (reduce (fn [t i] (conj! t (* i 10)))
                       (transient [])
                       (range 5)))]
    {:volatile @v :transient-built built}))

;; ============================================================================
;; 6. FUTURE, PROMISE, DELAY
;; ============================================================================
;; future  -> C# Task.Run(...)                  | Go: ch := make(chan T, 1); go func() { ch <- f() }()
;; promise -> C# TaskCompletionSource<T>        | Go: ch := make(chan T, 1) (deliver = send once)
;; delay   -> C# Lazy<T> (ExecutionAndPublication) | Go: sync.Once + cached value

(defn demo-future-promise-delay []
  (let [d (delay (+ 20 22))                 ;; runs once on first @d, thread-safe
        p (promise)                         ;; one-shot write-once rendezvous
        f (future (deliver p (* @d 2)) :done)]
    {:future @f :promise @p :delay @d}))

;; ============================================================================
;; 7. PMAP & REDUCERS/FOLD
;; ============================================================================
;; pmap    -> C# PLINQ AsParallel().AsOrdered() (semi-lazy, fixed lookahead = cores + 2)
;;            Go: fixed worker pool preserving slice index
;; r/fold  -> C# Parallel.ForEach with thread-local combine / ForkJoin divide-and-conquer
;;            Note: default chunk size n=512; vectors/maps fold in parallel, lazy seqs fall back to reduce!

(defn demo-pmap-and-fold []
  (let [nums (vec (range 1 1001))
        sum-pmap (reduce + (pmap #(* % %) nums))
        sum-fold (r/fold 64 + (fn [acc x] (+ acc (* x x))) nums)]
    {:pmap sum-pmap :fold sum-fold :equal? (= sum-pmap sum-fold)}))

;; ============================================================================
;; 8. CORE.ASYNC (chan, go vs thread, pipeline, alts!)
;; ============================================================================
;; Go:  make(chan T, n), go func(), select { case ... }
;; C#:  System.Threading.Channels + async/await + Task.WhenAny / TPL Dataflow TransformBlock
;; Diff: `go` blocks run on a tiny fixed pool (~8 threads) via state-machine inversion
;;       of control: NEVER do blocking I/O or Thread/sleep inside `go` (use `thread` or
;;       `pipeline-blocking` for blocking I/O!). `pipeline` preserves input order automatically.

(defn demo-core-async []
  (let [in (async/chan 16)
        out (async/chan 16)
        ;; Ordered parallel transform (like TPL Dataflow TransformBlock with EnsureOrdered=true)
        _ (async/pipeline 2 out (map #(* % 10)) in)
        _ (async/onto-chan!! in [1 2 3 4])
        pipelined (async/<!! (async/into [] out))
        ;; Go `select` equivalent -> alts!!
        c1 (async/chan 1)
        c2 (async/chan 1)
        _ (async/>!! c2 :from-c2)
        [val ch] (async/alts!! [c1 c2 (async/timeout 100)])]
    {:pipelined pipelined :alts-val val :from-c2? (= ch c2)}))

;; ============================================================================
;; 9. JAVA.UTIL.CONCURRENT & JAVA 21 VIRTUAL THREADS (JEP 444)
;; ============================================================================
;; locking           -> C# lock(obj) / Monitor   | Go: mu.Lock(); defer mu.Unlock()
;; ConcurrentHashMap -> C# ConcurrentDictionary  | Go: sync.Map
;; Virtual threads   -> Closest JVM match to Go goroutines! Cheap (~KB stack),
;;                      blocking I/O unmounts from carrier thread automatically.
;;                      JAVA 21 GOTCHA (JEP 444): `synchronized` / Clojure `locking`
;;                      PINS the carrier thread in JDK 21 (fixed in JDK 24 / JEP 491).
;;                      Use ReentrantLock or Semaphore instead of `locking` inside virtual threads!

(defn demo-juc-and-vthreads []
  (let [chm (ConcurrentHashMap.)
        sem (Semaphore. 4) ;; backpressure cap, like C# SemaphoreSlim(4) or Go `make(chan struct{}, 4)`
        results (with-open [^ExecutorService exec (Executors/newVirtualThreadPerTaskExecutor)]
                  (let [futs (mapv (fn [i]
                                     (.acquire sem)
                                     (.submit exec ^Callable
                                              (fn []
                                                (try
                                                  (.put chm (str "k-" i) (* i i))
                                                  (* i i)
                                                  (finally (.release sem))))))
                                   (range 8))]
                    (mapv #(.get ^Future %) futs)))]
    {:vthread-results results :chm-size (.size chm)}))

(defn -main [& _]
  (println "1. atom:                " (demo-atom))
  (println "2. agent fail+restart:  " (demo-agent-failure-and-restart))
  (println "3. two-hub comparison:  " (demo-two-hub-atom-vs-ref-vs-agent))
  (println "4. volatile+transient:  " (demo-volatile-and-transient))
  (println "5. future/promise/delay:" (demo-future-promise-delay))
  (println "6. pmap vs r/fold:      " (demo-pmap-and-fold))
  (println "7. core.async:          " (demo-core-async))
  (println "8. JUC + virtual threads:" (demo-juc-and-vthreads))
  (shutdown-agents))

(comment
  ;; Evaluate any block interactively in your REPL:
  (demo-atom)
  (demo-agent-failure-and-restart)
  (demo-two-hub-atom-vs-ref-vs-agent)
  (demo-volatile-and-transient)
  (demo-future-promise-delay)
  (demo-pmap-and-fold)
  (demo-core-async)
  (demo-juc-and-vthreads))
