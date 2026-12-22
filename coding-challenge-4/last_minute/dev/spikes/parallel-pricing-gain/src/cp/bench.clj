(ns cp.bench
  "Deliverable 4 throwaway benchmarks:
   1. Routing: lazy cache vs eager all-pairs (seq, pmap, r/fold, fixed-pool futures, Java 21 virtual threads)
      on BOTH load/data/roads.json (16 nodes, 120 pairs) AND synthetic 63-province graph (1,953 pairs).
   2. Pricing per order: sequential vs core.async/pipeline (batch 256) vs Java 21 virtual threads (batch 256)
      on 100k slice + full 1M SHA-256 byte-identity verification."
  (:require [clojure.core.async :as async]
            [clojure.core.reducers :as r]
            [clojure.java.io :as io]
            [spike.engine :as eng])
  (:import [java.io BufferedReader BufferedWriter ByteArrayOutputStream FileInputStream InputStreamReader OutputStreamWriter]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util ArrayDeque Comparator HashMap HexFormat PriorityQueue]
           [java.util.concurrent Callable ExecutorService Executors Future Semaphore]
           [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(defn sha256-bytes ^String [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.formatHex (HexFormat/of) (.digest md bs))))

;; ---- Pure Dijkstra (no shared mutable cache, safe for any parallel strategy) ----

(defn dijkstra-dist [adj ^String src ^String dst]
  (if (= src dst)
    (long 0)
    (let [dist (HashMap.)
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
              (= u dst) d
              (> d (long (.getOrDefault dist u Long/MAX_VALUE))) (recur)
              :else
              (do
                (doseq [[v w] (get adj u)]
                  (let [nd (+ d (long w))]
                    (when (< nd (long (.getOrDefault dist v Long/MAX_VALUE)))
                      (.put dist v nd)
                      (.add pq [nd v]))))
                (recur)))))))))

(defn unordered-pairs
  "All unordered pairs [u v] with (neg? (compare u v)), so each pair is searched exactly once."
  [nodes]
  (let [sorted (vec (sort nodes))
        n (count sorted)]
    (vec (for [i (range n)
               j (range (inc i) n)]
           [(nth sorted i) (nth sorted j)]))))

;; ---- 5 Eager all-pairs builders (each pair searched ONCE) ----

