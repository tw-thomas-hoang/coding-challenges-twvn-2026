(ns hubext.bench
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as j])
  (:import [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util Arrays HashMap PriorityQueue]
           [java.util.concurrent CompletableFuture Executors]))

(set! *warn-on-reflection* true)

(def ^:private mapper (j/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private prefix-re
  #"(?i)^(?:tỉnh|thành phố|tp|quận|q|huyện|h|thị xã|tx|phường|p|xã|x|thị trấn|tt)(?:\.\s*|\s+)")

(defn normalize-name ^String [^String s]
  (when s
    (let [nfc (Normalizer/normalize s Normalizer$Form/NFC)
          trimmed (-> nfc str/trim (str/replace #"\s+" " ") str/lower-case)]
      (str/replace-first trimmed prefix-re ""))))

(defn make-board-index [boards]
  (let [sorted (sort-by :effective_from boards)
        dates (into-array LocalDate (map #(LocalDate/parse ^String (:effective_from %)) sorted))
        vals-arr (object-array sorted)]
    {:dates dates :vals vals-arr}))

(defn board-on-or-before [idx ^LocalDate d]
  (let [^"[Ljava.time.LocalDate;" dates (:dates idx)
        ^objects vals-arr (:vals idx)
        pos (Arrays/binarySearch dates d)]
    (cond
      (>= pos 0) (aget vals-arr pos)
      (= pos -1) nil
      :else (aget vals-arr (- (- pos) 2)))))

(defn all-pairs-shortest [roads]
  (let [adj (reduce (fn [m {:keys [from to km]}]
                      (let [a (normalize-name from)
                            b (normalize-name to)
                            d (long km)]
                        (-> m
                            (update a conj [b d])
                            (update b conj [a d]))))
                    {} roads)
        depots (keys adj)]
    (reduce
     (fn [table src]
       (let [dist (HashMap.)
             pq (PriorityQueue. 32 (reify java.util.Comparator
                                     (compare [_ a b]
                                       (Long/compare (long (aget ^longs a 0))
                                                     (long (aget ^longs b 0))))))
             id-map (into {} (map-indexed (fn [i d] [d i]) depots))
             rev (object-array depots)]
         (.put dist src 0)
         (.add pq (long-array [0 (long (id-map src))]))
         (while (not (.isEmpty pq))
           (let [^longs cur (.poll pq)
                 cd (aget cur 0)
                 u (aget rev (int (aget cur 1)))]
             (when (= cd (long (.get dist u)))
               (doseq [[v w] (get adj u)]
                 (let [nd (+ cd (long w))
                       old (.get dist v)]
                   (when (or (nil? old) (< nd (long old)))
                     (.put dist v nd)
                     (.add pq (long-array [nd (long (id-map v))]))))))))
         (assoc table src (into {} dist))))
     {} depots)))

(defn load-rules [^String data-dir]
  (let [read-json (fn [n] (j/read-value (io/file data-dir n) mapper))
        provs (set (map normalize-name (read-json "provinces.json")))
        regs (into {} (map (fn [[k v]] [(normalize-name (name k)) (normalize-name v)])
                           (read-json "regions.json")))
        fees (read-json "fees.json")
        fuel-idx (make-board-index (read-json "fuel-prices.json"))
        cap-raw (read-json "capacity.json")
        cap-norm (mapv (fn [b]
                         {:effective_from (:effective_from b)
                          :motorbike (into {} (map (fn [[k v]] [(normalize-name (name k)) (* 1000 (long v))])
                                                   (:motorbike_kg_per_day b)))
                          :truck (into {} (map (fn [[k v]] [(normalize-name (name k)) (* 1000 (long v))])
                                               (:truck_kg_per_day b)))})
                       cap-raw)
        cap-idx (make-board-index cap-norm)
        roads-json (read-json "roads.json")
        routes (all-pairs-shortest (:roads roads-json))
        rows (with-open [r (io/reader (io/file data-dir "mapping.csv"))]
               (doall (rest (csv/read-csv r))))
        merger-date (LocalDate/parse ^String (nth (first rows) 5))
        old-map (HashMap.)
        new-map (HashMap.)
        old-prov->new (HashMap.)]
    (doseq [[op od ow np nw _] rows]
      (let [nop (normalize-name op)
            nod (normalize-name od)
            now (normalize-name ow)
            nnp (normalize-name np)
            nnw (normalize-name nw)]
        (.put old-map [nop nod now] [nnp nnw nop])
        (.put new-map [nnp nnw] [nnp nnw nop])
        (.put old-prov->new nop nnp)))
    {:provinces provs
     :regions regs
     :fees fees
     :fuel-idx fuel-idx
     :cap-idx cap-idx
     :merger-date merger-date
     :roads-date (LocalDate/parse ^String (:effective_from roads-json))
     :motorbike-max-km (long (:motorbike_max_km roads-json))
     :extra-day-km (long (:extra_day_km roads-json))
     :routes routes
     :old-map old-map
     :new-map new-map
     :old-prov->new old-prov->new}))

(defn whole-pos-long [v]
  (cond
    (instance? Long v) (let [x (long v)] (when (pos? x) x))
    (instance? Integer v) (let [x (long v)] (when (pos? x) x))
    (instance? BigDecimal v) (let [^BigDecimal bd v]
                               (when (and (pos? (.signum bd))
                                          (zero? (.compareTo bd (.setScale bd 0 java.math.RoundingMode/DOWN))))
                                 (.longValueExact bd)))
    :else nil))

(defn price-order [rules raw]
  (let [oid (:order_id raw)
        ^LocalDate odate (LocalDate/parse ^String (:created_at raw))
        fuel (board-on-or-before (:fuel-idx rules) odate)]
    (if (nil? fuel)
      {:order_id oid :rejected "NO_PRICE_BOARD"}
      (let [f (:from raw)
            t (:to raw)
            fp (normalize-name (:province f))
            tp (normalize-name (:province t))
            provs (:provinces rules)]
        (if-not (and (contains? provs fp) (contains? provs tp))
          {:order_id oid :rejected "UNKNOWN_PROVINCE"}
          (let [pre-m (.isBefore odate ^LocalDate (:merger-date rules))
                fd (normalize-name (:district f))
                td (normalize-name (:district t))]
            (if (and pre-m (or (str/blank? fd) (str/blank? td)))
              {:order_id oid :rejected "MISSING_DISTRICT"}
              (let [wg (whole-pos-long (:weight_g raw))]
                (if (nil? wg)
                  {:order_id oid :rejected "BAD_WEIGHT"}
                  (let [l (:length_cm raw) w (:width_cm raw) h (:height_cm raw)
                        any-d (or (some? l) (some? w) (some? h))
                        vol-g (if-not any-d
                                0
                                (let [lv (whole-pos-long l) wv (whole-pos-long w) hv (whole-pos-long h)]
                                  (if (and lv wv hv)
                                    (quot (+ (* (long lv) (long wv) (long hv)) 4) 5)
                                    -1)))]
                    (if (neg? (long vol-g))
                      {:order_id oid :rejected "BAD_DIMENSIONS"}
                      (let [cg (max (long wg) (long vol-g))
                            res-addr (fn [addr p d]
                                       (let [w (normalize-name (:ward addr))]
                                         (if pre-m
                                           [p w p]
                                           (if (str/blank? d)
                                             (.get ^HashMap (:new-map rules) [p w])
                                             (.get ^HashMap (:old-map rules) [p d w])))))
                            fa (res-addr f fp fd)]
                        (if (nil? fa)
                          {:order_id oid :rejected (if (str/blank? fd) "UNKNOWN_NEW_ADDRESS" "UNKNOWN_WARD")}
                          (let [ta (res-addr t tp td)]
                            (if (nil? ta)
                              {:order_id oid :rejected (if (str/blank? td) "UNKNOWN_NEW_ADDRESS" "UNKNOWN_WARD")}
                              (let [[fnp fnw fdep] fa
                                    [tnp tnw tdep] ta
                                    post-r (not (.isBefore odate ^LocalDate (:roads-date rules)))
                                    dist-km (when post-r
                                              (if (= fdep tdep)
                                                0
                                                (get-in (:routes rules) [fdep tdep])))]
                                (if (and post-r (nil? dist-km))
                                  {:order_id oid :rejected "NO_ROUTE"}
                                  (let [regs (:regions rules)
                                        fr (get regs fnp)
                                        tr (get regs tnp)
                                        lane (cond
                                               (not= fnp tnp) (if (= fr tr) "SAME_REGION" "CROSS_REGION")
                                               pre-m (if (= fd td) "LOCAL" "SAME_PROVINCE")
                                               :else (if (= fnw tnw) "LOCAL" "SAME_PROVINCE"))
                                        lcfg (get-in (:fees rules) [:lanes (keyword lane)])
                                        veh (if post-r
                                              (if (<= (long dist-km) (long (:motorbike-max-km rules))) :motorbike :truck)
                                              (keyword (:vehicle lcfg)))
                                        extra-days (if post-r (quot (long dist-km) (long (:extra-day-km rules))) 0)
                                        transit (+ (long (:transit_days lcfg)) (long extra-days))
                                        hub-name (if (= veh :motorbike) fnp fr)
                                        ;; post-merger partition key (for pre-merger orders slipping past merger)
                                        part-hub (if (= veh :motorbike)
                                                   (or (.get ^HashMap (:old-prov->new rules) fnp) fnp)
                                                   fr)]
                                    {:order_id oid
                                     :odate odate
                                     :cg cg
                                     :veh veh
                                     :hub-name hub-name
                                     :part-key [veh part-hub]
                                     :transit transit
                                     :lane lane}))))))))))))))))))

(defn dispatch-one! [rules ^HashMap used-map item]
  (if (:rejected item)
    [(:order_id item) nil nil (:rejected item) 0 0]
    (let [^LocalDate odate (:odate item)
          cg (long (:cg item))
          veh (:veh item)
          hub-name (:hub-name item)
          cap-idx (:cap-idx rules)
          merger-date (:merger-date rules)
          old-prov->new (:old-prov->new rules)
          hub-for-day (fn [^LocalDate d]
                        (if (and (= veh :motorbike)
                                 (.isBefore odate ^LocalDate merger-date)
                                 (not (.isBefore d ^LocalDate merger-date)))
                          (or (.get ^HashMap old-prov->new hub-name) hub-name)
                          hub-name))
          cap0 (long (get-in (board-on-or-before cap-idx odate) [veh (hub-for-day odate)] 0))]
      (if (> cg cap0)
        [(:order_id item) nil nil "TOO_HEAVY" 0 1]
        (loop [^LocalDate day odate
               slips 0
               probes 1]
          (let [h (hub-for-day day)
                cap (long (get-in (board-on-or-before cap-idx day) [veh h] 0))
                k [veh h day]
                cur (long (or (.get used-map k) 0))]
            (if (<= (+ cur cg) cap)
              (do
                (.put used-map k (+ cur cg))
                [(:order_id item) day (.plusDays day (long (:transit item))) nil slips probes])
              (recur (.plusDays day 1) (inc slips) (inc probes)))))))))

(defn run-serial-dispatch [rules priced-items]
  (let [used (HashMap.)
        dedup (HashMap.)
        n (count priced-items)
        out (object-array n)]
    (dotimes [i n]
      (let [it (nth priced-items i)
            oid (:order_id it)
            prev (.get dedup oid)]
        (if prev
          (aset out i prev)
          (let [res (dispatch-one! rules used it)]
            (.put dedup oid res)
            (aset out i res)))))
    out))

(defn run-partitioned-dispatch [rules priced-items n-threads]
  ;; Stage 1: dedup by order_id (serial, keeping first occurrence) and group into per-hub arrival-ordered vectors
  (let [dedup-idx (HashMap.)
        buckets (HashMap.)
        n (count priced-items)
        out (object-array n)
        dup-of (int-array n -1)]
    (dotimes [i n]
      (let [it (nth priced-items i)
            oid (:order_id it)
            first-i (.get dedup-idx oid)]
        (if (some? first-i)
          (aset dup-of i (int first-i))
          (do
            (.put dedup-idx oid i)
            (if (:rejected it)
              (aset out i [oid nil nil (:rejected it) 0 0])
              (let [pk (:part-key it)
                    ^java.util.ArrayList lst (or (.get buckets pk)
                                                 (let [a (java.util.ArrayList.)]
                                                   (.put buckets pk a)
                                                   a))]
                (.add lst [i it])))))))
    ;; Stage 2: run one independent arrival-ordered allocator per post-merger hub in parallel
    (let [pool (Executors/newFixedThreadPool (int n-threads))
          futs (mapv (fn [entry]
                       (let [^java.util.ArrayList lst (.getValue ^java.util.Map$Entry entry)]
                         (CompletableFuture/runAsync
                          (reify Runnable
                            (run [_]
                              (let [used (HashMap.)
                                    m (.size lst)]
                                (dotimes [j m]
                                  (let [[orig-i it] (.get lst j)]
                                    (aset out (int orig-i) (dispatch-one! rules used it)))))))
                          pool)))
                     (.entrySet buckets))]
      (doseq [^CompletableFuture f futs] (.get f))
      (.shutdown pool)
      ;; Fill duplicate slots
      (dotimes [i n]
        (let [src-i (aget dup-of i)]
          (when (>= src-i 0)
            (aset out i (aget out src-i)))))
      out)))

(defn median [xs]
  (let [s (sort xs)]
    (nth s (quot (count s) 2))))

(defn bench-scenario [{:keys [name data_dir orders_file total_hubs zipf_s burst_mode]}]
  (let [rules (load-rules data_dir)
        lines (with-open [r (io/reader orders_file)] (vec (line-seq r)))
        ;; Full parse + price + serial dispatch timing (warmup 1 + 3 runs)
        run-full (fn []
                   (let [t0 (System/nanoTime)
                         priced (mapv #(price-order rules (j/read-value ^String % mapper)) lines)
                         _ (run-serial-dispatch rules priced)]
                     (/ (- (System/nanoTime) t0) 1e6)))
        _ (run-full)
        full-ms (mapv (fn [_] (run-full)) (range 3))
        ;; Pre-priced items for pure dispatch comparison (isolating hub-allocator partition stage)
        priced (mapv #(price-order rules (j/read-value ^String % mapper)) lines)
        ;; Warmup both dispatchers
        ser-ref (run-serial-dispatch rules priced)
        par-ref (run-partitioned-dispatch rules priced 8)
        ;; Verify 100% exact parity on every order
        mismatches (loop [i 0 c 0]
                     (if (= i (alength ^objects ser-ref))
                       c
                       (let [a (aget ^objects ser-ref i)
                             b (aget ^objects par-ref i)]
                         (recur (inc i) (if (= (subvec a 0 4) (subvec b 0 4)) c (inc c))))))
        _ (when (pos? mismatches)
            (throw (ex-info "Parity failure!" {:scenario name :mismatches mismatches})))
        ;; Measure 5 interleaved rounds of serial vs partitioned dispatch (8 threads)
        ser-times (atom [])
        par-times (atom [])
        _ (dotimes [_ 2]
            (run-serial-dispatch rules priced)
            (run-partitioned-dispatch rules priced 8))
        _ (dotimes [_ 5]
            (let [t0 (System/nanoTime)]
              (run-serial-dispatch rules priced)
              (swap! ser-times conj (/ (- (System/nanoTime) t0) 1e6)))
            (let [t0 (System/nanoTime)]
              (run-partitioned-dispatch rules priced 8)
              (swap! par-times conj (/ (- (System/nanoTime) t0) 1e6))))
        ;; Compute slip and hub-share statistics from ser-ref + priced
        quoted-n (atom 0)
        slipped-n (atom 0)
        sum-slips (atom 0)
        sum-probes (atom 0)
        slip-list (java.util.ArrayList.)
        hub-orders (HashMap.)
        hub-probes (HashMap.)
        _ (dotimes [i (count priced)]
            (let [it (nth priced i)
                  res (aget ^objects ser-ref i)
                  [_ pday _ rej slips probes] res]
              (when (and (nil? rej) (some? pday))
                (swap! quoted-n inc)
                (when (pos? (long slips)) (swap! slipped-n inc))
                (swap! sum-slips + (long slips))
                (swap! sum-probes + (long probes))
                (.add slip-list (long slips))
                (let [pk (:part-key it)]
                  (.put hub-orders pk (inc (long (or (.get hub-orders pk) 0))))
                  (.put hub-probes pk (+ (long probes) (long (or (.get hub-probes pk) 0))))))))
        slips-sorted (long-array (.size slip-list))
        _ (dotimes [i (.size slip-list)] (aset slips-sorted i (long (.get slip-list i))))
        _ (Arrays/sort slips-sorted)
        qn (max 1 @quoted-n)
        p95-slip (if (pos? (alength slips-sorted)) (aget slips-sorted (int (* 0.95 (dec (alength slips-sorted))))) 0)
        max-slip (if (pos? (alength slips-sorted)) (aget slips-sorted (dec (alength slips-sorted))) 0)
        top-ord-entry (apply max-key val (into {} hub-orders))
        top-prb-entry (apply max-key val (into {} hub-probes))
        p-max (/ (double (val top-ord-entry)) (double qn))
        w-max (/ (double (val top-prb-entry)) (double (max 1 @sum-probes)))
        ser-med (median @ser-times)
        par-med (median @par-times)
        speedup (/ ser-med par-med)]
    {:name name
     :hubs total_hubs
     :zipf zipf_s
     :burst burst_mode
     :quoted qn
     :slipped-pct (* 100.0 (/ (double @slipped-n) (double qn)))
     :mean-slip (/ (double @sum-slips) (double qn))
     :p95-slip p95-slip
     :max-slip max-slip
     :total-probes @sum-probes
     :busiest-hub (str (clojure.core/name (first (key top-ord-entry))) ":" (second (key top-ord-entry)))
     :p-max p-max
     :ceil-order (/ 1.0 p-max)
     :w-max w-max
     :ceil-work (/ 1.0 w-max)
     :full-med-ms (median full-ms)
     :full-min-ms (apply min full-ms)
     :full-max-ms (apply max full-ms)
     :ser-disp-med-ms ser-med
     :ser-disp-min-ms (apply min @ser-times)
     :ser-disp-max-ms (apply max @ser-times)
     :par-disp-med-ms par-med
     :par-disp-min-ms (apply min @par-times)
     :par-disp-max-ms (apply max @par-times)
     :speedup speedup
     :parity-mismatches mismatches}))

(defn -main [& [manifest-path real-data-dir real-100k-path]]
  (let [manifest (j/read-value (io/file manifest-path) mapper)
        scenarios (cond-> manifest
                    (and real-data-dir real-100k-path)
                    (conj {:name "real-load-100k"
                           :data_dir real-data-dir
                           :orders_file real-100k-path
                           :total_hubs 7
                           :zipf_s "real"
                           :burst_mode "real-1111"}))]
    (println (format "%-18s %4s %6s %7s %7s %4s %10s %6s %6s %6s %6s %7s %7s %7s %6s"
                     "Scenario" "Hubs" "Slip%" "AvgSlp" "P95Slp" "MaxS" "Probes" "p_max" "1/p" "w_max" "1/w" "FullMs" "SerMs" "ParMs" "SpdUp"))
    (doseq [sc scenarios]
      (let [r (bench-scenario sc)]
        (println (format "%-18s %4d %5.1f%% %7.2f %7d %4d %10d %5.1f%% %5.2fx %5.1f%% %5.2fx %7.1f %7.1f %7.1f %5.2fx | hub=%s range=[%.1f..%.1f]/[%.1f..%.1f] diffs=%d"
                         (:name r) (:hubs r) (:slipped-pct r) (:mean-slip r) (:p95-slip r) (:max-slip r)
                         (:total-probes r) (* 100.0 (:p-max r)) (:ceil-order r)
                         (* 100.0 (:w-max r)) (:ceil-work r)
                         (:full-med-ms r) (:ser-disp-med-ms r) (:par-disp-med-ms r) (:speedup r)
                         (:busiest-hub r)
                         (:ser-disp-min-ms r) (:ser-disp-max-ms r)
                         (:par-disp-min-ms r) (:par-disp-max-ms r)
                         (:parity-mismatches r)))))))
