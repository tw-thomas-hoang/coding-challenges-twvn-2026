(ns vtlock.bench
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as j])
  (:import [java.io BufferedWriter ByteArrayOutputStream OutputStreamWriter]
           [java.security MessageDigest]
           [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util Arrays HashMap PriorityQueue]
           [java.util.concurrent Executors Future]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (j/object-mapper {:decode-key-fn true :bigdecimals true}))
(def ^:private write-mapper (j/object-mapper {}))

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
  (let [read-json (fn [n] (j/read-value (io/file data-dir n) read-mapper))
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

(defn reject-map [oid reason]
  {:order_id oid :status "rejected" :lane nil :chargeable_g nil
   :base nil :surcharge nil :total nil :distance_km nil
   :pickup_date nil :promised_date nil :duplicate false :reason reason})

(defn price-line [rules ^String line mode lock-obj ^HashMap shared-cache]
  (let [raw (j/read-value line read-mapper)
        oid (:order_id raw)
        ^LocalDate odate (LocalDate/parse ^String (:created_at raw))
        fuel (board-on-or-before (:fuel-idx rules) odate)]
    (if (nil? fuel)
      {:order_id oid :rejected (reject-map oid "NO_PRICE_BOARD")}
      (let [f (:from raw)
            t (:to raw)
            fp (normalize-name (:province f))
            tp (normalize-name (:province t))
            provs (:provinces rules)]
        (if-not (and (contains? provs fp) (contains? provs tp))
          {:order_id oid :rejected (reject-map oid "UNKNOWN_PROVINCE")}
          (let [pre-m (.isBefore odate ^LocalDate (:merger-date rules))
                fd (normalize-name (:district f))
                td (normalize-name (:district t))]
            (if (and pre-m (or (str/blank? fd) (str/blank? td)))
              {:order_id oid :rejected (reject-map oid "MISSING_DISTRICT")}
              (let [wg (whole-pos-long (:weight_g raw))]
                (if (nil? wg)
                  {:order_id oid :rejected (reject-map oid "BAD_WEIGHT")}
                  (let [l (:length_cm raw) w (:width_cm raw) h (:height_cm raw)
                        any-d (or (some? l) (some? w) (some? h))
                        vol-g (if-not any-d
                                0
                                (let [lv (whole-pos-long l) wv (whole-pos-long w) hv (whole-pos-long h)]
                                  (if (and lv wv hv)
                                    (quot (+ (* (long lv) (long wv) (long hv)) 4) 5)
                                    -1)))]
                    (if (neg? (long vol-g))
                      {:order_id oid :rejected (reject-map oid "BAD_DIMENSIONS")}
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
                          {:order_id oid :rejected (reject-map oid (if (str/blank? fd) "UNKNOWN_NEW_ADDRESS" "UNKNOWN_WARD"))}
                          (let [ta (res-addr t tp td)]
                            (if (nil? ta)
                              {:order_id oid :rejected (reject-map oid (if (str/blank? td) "UNKNOWN_NEW_ADDRESS" "UNKNOWN_WARD"))}
                              (let [[fnp fnw fdep] fa
                                    [tnp tnw tdep] ta
                                    post-r (not (.isBefore odate ^LocalDate (:roads-date rules)))
                                    dist-km (when post-r
                                              (if (= fdep tdep)
                                                0
                                                (if (= mode :locking-cpu)
                                                  (locking lock-obj
                                                    (let [k [fdep tdep]
                                                          hit (.get shared-cache k)]
                                                      (if (some? hit)
                                                        (when-not (= hit :none) hit)
                                                        (let [v (get-in (:routes rules) k)]
                                                          (.put shared-cache k (if (some? v) v :none))
                                                          v))))
                                                  (get-in (:routes rules) [fdep tdep]))))]
                                (if (and post-r (nil? dist-km))
                                  {:order_id oid :rejected (reject-map oid "NO_ROUTE")}
                                  (let [regs (:regions rules)
                                        fr (get regs fnp)
                                        tr (get regs tnp)
                                        lane (cond
                                               (not= fnp tnp) (if (= fr tr) "SAME_REGION" "CROSS_REGION")
                                               pre-m (if (= fd td) "LOCAL" "SAME_PROVINCE")
                                               :else (if (= fnw tnw) "LOCAL" "SAME_PROVINCE"))
                                        fees (:fees rules)
                                        lcfg (get-in fees [:lanes (keyword lane)])
                                        first-g (long (:first_block_g fees))
                                        extra-g (long (:extra_block_g fees))
                                        first-fee (long (:first_block lcfg))
                                        extra-fee (long (:per_extra_block lcfg))
                                        base (if (<= cg first-g)
                                               first-fee
                                               (+ first-fee (* extra-fee (quot (+ (- cg first-g) (dec extra-g)) extra-g))))
                                        veh (if post-r
                                              (if (<= (long dist-km) (long (:motorbike-max-km rules))) :motorbike :truck)
                                              (keyword (:vehicle lcfg)))
                                        ref-price (long (get-in fees [:fuel veh :reference_price]))
                                        cur-price (long (if (= veh :motorbike) (:petrol fuel) (:diesel fuel)))
                                        steps (if (> cur-price ref-price) (quot (- cur-price ref-price) 1000) 0)
                                        pct (min (long (:cap_percent fees))
                                                 (* steps (long (:surcharge_percent_per_step fees))))
                                        surcharge (quot (* base pct) 100)
                                        raw-total (+ base surcharge)
                                        total (* 1000 (quot (+ raw-total 500) 1000))
                                        extra-days (if post-r (quot (long dist-km) (long (:extra-day-km rules))) 0)
                                        transit (+ (long (:transit_days lcfg)) (long extra-days))
                                        hub-name (if (= veh :motorbike) fnp fr)]
                                    {:order_id oid
                                     :odate odate
                                     :lane lane
                                     :cg cg
                                     :base base
                                     :surcharge surcharge
                                     :total total
                                     :dist-km dist-km
                                     :veh veh
                                     :hub-name hub-name
                                     :transit transit}))))))))))))))))))