(defn build-all-pairs-seq [adj pairs]
  (let [m (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
    (doseq [[u v] pairs]
      (when-let [d (dijkstra-dist adj u v)]
        (.put m [u v] (long d))))
    m))

(defn build-all-pairs-pmap [adj pairs]
  (let [entries (doall (pmap (fn [[u v]]
                               (when-let [d (dijkstra-dist adj u v)]
                                 [[u v] (long d)]))
                             pairs))
        m (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
    (doseq [e entries]
      (when e (.put m (nth e 0) (nth e 1))))
    m))

(defn build-all-pairs-fold [adj pairs chunk-n]
  (let [entries (r/fold chunk-n
                        (fn ([] []) ([a b] (into a b)))
                        (fn [acc [u v]]
                          (if-let [d (dijkstra-dist adj u v)]
                            (conj acc [[u v] (long d)])
                            acc))
                        pairs)
        m (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
    (doseq [[k d] entries]
      (.put m k d))
    m))

(defn build-all-pairs-fixed-pool [adj pairs nthreads]
  (let [^ExecutorService exec (Executors/newFixedThreadPool (int nthreads))]
    (try
      (let [chunks (vec (partition-all (max 1 (quot (+ (count pairs) (dec nthreads)) nthreads)) pairs))
            futs (mapv (fn [chunk]
                         (.submit exec ^Callable
                                  (fn []
                                    (mapv (fn [[u v]]
                                            (when-let [d (dijkstra-dist adj u v)]
                                              [[u v] (long d)]))
                                          chunk))))
                       chunks)
            m (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
        (doseq [^Future f futs
                e (.get f)]
          (when e (.put m (nth e 0) (nth e 1))))
        m)
      (finally
        (.shutdown exec)))))

(defn build-all-pairs-vthreads [adj pairs]
  (with-open [^ExecutorService exec (Executors/newVirtualThreadPerTaskExecutor)]
    (let [futs (mapv (fn [[u v]]
                       (.submit exec ^Callable
                                (fn []
                                  (when-let [d (dijkstra-dist adj u v)]
                                    [[u v] (long d)]))))
                     pairs)
          m (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
      (doseq [^Future f futs]
        (when-let [e (.get f)]
          (.put m (nth e 0) (nth e 1))))
      m)))

(defn make-synthetic-n-graph
  "Builds a deterministic connected N-node synthetic graph with edge density ~1.375 edges/node
   (matching load/data/roads.json's 22 edges / 16 nodes = 1.375)."
  [node-names]
  (let [ps (vec (sort node-names))
        n (count ps)
        ;; Spine: n-1 edges (guarantees connectivity)
        spine (for [i (range (dec n))]
                [(nth ps i) (nth ps (inc i)) (+ 30 (* 15 (mod i 7)))])
        ;; Add ~0.375*n cross edges (stride 5 and stride 13) to match ~1.375 edges/node density
        target-extra (max 1 (int (* 0.375 n)))
        extras (take target-extra
                     (for [i (range n)
                           :let [j (mod (+ i 5 (* 2 (mod i 7))) n)]
                           :when (and (not= i j) (not= (Math/abs (- i j)) 1))]
                       [(nth ps i) (nth ps j) (+ 65 (* 20 (mod i 6)))]))]
    (reduce (fn [g [u v w]]
              (-> g
                  (update u (fnil conj []) [v (long w)])
                  (update v (fnil conj []) [u (long w)])))
            {}
            (concat spine extras))))

(defn dijkstra-single-source
  "Single-source Dijkstra returning a map of {v dist} for all reachable v > src (lexicographically).
   For large N (e.g. 1,000 nodes = 499,500 pairs), running N single-source Dijkstras instead of
   499,500 pair-by-pair Dijkstras is ~500x faster while populating the exact same unordered-pair table."
  [adj ^String src]
  (let [dist (HashMap.)
        pq (PriorityQueue. 32 (reify Comparator
                                (compare [_ a b]
                                  (Long/compare (long (nth a 0)) (long (nth b 0))))))]
    (.put dist src (long 0))
    (.add pq [(long 0) src])
    (loop []
      (when-not (.isEmpty pq)
        (let [cur (.poll pq)
              d (long (nth cur 0))
              u ^String (nth cur 1)]
          (if (> d (long (.getOrDefault dist u Long/MAX_VALUE)))
            (recur)
            (do
              (doseq [[v w] (get adj u)]
                (let [nd (+ d (long w))]
                  (when (< nd (long (.getOrDefault dist v Long/MAX_VALUE)))
                    (.put dist v nd)
                    (.add pq [nd v]))))
              (recur))))))
    (let [out (transient [])]
      (doseq [^java.util.Map$Entry e (.entrySet dist)]
        (let [^String v (.getKey e)]
          (when (neg? (compare src v))
            (conj! out [[src v] (.getValue e)]))))
      (persistent! out))))

(defn bench-large-synthetic-1000 []
  (let [node-names (mapv #(format "depot-%04d" %) (range 1000))
        adj (make-synthetic-n-graph node-names)
        nodes (vec (sort (keys adj)))
        edge-count (quot (reduce + (map count (vals adj))) 2)
        ncores (.availableProcessors (Runtime/getRuntime))
        nthreads (min ncores 8)
        tmxb (java.lang.management.ManagementFactory/getThreadMXBean)
        merge-into-map (fn [lists]
                         (let [m (HashMap. 700000)]
                           (doseq [entries lists
                                   [k d] entries]
                             (.put m k d))
                           m))
        strategies [["eager-seq (1000 SS-Dijkstra)"
                     #(merge-into-map (mapv (fn [u] (dijkstra-single-source adj u)) nodes))]
                    ["eager-pmap (1000 SS-Dijkstra)"
                     #(merge-into-map (doall (pmap (fn [u] (dijkstra-single-source adj u)) nodes)))]
                    ["eager-r/fold (default 512)"
                     #(merge-into-map (r/fold 512 (fn ([] []) ([a b] (into a b)))
                                              (fn [acc u] (conj acc (dijkstra-single-source adj u)))
                                              nodes))]
                    ["eager-r/fold (n=16)"
                     #(merge-into-map (r/fold 16 (fn ([] []) ([a b] (into a b)))
                                              (fn [acc u] (conj acc (dijkstra-single-source adj u)))
                                              nodes))]
                    [(str "eager-fixed-pool (" nthreads "t)")
                     #(let [^ExecutorService exec (Executors/newFixedThreadPool (int nthreads))]
                        (try
                          (let [chunks (vec (partition-all (quot (+ (count nodes) (dec nthreads)) nthreads) nodes))
                                futs (mapv (fn [ch]
                                             (.submit exec ^Callable (fn [] (mapv (fn [u] (dijkstra-single-source adj u)) ch))))
                                           chunks)]
                            (merge-into-map (mapcat (fn [^Future f] (.get f)) futs)))
                          (finally (.shutdown exec))))]
                    ["eager-virtual-threads (1000 tasks)"
                     #(with-open [^ExecutorService exec (Executors/newVirtualThreadPerTaskExecutor)]
                        (let [futs (mapv (fn [u]
                                           (.submit exec ^Callable (fn [] (dijkstra-single-source adj u))))
                                         nodes)]
                          (merge-into-map (mapv (fn [^Future f] (.get f)) futs))))]]]
    (println (format "\n=== SYNTHETIC 1,000-NODE ROUTING BENCH (%d nodes, %d undirected edges, 499,500 pairs, %d cores) ==="
                     (count nodes) edge-count ncores))
    (let [ref-size (.size ^HashMap ((second (first strategies))))]
      (doseq [[sname f] strategies]
        ;; Warmup 1 run
        (f)
        (.resetPeakThreadCount tmxb)
        (let [t-before (.getThreadCount tmxb)
              times (vec (for [_ (range 3)]
                           (let [t0 (System/nanoTime)
                                 ^HashMap res (f)
                                 ms (/ (- (System/nanoTime) t0) 1e6)]
                             (assert (= (.size res) ref-size) (str "Size mismatch for " sname))
                             ms)))
              peak-t (.getPeakThreadCount tmxb)
              st (sort times)]
          (printf "  %-36s median=%7.1f ms  range=[%6.1f, %6.1f] ms  entries=%d  threads(start=%d,peak=%d)\n"
                  sname (nth st 1) (first st) (last st) ref-size t-before peak-t))))
    ;; Memory measurement for 1 copy of the 499,500-entry HashMap
    (let [_ (System/gc)
          _ (Thread/sleep 80)
          rt (Runtime/getRuntime)
          before (- (.totalMemory rt) (.freeMemory rt))
          ^HashMap tbl ((second (first strategies)))
          _ (System/gc)
          _ (Thread/sleep 80)
          after (- (.totalMemory rt) (.freeMemory rt))
          mb (/ (max 0 (- after before)) (* 1024.0 1024.0))]
      (println (format "  Retained 1,000-node table memory (~GC delta): ~%.1f MB for %,d pairs (~%d B/entry)"
                       mb (.size tbl) (quot (max 0 (- after before)) (max 1 (.size tbl)))))
      (assert (= 499500 (.size tbl))))))

(defn bench-routing-graph [label adj]
  (let [nodes (set (keys adj))
        pairs (unordered-pairs nodes)
        ncores (.availableProcessors (Runtime/getRuntime))
        nthreads (min ncores 8)
        strategies [["eager-seq" #(build-all-pairs-seq adj pairs)]
                    ["eager-pmap" #(build-all-pairs-pmap adj pairs)]
                    ["eager-r/fold (default 512)" #(build-all-pairs-fold adj pairs 512)]
                    ["eager-r/fold (n=16)" #(build-all-pairs-fold adj pairs 16)]
                    [(str "eager-fixed-pool (" nthreads "t)") #(build-all-pairs-fixed-pool adj pairs nthreads)]
                    ["eager-virtual-threads" #(build-all-pairs-vthreads adj pairs)]]]
    (println (format "\n=== ROUTING LOAD BENCH: %s (%d nodes, %d unordered pairs, %d cores) ==="
                     label (count nodes) (count pairs) ncores))
    (let [ref-map (build-all-pairs-seq adj pairs)]
      (doseq [[sname f] strategies]
        ;; Warmup 3 runs
        (dotimes [_ 3] (f))
        (let [times (vec (for [_ (range 7)]
                           (let [t0 (System/nanoTime)
                                 res (f)
                                 ms (/ (- (System/nanoTime) t0) 1e6)]
                             (assert (= res ref-map) (str "Table mismatch for " sname))
                             ms)))
              st (sort times)
              med (nth st 3)]
          (printf "  %-28s median=%7.2f ms  range=[%6.2f, %6.2f] ms  entries=%d\n"
                  sname med (first st) (last st) (.size ^HashMap ref-map)))))
    ;; Estimate retained table memory: allocate 200 copies after GC to reduce noise
    (let [_ (System/gc)
          _ (Thread/sleep 50)
          rt (Runtime/getRuntime)
          before (- (.totalMemory rt) (.freeMemory rt))
          copies (vec (repeatedly 200 #(build-all-pairs-seq adj pairs)))
          _ (System/gc)
          _ (Thread/sleep 50)
          after (- (.totalMemory rt) (.freeMemory rt))
          bytes-per-table (long (/ (max 0 (- after before)) (count copies)))]
      (println (format "  Retained table memory (~200-copy GC delta): ~%,d bytes (~%.1f KB) for %d pairs (~%d B/entry)"
                       bytes-per-table (/ bytes-per-table 1024.0) (count pairs)
                       (quot bytes-per-table (max 1 (count pairs)))))
      ;; keep copies reachable until after measurement
      (assert (= 200 (count copies))))))

;; ---- Pre-populated immutable-read rules helper ----

(defn rules-with-eager-routes
  "Populates the exact roads :cache HashMap eagerly using all-pairs builder so lookups
   during the 1M stream are pure read-only .get calls (zero mutation during streaming)."
  [rules build-fn]
  (let [roads (:roads rules)
        pairs (unordered-pairs (:nodes roads))
        ^HashMap pre (build-fn (:adj roads) pairs)
        ^HashMap cache (HashMap. (int (* 1.5 (max 16 (count pairs)))))]
    (doseq [[u v] pairs]
      (.put cache [u v] (long (if-let [d (.get pre [u v])] d -1))))
    (assoc-in rules [:roads :cache] cache)))

;; ---- Pricing concurrency: Sequential vs core.async batch-256 vs Virtual Threads batch-256 ----

(defn run-seq-in-mem [rules lines]
  (let [baos (ByteArrayOutputStream. (* (count lines) 220))
        t0 (System/nanoTime)]
    (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
      (let [state (eng/make-fast-state)
            ^HashMap seen (:seen state)]
        (doseq [^String line lines]
          (let [order (eng/jsonista-read line)
                oid (:order_id order)
                ^String out (or (.get seen oid)
                                (eng/dispatch-fast! rules state (eng/prepare-order rules order) eng/jsonista-write))]
            (.write wtr out)
            (.newLine wtr)))
        (.flush wtr)))
    {:ms (/ (- (System/nanoTime) t0) 1e6)
     :sha (sha256-bytes (.toByteArray baos))}))

(defn run-core-async-batched [rules lines nworkers batch-size]
  (let [baos (ByteArrayOutputStream. (* (count lines) 220))
        t0 (System/nanoTime)
        in-ch (async/chan 32)
        out-ch (async/chan 32)
        xf (map (fn [batch]
                  (mapv (fn [^String line]
                          (eng/prepare-order rules (eng/jsonista-read line)))
                        batch)))]
    (async/pipeline nworkers out-ch xf in-ch)
    (let [feeder (future
                   (doseq [batch (partition-all batch-size lines)]
                     (async/>!! in-ch (vec batch)))
                   (async/close! in-ch))]
      (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
        (let [state (eng/make-fast-state)]
          (loop []
            (when-let [preps (async/<!! out-ch)]
              (doseq [prep preps]
                (let [^String out (eng/dispatch-fast! rules state prep eng/jsonista-write)]
                  (.write wtr out)
                  (.newLine wtr)))
              (recur)))
          (.flush wtr)))
      @feeder)
    {:ms (/ (- (System/nanoTime) t0) 1e6)
     :sha (sha256-bytes (.toByteArray baos))}))

(defn run-vthreads-batched
  "Virtual-thread batched pricing feeding a single-writer sequential dispatch loop.
   Bounded in-flight queue (max-inflight batches) via Semaphore provides backpressure
   while preserving exact input order on stdout."
  [rules lines batch-size max-inflight]
  (let [baos (ByteArrayOutputStream. (* (count lines) 220))
        t0 (System/nanoTime)]
    (with-open [^ExecutorService exec (Executors/newVirtualThreadPerTaskExecutor)
                wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
      (let [state (eng/make-fast-state)
            ^Semaphore sem (Semaphore. (int max-inflight))
            ^ArrayDeque pending (ArrayDeque. (int (inc max-inflight)))
            drain-one! (fn []
                         (let [^Future fut (.removeFirst pending)
                               preps (.get fut)]
                           (.release sem)
                           (doseq [prep preps]
                             (let [^String out (eng/dispatch-fast! rules state prep eng/jsonista-write)]
                               (.write wtr out)
                               (.newLine wtr)))))]
        (doseq [batch (partition-all batch-size lines)]
          (let [bvec (vec batch)]
            (when-not (.tryAcquire sem)
              (drain-one!)
              (.acquire sem))
            (.addLast pending
                      (.submit exec ^Callable
                               (fn []
                                 (mapv (fn [^String line]
                                         (eng/prepare-order rules (eng/jsonista-read line)))
                                       bvec))))))
        (while (not (.isEmpty pending))
          (drain-one!))
        (.flush wtr)))
    {:ms (/ (- (System/nanoTime) t0) 1e6)
     :sha (sha256-bytes (.toByteArray baos))}))

;; ---- Full 1M streaming runs with SHA-256 verification ----

(defn run-1m-gz-seq [data-dir gz-path eager-build-fn]
  (let [t0 (System/nanoTime)
        rules0 (eng/load-rules data-dir)
        rules (if eager-build-fn
                (rules-with-eager-routes rules0 eager-build-fn)
                rules0)
        t-load (/ (- (System/nanoTime) t0) 1e6)
        md (MessageDigest/getInstance "SHA-256")
        nlines (atom 0)]
    (with-open [rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (FileInputStream. ^String gz-path) 65536) StandardCharsets/UTF_8) 65536)]
      (let [state (eng/make-fast-state)
            ^HashMap seen (:seen state)
            nl (.getBytes "\n" StandardCharsets/UTF_8)]
        (loop [n (long 0)]
          (if-let [^String line (.readLine rdr)]
            (let [order (eng/jsonista-read line)
                  oid (:order_id order)
                  ^String out (or (.get seen oid)
                                  (eng/dispatch-fast! rules state (eng/prepare-order rules order) eng/jsonista-write))]
              (.update md (.getBytes out StandardCharsets/UTF_8))
              (.update md nl)
              (recur (inc n)))
            (reset! nlines n)))))
    {:total-ms (/ (- (System/nanoTime) t0) 1e6)
     :load-ms t-load
     :lines @nlines
     :sha (.formatHex (HexFormat/of) (.digest md))}))

(defn run-1m-gz-vthreads [data-dir gz-path batch-size max-inflight]
  (let [t0 (System/nanoTime)
        rules (rules-with-eager-routes (eng/load-rules data-dir) build-all-pairs-seq)
        t-load (/ (- (System/nanoTime) t0) 1e6)
        md (MessageDigest/getInstance "SHA-256")
        nl (.getBytes "\n" StandardCharsets/UTF_8)
        nlines (atom 0)]
    (with-open [^ExecutorService exec (Executors/newVirtualThreadPerTaskExecutor)
                rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (FileInputStream. ^String gz-path) 65536) StandardCharsets/UTF_8) 65536)]
      (let [state (eng/make-fast-state)
            ^Semaphore sem (Semaphore. (int max-inflight))
            ^ArrayDeque pending (ArrayDeque. (int (inc max-inflight)))
            drain-one! (fn []
                         (let [^Future fut (.removeFirst pending)
                               preps (.get fut)]
                           (.release sem)
                           (doseq [prep preps]
                             (let [^String out (eng/dispatch-fast! rules state prep eng/jsonista-write)]
                               (.update md (.getBytes out StandardCharsets/UTF_8))
                               (.update md nl)))))]
        (loop [batch (transient [])
               cnt (long 0)
               total (long 0)]
          (if-let [^String line (.readLine rdr)]
            (let [b' (conj! batch line)
                  c' (inc cnt)]
              (if (= c' (long batch-size))
                (let [bvec (persistent! b')]
                  (when-not (.tryAcquire sem)
                    (drain-one!)
                    (.acquire sem))
                  (.addLast pending
                            (.submit exec ^Callable
                                     (fn []
                                       (mapv (fn [^String l]
                                               (eng/prepare-order rules (eng/jsonista-read l)))
                                             bvec))))
                  (recur (transient []) (long 0) (+ total c')))
                (recur b' c' total)))
            (do
              (when (pos? cnt)
                (let [bvec (persistent! batch)]
                  (when-not (.tryAcquire sem)
                    (drain-one!)
                    (.acquire sem))
                  (.addLast pending
                            (.submit exec ^Callable
                                     (fn []
                                       (mapv (fn [^String l]
                                               (eng/prepare-order rules (eng/jsonista-read l)))
                                             bvec))))))
              (while (not (.isEmpty pending))
                (drain-one!))
              (reset! nlines (+ total cnt)))))))
    {:total-ms (/ (- (System/nanoTime) t0) 1e6)
     :load-ms t-load
     :lines @nlines
     :sha (.formatHex (HexFormat/of) (.digest md))}))

(defn read-order-lines [path]
  (let [file (io/file (or path "../../../../load/orders-1m.jsonl.gz"))]
    (if (.endsWith (.getName file) ".gz")
      (with-open [stream (GZIPInputStream. (io/input-stream file))
                  reader (io/reader stream :encoding "UTF-8")]
        (vec (take 100000 (line-seq reader))))
      (with-open [reader (io/reader file :encoding "UTF-8")]
        (vec (line-seq reader))))))

(defn -main [& [slice-path]]
  (let [repo-cc4 "../../../.."
        load-data (str repo-cc4 "/load/data")
        gz-1m (str repo-cc4 "/load/orders-1m.jsonl.gz")
        expected-1m-sha "9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012"
        rules (eng/load-rules load-data)]

    ;; 1. Routing benchmarks: ACTUAL load/data/roads.json first, then clearly-labelled SYNTHETIC 63-node and 1,000-node graphs
    (bench-routing-graph "ACTUAL load/data/roads.json" (get-in rules [:roads :adj]))
    (bench-routing-graph "SYNTHETIC 63-node road graph (density ~1.375)" (make-synthetic-n-graph (:provinces rules)))
    (bench-large-synthetic-1000)

    ;; 2. Pricing benchmark on 100k slice (seq vs core.async batch-256 vs virtual-threads batch-256)
    (println "\n=== PRICING CONCURRENCY BENCH (100K SLICE, 5 ALTERNATING RUNS) ===")
    (let [eager-rules (rules-with-eager-routes rules build-all-pairs-seq)
          lines (read-order-lines slice-path)
          nworkers (max 2 (min 8 (.availableProcessors (Runtime/getRuntime))))]
      ;; Warmup
      (dotimes [_ 2]
        (run-seq-in-mem eager-rules lines)
        (run-core-async-batched eager-rules lines nworkers 256)
        (run-vthreads-batched eager-rules lines 256 16))
      (let [trials (vec (for [i (range 5)]
                          (let [s (run-seq-in-mem eager-rules lines)
                                c (run-core-async-batched eager-rules lines nworkers 256)
                                v (run-vthreads-batched eager-rules lines 256 16)]
                            (assert (= (:sha s) (:sha c) (:sha v)) "100k SHA MISMATCH!")
                            (printf "  trial %d: seq=%.1f ms | core.async-b256(%dw)=%.1f ms | vthreads-b256(16in)=%.1f ms [SHA=%s]\n"
                                    (inc i) (:ms s) nworkers (:ms c) (:ms v) (subs (:sha s) 0 12))
                            (flush)
                            {:seq (:ms s) :async (:ms c) :vt (:ms v)})))
            med (fn [k] (let [xs (sort (map k trials))] [(nth xs 2) (first xs) (last xs)]))]
        (doseq [[lbl k] [["sequential" :seq]
                         [(str "core.async/pipeline batch-256 (" nworkers "w)") :async]
                         ["Java 21 virtual threads batch-256 (16 in-flight)" :vt]]]
          (let [[m lo hi] (med k)]
            (printf "  %-48s median=%6.1f ms  range=[%5.1f, %5.1f] ms\n" lbl m lo hi)))))

    ;; 3. Final 1M runs (all verified against expected SHA-256)
    (println "\n=== FINAL 1M STREAMING RUNS (GZIP IN-JVM, BYTE-IDENTICAL SHA CHECK) ===")
    (doseq [[label f] [["1M lazy-cache + sequential" #(run-1m-gz-seq load-data gz-1m nil)]
                       ["1M eager-all-pairs-seq + sequential" #(run-1m-gz-seq load-data gz-1m build-all-pairs-seq)]
                       ["1M eager-all-pairs-vthreads + sequential" #(run-1m-gz-seq load-data gz-1m build-all-pairs-vthreads)]
                       ["1M eager-all-pairs + vthreads-batched-pricing (256)" #(run-1m-gz-vthreads load-data gz-1m 256 16)]]]
      (let [res (f)
            ok? (= (:sha res) expected-1m-sha)]
        (printf "  %-52s total=%6.1f ms (load=%5.1f ms) lines=%d sha-ok=%s (%s)\n"
                label (:total-ms res) (:load-ms res) (:lines res) ok? (subs (:sha res) 0 12))
        (flush)
        (assert ok? (str "SHA mismatch for " label ": got " (:sha res)))))

    (shutdown-agents)))
