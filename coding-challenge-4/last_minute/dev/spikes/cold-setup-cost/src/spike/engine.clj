(ns spike.engine
  (:gen-class)
  (:require [charred.api :as charred]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as jsonista])
  (:import [java.io BufferedReader BufferedWriter FileInputStream FileOutputStream InputStreamReader OutputStreamWriter]
           [java.math BigDecimal]
           [java.nio.charset StandardCharsets]
           [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util ArrayList Arrays HashMap Locale PriorityQueue]))

(set! *warn-on-reflection* true)

;; ---- Normalization ----

(def ^:private prefix-pattern
  (re-pattern
   (Normalizer/normalize
    "^(?:thành phố|thị trấn|thị xã|phường|huyện|quận|tỉnh|tp|tx|tt|xã|q|h|p|x)(?:\\.\\s*|\\s+)"
    Normalizer$Form/NFC)))

(defn normalize-name ^String [^String s]
  (when (some? s)
    (let [nfc (Normalizer/normalize s Normalizer$Form/NFC)
          trimmed (-> nfc str/trim (str/replace #" +" " "))
          lower (.toLowerCase ^String trimmed Locale/ROOT)]
      (str/replace-first lower prefix-pattern ""))))

;; ---- Effective-dated board lookups (E1 variants) ----

(defn make-sorted-map-boards [boards]
  (into (sorted-map) (map (fn [b] [(:effective_from b) b]) boards)))

(defn lookup-vec-bsearch [smap ^String date-str]
  (when-let [e (first (rsubseq smap <= date-str))]
    (val e)))

(defn make-vec-boards [boards]
  (let [sorted (vec (sort-by :effective_from boards))
        dates (into-array String (map :effective_from sorted))]
    {:dates dates :boards sorted}))

(defn lookup-vec-bsearch [{:keys [^"[Ljava.lang.String;" dates boards]} ^String date-str]
  (let [idx (Arrays/binarySearch dates date-str)]
    (if (>= idx 0)
      (nth boards idx)
      (let [ins (- (- idx) 1)
            prev (dec ins)]
        (when (>= prev 0)
          (nth boards prev))))))

(defn make-day-index-boards
  "Precomputes a HashMap of ISO date string -> board from min-date through max-date (inclusive),
   falling back to last board for dates beyond max-date."
  [boards ^String max-date-str]
  (let [sorted (vec (sort-by :effective_from boards))
        ^String first-d (:effective_from (first sorted))
        ^String last-d (:effective_from (peek sorted))
        last-board (peek sorted)
        end-d (if (pos? (compare max-date-str last-d)) max-date-str last-d)
        m (HashMap.)
        n (count sorted)]
    (loop [^LocalDate cur (LocalDate/parse first-d)
           end (LocalDate/parse end-d)
           bi (long 0)]
      (when (not (.isAfter cur end))
        (let [cs (.toString cur)
              bi' (loop [i (long bi)]
                    (if (and (< (inc i) n)
                             (<= (compare (:effective_from (nth sorted (inc i))) cs) 0))
                      (recur (inc i))
                      i))]
          (.put m cs (nth sorted bi'))
          (recur (.plusDays cur 1) end bi'))))
    {:map m :first-d first-d :end-d end-d :last-board last-board}))

(defn lookup-day-index [{:keys [^HashMap map ^String first-d ^String end-d last-board]} ^String date-str]
  (if (neg? (compare date-str first-d))
    nil
    (or (.get map date-str)
        (when (pos? (compare date-str end-d))
          last-board))))

;; ---- Shortest route (Dijkstra, cached per depot pair) ----

(defn- dijkstra [adj ^String src ^String dst]
  (let [dist (HashMap.)
        pq (PriorityQueue. 16 (reify java.util.Comparator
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
              (recur))))))))

(defn shortest-distance [roads ^String a ^String b]
  (if (= a b)
    (long 0)
    (let [{:keys [adj cache nodes]} roads]
      (if (and (contains? nodes a) (contains? nodes b))
        (let [k (if (neg? (compare a b)) [a b] [b a])
              v (.get ^HashMap cache k)]
          (if (some? v)
            (when (>= (long v) 0) (long v))
            (let [res (dijkstra adj a b)]
              (.put ^HashMap cache k (long (if (some? res) res -1)))
              res)))
        nil))))

;; ---- Data loading ----

(defn- read-json-file [path kw?]
  (charred/read-json (io/file path)
                     :key-fn (if kw? keyword str)
                     :bigdec true))

(defn load-rules [^String data-dir]
  (let [fees-raw (read-json-file (str data-dir "/fees.json") true)
        provs-raw (read-json-file (str data-dir "/provinces.json") false)
        regions-raw (read-json-file (str data-dir "/regions.json") false)
        fuel-raw (read-json-file (str data-dir "/fuel-prices.json") true)
        cap-raw (read-json-file (str data-dir "/capacity.json") false)
        roads-raw (read-json-file (str data-dir "/roads.json") true)
        csv-rows (with-open [r (io/reader (str data-dir "/mapping.csv") :encoding "UTF-8")]
                   (doall (charred/read-csv r)))
        ;; Parse mapping.csv
        data-rows (rest csv-rows)
        merger-date (nth (first data-rows) 5)
        old->new (HashMap.)
        new->info (HashMap.)
        old-prov->new-prov (HashMap.)
        _ (doseq [[op od ow np nw _ef] data-rows]
            (let [nop (normalize-name op)
                  nod (normalize-name od)
                  now (normalize-name ow)
                  nnp (normalize-name np)
                  nnw (normalize-name nw)
                  info {:province nnp :ward nnw :depot nop}]
              (.put old->new [nop nod now] info)
              (.put new->info [nnp nnw] info)
              (.put old-prov->new-prov nop nnp)))
        ;; Provinces & regions
        provinces (set (map normalize-name provs-raw))
        regions (into {} (map (fn [[p reg]] [(normalize-name p) (normalize-name reg)]) regions-raw))
        ;; Fuel boards
        fuel-boards (make-vec-boards fuel-raw)
        ;; Capacity boards (kg -> g)
        cap-norm (mapv (fn [b]
                         {:effective_from (get b "effective_from")
                          :motorbike (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                                   (get b "motorbike_kg_per_day")))
                          :truck (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                               (get b "truck_kg_per_day")))})
                       cap-raw)
        cap-boards (make-vec-boards cap-norm)
        ;; Roads graph
        adj (reduce (fn [g {:keys [from to km]}]
                      (let [nf (normalize-name from)
                            nt (normalize-name to)
                            w (long km)]
                        (-> g
                            (update nf (fnil conj []) [nt w])
                            (update nt (fnil conj []) [nf w]))))
                    {}
                    (:roads roads-raw))
        roads {:effective_from (:effective_from roads-raw)
               :motorbike_max_km (long (:motorbike_max_km roads-raw))
               :extra_day_km (long (:extra_day_km roads-raw))
               :adj adj
               :nodes (set (keys adj))
               :cache (HashMap.)}
        ;; Fees
        lanes (into {} (map (fn [[k v]]
                              [(name k) {:first_block (long (:first_block v))
                                         :per_extra_block (long (:per_extra_block v))
                                         :vehicle (:vehicle v)
                                         :transit_days (long (:transit_days v))}])
                            (:lanes fees-raw)))
        fuel-cfg {"motorbike" {:type (keyword (get-in fees-raw [:fuel :motorbike :type]))
                               :ref (long (get-in fees-raw [:fuel :motorbike :reference_price]))}
                  "truck" {:type (keyword (get-in fees-raw [:fuel :truck :type]))
                           :ref (long (get-in fees-raw [:fuel :truck :reference_price]))}}]
    {:fees {:first_block_g (long (:first_block_g fees-raw))
            :extra_block_g (long (:extra_block_g fees-raw))
            :lanes lanes
            :fuel fuel-cfg
            :surcharge_percent_per_step (long (:surcharge_percent_per_step fees-raw))
            :cap_percent (long (:cap_percent fees-raw))}
     :provinces provinces
     :regions regions
     :fuel-boards fuel-boards
     :cap-boards cap-boards
     :merger-date merger-date
     :old->new old->new
     :new->info new->info
     :old-prov->new-prov old-prov->new-prov
     :roads roads}))

;; ---- Whole-number parsing ----

(defn parse-pos-whole [x]
  (cond
    (instance? Long x) (let [v (long x)] (when (pos? v) v))
    (instance? Integer x) (let [v (long x)] (when (pos? v) v))
    (instance? BigDecimal x)
    (let [^BigDecimal bd x]
      (when (and (pos? (.signum bd))
                 (<= (.scale (.stripTrailingZeros bd)) 0))
        (try (.longValueExact bd) (catch ArithmeticException _ nil))))
    (instance? clojure.lang.BigInt x)
    (when (pos? x) (long x))
    (instance? Double x)
    (let [d (double x)]
      (when (and (Double/isFinite d) (> d 0.0) (== d (Math/floor d)))
        (long d)))
    :else nil))

;; ---- Quote output helpers ----

(defn rejected-quote [order-id reason dup?]
  {:order_id order-id
   :status "rejected"
   :lane nil
   :chargeable_g nil
   :base nil
   :surcharge nil
   :total nil
   :distance_km nil
   :pickup_date nil
   :promised_date nil
   :duplicate (boolean dup?)
   :reason reason})

;; ---- Pure stage: validate + map + route + price + TOO_HEAVY ----

(defn prepare-order
  "Pure per-order computation (independent of earlier orders).
   Returns either {:kind :rejected :quote {...}} or {:kind :priced ...}."
  [rules order]
  (let [order-id (:order_id order)
        ^String created-at (:created_at order)
        from (:from order)
        to (:to order)
        ^String merger-date (:merger-date rules)
        pre-merger? (neg? (compare created-at merger-date))
        fuel-board (lookup-vec-bsearch (:fuel-boards rules) created-at)]
    (if (nil? fuel-board)
      {:kind :rejected :order-id order-id :quote (rejected-quote order-id "NO_PRICE_BOARD" false)}
      (let [from-prov (normalize-name (:province from))
            to-prov (normalize-name (:province to))
            provinces (:provinces rules)]
        (if (not (and (contains? provinces from-prov) (contains? provinces to-prov)))
          {:kind :rejected :order-id order-id :quote (rejected-quote order-id "UNKNOWN_PROVINCE" false)}
          (let [from-dist (:district from)
                to-dist (:district to)]
            (if (and pre-merger? (or (str/blank? from-dist) (str/blank? to-dist)))
              {:kind :rejected :order-id order-id :quote (rejected-quote order-id "MISSING_DISTRICT" false)}
              (let [w (parse-pos-whole (:weight_g order))]
                (if (nil? w)
                  {:kind :rejected :order-id order-id :quote (rejected-quote order-id "BAD_WEIGHT" false)}
                  (let [rl (:length_cm order)
                        rw (:width_cm order)
                        rh (:height_cm order)
                        any-dim? (or (some? rl) (some? rw) (some? rh))
                        dims-ok? (if (not any-dim?)
                                   true
                                   (and (some? (parse-pos-whole rl))
                                        (some? (parse-pos-whole rw))
                                        (some? (parse-pos-whole rh))))]
                    (if (not dims-ok?)
                      {:kind :rejected :order-id order-id :quote (rejected-quote order-id "BAD_DIMENSIONS" false)}
                      (let [vol-g (if any-dim?
                                    (let [l (long (parse-pos-whole rl))
                                          wi (long (parse-pos-whole rw))
                                          h (long (parse-pos-whole rh))]
                                      (quot (+ (* l wi h) 4) 5))
                                    0)
                            chargeable-g (long (max (long w) (long vol-g)))
                            ;; Post-merger mapping (from first, then to)
                            resolve-addr
                            (fn [addr norm-prov]
                              (let [d (:district addr)
                                    nw (normalize-name (:ward addr))]
                                (if (not (str/blank? d))
                                  (if-let [info (.get ^HashMap (:old->new rules) [norm-prov (normalize-name d) nw])]
                                    {:ok info}
                                    {:err "UNKNOWN_WARD"})
                                  (if-let [info (.get ^HashMap (:new->info rules) [norm-prov nw])]
                                    {:ok info}
                                    {:err "UNKNOWN_NEW_ADDRESS"}))))
                            mapped (when (not pre-merger?)
                                     (let [rf (resolve-addr from from-prov)]
                                       (if (:err rf)
                                         rf
                                         (let [rt (resolve-addr to to-prov)]
                                           (if (:err rt)
                                             rt
                                             {:from (:ok rf) :to (:ok rt)})))))]
                        (if (:err mapped)
                          {:kind :rejected :order-id order-id :quote (rejected-quote order-id (:err mapped) false)}
                          (let [roads (:roads rules)
                                post-roads? (>= (compare created-at (:effective_from roads)) 0)
                                dist-km (when post-roads?
                                          (shortest-distance roads
                                                             (:depot (:from mapped))
                                                             (:depot (:to mapped))))]
                            (if (and post-roads? (nil? dist-km))
                              {:kind :rejected :order-id order-id :quote (rejected-quote order-id "NO_ROUTE" false)}
                              (let [regions (:regions rules)
                                    ;; Lane
                                    lane
                                    (if pre-merger?
                                      (if (= from-prov to-prov)
                                        (if (= (normalize-name from-dist) (normalize-name to-dist))
                                          "LOCAL"
                                          "SAME_PROVINCE")
                                        (if (= (get regions from-prov) (get regions to-prov))
                                          "SAME_REGION"
                                          "CROSS_REGION"))
                                      (let [fp (:province (:from mapped))
                                            tp (:province (:to mapped))]
                                        (if (= fp tp)
                                          (if (= (:ward (:from mapped)) (:ward (:to mapped)))
                                            "LOCAL"
                                            "SAME_PROVINCE")
                                          (if (= (get regions fp) (get regions tp))
                                            "SAME_REGION"
                                            "CROSS_REGION"))))
                                    fees (:fees rules)
                                    lane-cfg (get (:lanes fees) lane)
                                    vehicle (if post-roads?
                                              (if (<= (long dist-km) (long (:motorbike_max_km roads)))
                                                "motorbike"
                                                "truck")
                                              (:vehicle lane-cfg))
                                    extra-days (if post-roads?
                                                 (quot (long dist-km) (long (:extra_day_km roads)))
                                                 0)
                                    ;; Base fee
                                    fb-g (long (:first_block_g fees))
                                    eb-g (long (:extra_block_g fees))
                                    base (if (<= chargeable-g fb-g)
                                           (long (:first_block lane-cfg))
                                           (let [over (- chargeable-g fb-g)
                                                 blocks (quot (+ over (dec eb-g)) eb-g)]
                                             (+ (long (:first_block lane-cfg))
                                                (* blocks (long (:per_extra_block lane-cfg))))))
                                    ;; Surcharge
                                    fcfg (get (:fuel fees) vehicle)
                                    fprice (long (get fuel-board (:type fcfg)))
                                    steps (max 0 (quot (- fprice (long (:ref fcfg))) 1000))
                                    pct (min (long (:cap_percent fees))
                                             (* steps (long (:surcharge_percent_per_step fees))))
                                    surcharge (quot (* base pct) 100)
                                    total (* (quot (+ base surcharge 500) 1000) 1000)
                                    ;; Hub info for order date & potential post-merger slip
                                    origin-prov-on-order (if pre-merger? from-prov (:province (:from mapped)))
                                    origin-prov-post-merger (or (.get ^HashMap (:old-prov->new-prov rules) origin-prov-on-order)
                                                                origin-prov-on-order)
                                    origin-region (get regions origin-prov-on-order)
                                    cap-board-order (lookup-vec-bsearch (:cap-boards rules) created-at)
                                    cap-order-g (long (if (= vehicle "motorbike")
                                                        (get (:motorbike cap-board-order) origin-prov-on-order)
                                                        (get (:truck cap-board-order) origin-region)))]
                                (if (> chargeable-g cap-order-g)
                                  {:kind :rejected :order-id order-id :quote (rejected-quote order-id "TOO_HEAVY" false)}
                                  {:kind :priced
                                   :order-id order-id
                                   :created-at created-at
                                   :lane lane
                                   :chargeable-g chargeable-g
                                   :base base
                                   :surcharge surcharge
                                   :total total
                                   :distance-km dist-km
                                   :vehicle vehicle
                                   :origin-prov-on-order origin-prov-on-order
                                   :origin-prov-post-merger origin-prov-post-merger
                                   :origin-region origin-region
                                   :total-transit-days (+ (long (:transit_days lane-cfg)) (long extra-days))})))))))))))))))))

;; ---- Single-writer dispatch shell (mutable HashMaps for 1M speed) ----

(defn make-fast-state []
  {:seen (HashMap. 16384)
   :hub-load (HashMap. 1024)})

(defn- hub-key-for-day [rules prepared ^String day-str]
  (if (= (:vehicle prepared) "truck")
    [:truck (:origin-region prepared)]
    (let [prov (if (>= (compare day-str (:merger-date rules)) 0)
                 (:origin-prov-post-merger prepared)
                 (:origin-prov-on-order prepared))]
      [:motorbike prov])))

(defn- cap-for-day ^long [rules cap-board hub-key]
  (let [veh (nth hub-key 0)
        hname (nth hub-key 1)]
    (long (if (= veh :motorbike)
            (get (:motorbike cap-board) hname)
            (get (:truck cap-board) hname)))))

(defn dispatch-fast!
  "Applies dedup + ordered hub allocation to a prepared order.
   Stores the serialized JSON line with duplicate=true in :seen so 1M seen orders stay compact."
  [rules state prepared write-json-fn]
  (let [^HashMap seen (:seen state)
        ^HashMap hub-load (:hub-load state)
        order-id (:order-id prepared)]
    (if-let [dup-line (.get seen order-id)]
      dup-line
      (let [q (if (= (:kind prepared) :rejected)
                (:quote prepared)
                (let [chargeable-g (long (:chargeable-g prepared))
                      start-date (LocalDate/parse ^String (:created-at prepared))]
                  (loop [^LocalDate d start-date]
                    (let [ds (.toString d)
                          hk (hub-key-for-day rules prepared ds)
                          cboard (lookup-vec-bsearch (:cap-boards rules) ds)
                          cap-g (cap-for-day rules cboard hk)
                          lk [hk ds]
                          used-g (long (.getOrDefault hub-load lk (long 0)))
                          next-g (+ used-g chargeable-g)]
                      (if (<= next-g cap-g)
                        (do
                          (.put hub-load lk next-g)
                          {:order_id order-id
                           :status "quoted"
                           :lane (:lane prepared)
                           :chargeable_g chargeable-g
                           :base (:base prepared)
                           :surcharge (:surcharge prepared)
                           :total (:total prepared)
                           :distance_km (:distance-km prepared)
                           :pickup_date ds
                           :promised_date (.toString (.plusDays d (long (:total-transit-days prepared))))
                           :duplicate false
                           :reason nil})
                        (recur (.plusDays d 1)))))))
            first-line ^String (write-json-fn q)
            dup-line ^String (write-json-fn (assoc q :duplicate true))]
        (.put seen order-id dup-line)
        first-line))))

;; ---- Pure persistent reference step (for E5/E6 model-based tests) ----

(defn dispatch-pure [rules state prepared]
  (let [order-id (:order-id prepared)]
    (if-let [prev (get-in state [:seen order-id])]
      [state (assoc prev :duplicate true)]
      (if (= (:kind prepared) :rejected)
        (let [q (:quote prepared)]
          [(assoc-in state [:seen order-id] q) q])
        (let [chargeable-g (long (:chargeable-g prepared))
              start-date (LocalDate/parse ^String (:created-at prepared))]
          (loop [^LocalDate d start-date]
            (let [ds (.toString d)
                  hk (hub-key-for-day rules prepared ds)
                  cboard (lookup-vec-bsearch (:cap-boards rules) ds)
                  cap-g (cap-for-day rules cboard hk)
                  lk [hk ds]
                  used-g (long (get-in state [:hub-load lk] 0))
                  next-g (+ used-g chargeable-g)]
              (if (<= next-g cap-g)
                (let [q {:order_id order-id
                         :status "quoted"
                         :lane (:lane prepared)
                         :chargeable_g chargeable-g
                         :base (:base prepared)
                         :surcharge (:surcharge prepared)
                         :total (:total prepared)
                         :distance_km (:distance-km prepared)
                         :pickup_date ds
                         :promised_date (.toString (.plusDays d (long (:total-transit-days prepared))))
                         :duplicate false
                         :reason nil}
                      state' (-> state
                                 (assoc-in [:hub-load lk] next-g)
                                 (assoc-in [:seen order-id] q))]
                  [state' q])
                (recur (.plusDays d 1))))))))))

(defn run-pure-orders [rules orders]
  (loop [st {:seen {} :hub-load {}}
         rem orders
         out (transient [])]
    (if (empty? rem)
      (persistent! out)
      (let [o (first rem)
            oid (:order_id o)]
        (if-let [prev (get-in st [:seen oid])]
          (recur st (rest rem) (conj! out (assoc prev :duplicate true)))
          (let [prep (prepare-order rules o)
                [st' q] (dispatch-pure rules st prep)]
            (recur st' (rest rem) (conj! out q))))))))

;; ---- JSON codecs ----

(def ^:private jsonista-read-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private jsonista-write-mapper
  (jsonista/object-mapper {:encode-key-fn name}))

(defn charred-read ^Object [^String line]
  (charred/read-json line :key-fn keyword :bigdec true))

(defn charred-write ^String [m]
  (charred/write-json-str m))

(defn jsonista-read ^Object [^String line]
  (jsonista/read-value line jsonista-read-mapper))

(defn jsonista-write ^String [m]
  (jsonista/write-value-as-string m jsonista-write-mapper))

;; ---- Streaming sequential runner ----

(defn process-stream! [rules ^BufferedReader rdr ^BufferedWriter wtr read-fn write-fn]
  (let [state (make-fast-state)
        ^HashMap seen (:seen state)]
    (loop [n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur n)
          (let [order (read-fn line)
                oid (:order_id order)
                ^String out-line
                (if-let [dup-line (.get seen oid)]
                  dup-line
                  (let [prep (prepare-order rules order)]
                    (dispatch-fast! rules state prep write-fn)))]
            (.write wtr out-line)
            (.newLine wtr)
            (recur (inc n))))
        (do
          (.flush wtr)
          n)))))

(defn verify-worked-examples! [^String data-dir ^String examples-path]
  (let [rules (load-rules data-dir)
        blocks (charred/read-json (io/file examples-path) :key-fn keyword :bigdec true)]
    (doseq [{:keys [name orders expected]} blocks]
      (let [actual (run-pure-orders rules orders)]
        (when (not= actual expected)
          (throw (ex-info (str "Worked example failed: " name)
                          {:expected expected :actual actual})))))
    (count blocks)))

(defn -main [& args]
  (let [data-dir (or (first args) "./data")
        codec (or (second args) "jsonista")
        read-fn (if (= codec "jsonista") jsonista-read charred-read)
        write-fn (if (= codec "jsonista") jsonista-write charred-write)
        rules (load-rules data-dir)]
    (with-open [rdr (BufferedReader. (InputStreamReader. System/in StandardCharsets/UTF_8) 65536)
                wtr (BufferedWriter. (OutputStreamWriter. System/out StandardCharsets/UTF_8) 65536)]
      (process-stream! rules rdr wtr read-fn write-fn))))