(defn dispatch-and-hash [rules priced-batches]
  (let [used (HashMap.)
        dedup (HashMap.)
        cap-idx (:cap-idx rules)
        merger-date (:merger-date rules)
        old-prov->new (:old-prov->new rules)
        md (MessageDigest/getInstance "SHA-256")
        baos (ByteArrayOutputStream. 65536)
        bw (BufferedWriter. (OutputStreamWriter. baos "UTF-8") 65536)
        emit! (fn [m]
                (.write bw (j/write-value-as-string m write-mapper))
                (.write bw "\n")
                (when (> (.size baos) 32768)
                  (.flush bw)
                  (.update md (.toByteArray baos))
                  (.reset baos)))]
    (doseq [batch priced-batches
            it batch]
      (let [oid (:order_id it)
            prev (.get dedup oid)]
        (if prev
          (emit! (assoc prev :duplicate true))
          (let [out (if-let [rej (:rejected it)]
                      rej
                      (let [^LocalDate odate (:odate it)
                            cg (long (:cg it))
                            veh (:veh it)
                            hub-name (:hub-name it)
                            hub-for-day (fn [^LocalDate d]
                                          (if (and (= veh :motorbike)
                                                   (.isBefore odate ^LocalDate merger-date)
                                                   (not (.isBefore d ^LocalDate merger-date)))
                                            (or (.get ^HashMap old-prov->new hub-name) hub-name)
                                            hub-name))
                            cap0 (long (get-in (board-on-or-before cap-idx odate) [veh (hub-for-day odate)] 0))]
                        (if (> cg cap0)
                          (reject-map oid "TOO_HEAVY")
                          (loop [^LocalDate day odate]
                            (let [h (hub-for-day day)
                                  cap (long (get-in (board-on-or-before cap-idx day) [veh h] 0))
                                  k [veh h day]
                                  cur (long (or (.get used k) 0))]
                              (if (<= (+ cur cg) cap)
                                (do
                                  (.put used k (+ cur cg))
                                  {:order_id oid :status "quoted" :lane (:lane it)
                                   :chargeable_g cg :base (:base it) :surcharge (:surcharge it)
                                   :total (:total it) :distance_km (:dist-km it)
                                   :pickup_date (.toString day)
                                   :promised_date (.toString (.plusDays day (long (:transit it))))
                                   :duplicate false :reason nil})
                                (recur (.plusDays day 1))))))))]
            (.put dedup oid out)
            (emit! out)))))
    (.flush bw)
    (.update md (.toByteArray baos))
    (apply str (map #(format "%02x" (bit-and % 0xff)) (.digest md)))))

(defn run-vt-batched [rules batches mode]
  (let [exec (Executors/newVirtualThreadPerTaskExecutor)
        lock-obj (Object.)
        shared-cache (HashMap.)
        ;; For :locking-park, each batch takes a distinct lock-obj-per-task OR shares 1 lock?
        ;; To isolate pinning from pure single-lock serialization, give each batch its own lock
        ;; so tasks are logically independent (zero lock contention) yet park inside synchronized!
        ;; On JDK 21, parking inside synchronized pins carrier threads (blocking other virtual threads
        ;; once > #carriers are pinned). On JDK 24+ (JEP 491), virtual threads unmount cleanly!
        futs (mapv (fn [batch]
                     (.submit exec
                              ^java.util.concurrent.Callable
                              (reify java.util.concurrent.Callable
                                (call [_]
                                  (let [res (mapv #(price-line rules % mode lock-obj shared-cache) batch)]
                                    (when (= mode :locking-park)
                                      (let [local-lock (Object.)]
                                        (locking local-lock
                                          (Thread/sleep 2))))
                                    res)))))
                   batches)
        priced (mapv (fn [^Future f] (.get f)) futs)]
    (.shutdown exec)
    (dispatch-and-hash rules priced)))

(defn median [xs]
  (let [s (sort xs)]
    (nth s (quot (count s) 2))))

(defn -main [& [data-dir orders-file mode-str runs-str]]
  (let [rules (load-rules data-dir)
        lines (with-open [r (io/reader orders-file)] (vec (line-seq r)))
        batches (vec (partition-all 256 lines))
        mode (keyword (or mode-str "no-locking"))
        runs (Integer/parseInt (or runs-str "5"))
        ;; 2 warmups
        ref-sha (run-vt-batched rules batches mode)
        _ (run-vt-batched rules batches mode)
        times (mapv (fn [_]
                      (let [t0 (System/nanoTime)
                            sha (run-vt-batched rules batches mode)
                            ms (/ (- (System/nanoTime) t0) 1e6)]
                        (when (not= sha ref-sha)
                          (throw (ex-info "SHA mismatch!" {:expected ref-sha :got sha})))
                        ms))
                    (range runs))
        med (median times)
        n (count lines)]
    (println (format "jdk=%s mode=%s orders=%d runs=%d median_ms=%.1f min_ms=%.1f max_ms=%.1f throughput=%.0f_ops_s sha256=%s"
                     (System/getProperty "java.version")
                     (name mode) n runs med (apply min times) (apply max times)
                     (/ (* 1000.0 n) med)
                     ref-sha))))
