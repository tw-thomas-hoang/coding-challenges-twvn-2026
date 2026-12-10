(ns spike.engine-e10
  (:gen-class)
  (:require [charred.api :as charred]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as jsonista])
  (:import [java.io BufferedReader BufferedWriter FileOutputStream InputStreamReader OutputStreamWriter]
           [java.math BigDecimal]
           [java.nio.charset StandardCharsets]
           [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util Arrays HashMap Locale PriorityQueue]))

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

;; ---- Effective-dated board lookups (vec + Arrays/binarySearch) ----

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

;; ---- Shortest route (Dijkstra returning [dist path], cached per depot pair) ----

(defn- dijkstra-with-path [adj ^String src ^String dst]
  (let [dist (HashMap.)
        prev (HashMap.)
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

(defn shortest-route
  "Returns [dist-km path-vec] or nil if no route exists.
   Caches per unordered depot pair; reverses path when queried in opposite direction."
  [roads ^String a ^String b]
  (if (= a b)
    [(long 0) [a]]
    (let [{:keys [adj cache nodes]} roads]
      (if (and (contains? nodes a) (contains? nodes b))
        (let [forward? (neg? (compare a b))
              k (if forward? [a b] [b a])
              cached (.get ^HashMap cache k)]
          (if (some? cached)
            (when (not= cached ::no-route)
              (if forward?
                cached
                [(nth cached 0) (vec (rseq (nth cached 1)))]))
            (let [res (if forward?
                        (dijkstra-with-path adj a b)
                        (dijkstra-with-path adj b a))]
              (.put ^HashMap cache k (if (some? res) res ::no-route))
              (when (some? res)
                (if forward?
                  res
                  [(nth res 0) (vec (rseq (nth res 1)))])))))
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
        provinces (set (map normalize-name provs-raw))
        regions (into {} (map (fn [[p reg]] [(normalize-name p) (normalize-name reg)]) regions-raw))
        fuel-boards (make-vec-boards fuel-raw)
        cap-norm (mapv (fn [b]
                         {:effective_from (get b "effective_from")
                          :motorbike (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                                   (get b "motorbike_kg_per_day")))
                          :truck (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                               (get b "truck_kg_per_day")))})
                       cap-raw)
        cap-boards (make-vec-boards cap-norm)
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

;; ---- Pure shared pricing & transit helpers (also used by trace-fidelity checker) ----

(defn compute-vehicle [rules lane dist-km post-roads?]
  (if post-roads?
    (if (<= (long dist-km) (long (:motorbike_max_km (:roads rules))))
      "motorbike"
      "truck")
    (:vehicle (get-in rules [:fees :lanes lane]))))

(defn compute-extra-days ^long [rules dist-km post-roads?]
  (if post-roads?
    (quot (long dist-km) (long (:extra_day_km (:roads rules))))
    (long 0)))

(defn compute-base ^long [fees lane ^long chargeable-g]
  (let [lane-cfg (get (:lanes fees) lane)
        fb-g (long (:first_block_g fees))
        eb-g (long (:extra_block_g fees))]
    (if (<= chargeable-g fb-g)
      (long (:first_block lane-cfg))
      (let [over (- chargeable-g fb-g)
            blocks (quot (+ over (dec eb-g)) eb-g)]
        (+ (long (:first_block lane-cfg))
           (* blocks (long (:per_extra_block lane-cfg))))))))

(defn compute-surcharge-breakdown [fees fuel-board vehicle ^long base]
  (let [fcfg (get (:fuel fees) vehicle)
        ftype (:type fcfg)
        fref (long (:ref fcfg))
        fprice (long (get fuel-board ftype))
        steps (max 0 (quot (- fprice fref) 1000))
        pct (min (long (:cap_percent fees))
                 (* steps (long (:surcharge_percent_per_step fees))))
        surcharge (quot (* base pct) 100)
        total (* (quot (+ base surcharge 500) 1000) 1000)]
    {:fuel_type (name ftype)
     :fuel_price fprice
     :fuel_ref fref
     :fuel_steps steps
     :surcharge_pct pct
     :surcharge surcharge
     :total total}))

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

(defn- rejected-result [order-id reason trace? trace-map]
  (if trace?
    {:kind :rejected :order-id order-id :quote (rejected-quote order-id reason false) :trace trace-map}
    {:kind :rejected :order-id order-id :quote (rejected-quote order-id reason false)}))

;; ---- Pure stage: validate + map + route + price + TOO_HEAVY ----

(defn prepare-order
  "Pure per-order computation. When trace? is false, allocates zero trace data."
  ([rules order] (prepare-order rules order false))
  ([rules order trace?]
   (let [order-id (:order_id order)
         ^String created-at (:created_at order)
         from (:from order)
         to (:to order)
         ^String merger-date (:merger-date rules)
         pre-merger? (neg? (compare created-at merger-date))
         fuel-board (lookup-vec-bsearch (:fuel-boards rules) created-at)]
     (if (nil? fuel-board)
       (rejected-result order-id "NO_PRICE_BOARD" trace?
                        (when trace?
                          {:order_id order-id :created_at created-at :status "rejected"
                           :duplicate false :duplicate_of_line nil
                           :reason "NO_PRICE_BOARD" :fired_check "fuel_board_lookup"
                           :fuel_board_date nil :detail {:created_at created-at}}))
       (let [fuel-board-date (:effective_from fuel-board)
             from-prov (normalize-name (:province from))
             to-prov (normalize-name (:province to))
             provinces (:provinces rules)]
         (if (not (and (contains? provinces from-prov) (contains? provinces to-prov)))
           (rejected-result order-id "UNKNOWN_PROVINCE" trace?
                            (when trace?
                              {:order_id order-id :created_at created-at :status "rejected"
                               :duplicate false :duplicate_of_line nil
                               :reason "UNKNOWN_PROVINCE" :fired_check "province_membership"
                               :fuel_board_date fuel-board-date
                               :detail {:from_province from-prov :to_province to-prov}}))
           (let [from-dist (:district from)
                 to-dist (:district to)]
             (if (and pre-merger? (or (str/blank? from-dist) (str/blank? to-dist)))
               (rejected-result order-id "MISSING_DISTRICT" trace?
                                (when trace?
                                  {:order_id order-id :created_at created-at :status "rejected"
                                   :duplicate false :duplicate_of_line nil
                                   :reason "MISSING_DISTRICT" :fired_check "pre_merger_district_required"
                                   :fuel_board_date fuel-board-date
                                   :detail {:from_district from-dist :to_district to-dist}}))
               (let [w (parse-pos-whole (:weight_g order))]
                 (if (nil? w)
                   (rejected-result order-id "BAD_WEIGHT" trace?
                                    (when trace?
                                      {:order_id order-id :created_at created-at :status "rejected"
                                       :duplicate false :duplicate_of_line nil
                                       :reason "BAD_WEIGHT" :fired_check "weight_pos_whole"
                                       :fuel_board_date fuel-board-date
                                       :detail {:weight_g (:weight_g order)}}))
                   (let [rl (:length_cm order)
                         rw (:width_cm order)
                         rh (:height_cm order)
                         any-dim? (or (some? rl) (some? rw) (some? rh))
                         pl (when any-dim? (parse-pos-whole rl))
                         pw (when any-dim? (parse-pos-whole rw))
                         ph (when any-dim? (parse-pos-whole rh))
                         dims-ok? (if (not any-dim?) true (and (some? pl) (some? pw) (some? ph)))]
                     (if (not dims-ok?)
                       (rejected-result order-id "BAD_DIMENSIONS" trace?
                                        (when trace?
                                          {:order_id order-id :created_at created-at :status "rejected"
                                           :duplicate false :duplicate_of_line nil
                                           :reason "BAD_DIMENSIONS" :fired_check "dimensions_pos_whole"
                                           :fuel_board_date fuel-board-date
                                           :detail {:length_cm rl :width_cm rw :height_cm rh}}))
                       (let [vol-g (if any-dim?
                                     (quot (+ (* (long pl) (long pw) (long ph)) 4) 5)
                                     0)
                             chargeable-g (long (max (long w) (long vol-g)))
                             resolve-addr
                             (fn [side addr norm-prov]
                               (let [d (:district addr)
                                     nw (normalize-name (:ward addr))]
                                 (if (not (str/blank? d))
                                   (if-let [info (.get ^HashMap (:old->new rules) [norm-prov (normalize-name d) nw])]
                                     {:ok info}
                                     {:err "UNKNOWN_WARD" :check "post_merger_old_ward_mapping"
                                      :detail {:side side :province norm-prov :district (normalize-name d) :ward nw}})
                                   (if-let [info (.get ^HashMap (:new->info rules) [norm-prov nw])]
                                     {:ok info}
                                     {:err "UNKNOWN_NEW_ADDRESS" :check "post_merger_new_ward_mapping"
                                      :detail {:side side :province norm-prov :ward nw}}))))
                             mapped (when (not pre-merger?)
                                      (let [rf (resolve-addr "from" from from-prov)]
                                        (if (:err rf)
                                          rf
                                          (let [rt (resolve-addr "to" to to-prov)]
                                            (if (:err rt)
                                              rt
                                              {:from (:ok rf) :to (:ok rt)})))))]
                         (if (:err mapped)
                           (rejected-result order-id (:err mapped) trace?
                                            (when trace?
                                              {:order_id order-id :created_at created-at :status "rejected"
                                               :duplicate false :duplicate_of_line nil
                                               :reason (:err mapped) :fired_check (:check mapped)
                                               :fuel_board_date fuel-board-date
                                               :chargeable_g chargeable-g
                                               :detail (:detail mapped)}))
                           (let [roads (:roads rules)
                                 post-roads? (>= (compare created-at (:effective_from roads)) 0)
                                 from-depot (when mapped (:depot (:from mapped)))
                                 to-depot (when mapped (:depot (:to mapped)))
                                 route (when post-roads?
                                         (shortest-route roads from-depot to-depot))
                                 dist-km (when route (long (nth route 0)))
                                 path (when route (nth route 1))]
                             (if (and post-roads? (nil? route))
                               (rejected-result order-id "NO_ROUTE" trace?
                                                (when trace?
                                                  {:order_id order-id :created_at created-at :status "rejected"
                                                   :duplicate false :duplicate_of_line nil
                                                   :reason "NO_ROUTE" :fired_check "depot_shortest_path"
                                                   :fuel_board_date fuel-board-date
                                                   :chargeable_g chargeable-g
                                                   :depots {:from from-depot :to to-depot}
                                                   :detail {:from_depot from-depot :to_depot to-depot}}))
                               (let [regions (:regions rules)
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
                                     vehicle (compute-vehicle rules lane dist-km post-roads?)
                                     extra-days (compute-extra-days rules dist-km post-roads?)
                                     base (compute-base fees lane chargeable-g)
                                     ;; Fast inline math when trace? is false; map breakdown when trace? is true
                                     fcfg (get (:fuel fees) vehicle)
                                     fprice (long (get fuel-board (:type fcfg)))
                                     steps (max 0 (quot (- fprice (long (:ref fcfg))) 1000))
                                     pct (min (long (:cap_percent fees))
                                              (* steps (long (:surcharge_percent_per_step fees))))
                                     surcharge (quot (* base pct) 100)
                                     total (* (quot (+ base surcharge 500) 1000) 1000)
                                     origin-prov-on-order (if pre-merger? from-prov (:province (:from mapped)))
                                     origin-prov-post-merger (or (.get ^HashMap (:old-prov->new-prov rules) origin-prov-on-order)
                                                                 origin-prov-on-order)
                                     origin-region (get regions origin-prov-on-order)
                                     cap-board-order (lookup-vec-bsearch (:cap-boards rules) created-at)
                                     cap-order-g (long (if (= vehicle "motorbike")
                                                         (get (:motorbike cap-board-order) origin-prov-on-order)
                                                         (get (:truck cap-board-order) origin-region)))
                                     order-hub-name (if (= vehicle "motorbike") origin-prov-on-order origin-region)]
                                 (if (> chargeable-g cap-order-g)
                                   (rejected-result order-id "TOO_HEAVY" trace?
                                                    (when trace?
                                                      {:order_id order-id :created_at created-at :status "rejected"
                                                       :duplicate false :duplicate_of_line nil
                                                       :reason "TOO_HEAVY" :fired_check "origin_hub_daily_capacity"
                                                       :fuel_board_date fuel-board-date
                                                       :order_capacity_board_date (:effective_from cap-board-order)
                                                       :lane lane :vehicle vehicle
                                                       :depots (when mapped {:from from-depot :to to-depot})
                                                       :shortest_path path :distance_km dist-km
                                                       :hub [vehicle order-hub-name]
                                                       :chargeable_g chargeable-g
                                                       :detail {:chargeable_g chargeable-g :cap_g cap-order-g
                                                                :hub [vehicle order-hub-name]}}))
                                   (let [res {:kind :priced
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
                                              :total-transit-days (+ (long (:transit_days lane-cfg)) extra-days)}]
                                     (if trace?
                                       (assoc res :trace-base
                                              {:order_id order-id
                                               :created_at created-at
                                               :status "quoted"
                                               :duplicate false
                                               :duplicate_of_line nil
                                               :pre_merger pre-merger?
                                               :post_roads post-roads?
                                               :fuel_board_date fuel-board-date
                                               :order_capacity_board_date (:effective_from cap-board-order)
                                               :lane lane
                                               :vehicle vehicle
                                               :depots (when mapped {:from from-depot :to to-depot})
                                               :shortest_path path
                                               :distance_km dist-km
                                               :weight_g (long w)
                                               :volumetric_g (long vol-g)
                                               :chargeable_g chargeable-g
                                               :base base
                                               :fuel_type (name (:type fcfg))
                                               :fuel_price fprice
                                               :fuel_ref (long (:ref fcfg))
                                               :fuel_steps steps
                                               :surcharge_pct pct
                                               :surcharge surcharge
                                               :total total
                                               :order_hub [vehicle order-hub-name]
                                               :lane_transit_days (long (:transit_days lane-cfg))
                                               :extra_days extra-days
                                               :reason nil
                                               :fired_check nil})
                                       res))))))))))))))))))))

;; ---- Single-writer dispatch shell ----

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

(defn- cap-for-day ^long [cap-board hub-key]
  (let [veh (nth hub-key 0)
        hname (nth hub-key 1)]
    (long (if (= veh :motorbike)
            (get (:motorbike cap-board) hname)
            (get (:truck cap-board) hname)))))

(defn dispatch-fast!
  "Trace-off fast path: stores only the serialized duplicate JSON line in :seen."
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
                          cap-g (cap-for-day cboard hk)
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

(defn dispatch-traced!
  "Trace-on path: returns [out-line trace-map].
   Stores [dup-line first-line-num first-status first-reason payload-hash] in :seen."
  [rules state line-num order prepared write-json-fn]
  (let [^HashMap seen (:seen state)
        ^HashMap hub-load (:hub-load state)
        order-id (:order-id prepared)
        payload-hash (hash order)]
    (if (= (:kind prepared) :rejected)
      (let [q (:quote prepared)
            first-line ^String (write-json-fn q)
            dup-line ^String (write-json-fn (assoc q :duplicate true))
            tr (assoc (:trace prepared) :line line-num)]
        (.put seen order-id [dup-line line-num "rejected" (:reason q) payload-hash])
        [first-line tr])
      (let [chargeable-g (long (:chargeable-g prepared))
            ^String created-at (:created-at prepared)
            ^String merger-date (:merger-date rules)
            order-pre-merger? (neg? (compare created-at merger-date))
            start-date (LocalDate/parse created-at)]
        (loop [^LocalDate d start-date
               slipped []]
          (let [ds (.toString d)
                hk (hub-key-for-day rules prepared ds)
                cboard (lookup-vec-bsearch (:cap-boards rules) ds)
                cap-g (cap-for-day cboard hk)
                lk [hk ds]
                used-g (long (.getOrDefault hub-load lk (long 0)))
                next-g (+ used-g chargeable-g)
                crossed-merger? (and order-pre-merger? (>= (compare ds merger-date) 0))
                hub-vec [(name (nth hk 0)) (nth hk 1)]]
            (if (<= next-g cap-g)
              (let [_ (.put hub-load lk next-g)
                    promised (.toString (.plusDays d (long (:total-transit-days prepared))))
                    q {:order_id order-id
                       :status "quoted"
                       :lane (:lane prepared)
                       :chargeable_g chargeable-g
                       :base (:base prepared)
                       :surcharge (:surcharge prepared)
                       :total (:total prepared)
                       :distance_km (:distance-km prepared)
                       :pickup_date ds
                       :promised_date promised
                       :duplicate false
                       :reason nil}
                    first-line ^String (write-json-fn q)
                    dup-line ^String (write-json-fn (assoc q :duplicate true))
                    tr (assoc (:trace-base prepared)
                              :line line-num
                              :hub hub-vec
                              :pickup_date ds
                              :promised_date promised
                              :pickup_capacity_board_date (:effective_from cboard)
                              :hub_used_before_g used-g
                              :hub_used_after_g next-g
                              :hub_cap_g cap-g
                              :crossed_merger crossed-merger?
                              :slipped_days slipped)]
                (.put seen order-id [dup-line line-num "quoted" nil payload-hash])
                [first-line tr])
              (recur (.plusDays d 1)
                     (conj slipped {:date ds
                                    :hub hub-vec
                                    :cap_board_date (:effective_from cboard)
                                    :cap_g cap-g
                                    :used_g used-g
                                    :needed_g next-g
                                    :crossed_merger crossed-merger?})))))))))

;; ---- JSON codecs ----

(def ^:private jsonista-read-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private jsonista-write-mapper
  (jsonista/object-mapper {:encode-key-fn name}))

(defn jsonista-read ^Object [^String line]
  (jsonista/read-value line jsonista-read-mapper))

(defn jsonista-write ^String [m]
  (jsonista/write-value-as-string m jsonista-write-mapper))

;; ---- Streaming sequential runners ----

(defn process-stream-fast! [rules ^BufferedReader rdr ^BufferedWriter wtr read-fn write-fn]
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
                  (let [prep (prepare-order rules order false)]
                    (dispatch-fast! rules state prep write-fn)))]
            (.write wtr out-line)
            (.newLine wtr)
            (recur (inc n))))
        (do
          (.flush wtr)
          n)))))

(defn process-stream-traced!
  "Opt-in traced stream: stdout stays byte-identical to process-stream-fast!;
   writes one JSON trace line per order to trace-wtr."
  [rules ^BufferedReader rdr ^BufferedWriter wtr ^BufferedWriter trace-wtr read-fn write-fn]
  (let [state (make-fast-state)
        ^HashMap seen (:seen state)]
    (loop [phys-line (long 1)
           n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur (inc phys-line) n)
          (let [order (read-fn line)
                oid (:order_id order)]
            (if-let [prev (.get seen oid)]
              (let [^String dup-line (nth prev 0)
                    first-line (nth prev 1)
                    first-status (nth prev 2)
                    first-reason (nth prev 3)
                    first-hash (nth prev 4)
                    tr {:line phys-line
                        :order_id oid
                        :created_at (:created_at order)
                        :status first-status
                        :duplicate true
                        :duplicate_of_line first-line
                        :payload_changed (not= (hash order) first-hash)
                        :reason first-reason
                        :fired_check "duplicate_order_id"}
                    ^String tr-line (write-fn tr)]
                (.write wtr dup-line)
                (.newLine wtr)
                (.write trace-wtr tr-line)
                (.newLine trace-wtr)
                (recur (inc phys-line) (inc n)))
              (let [prep (prepare-order rules order true)
                    [^String out-line tr] (dispatch-traced! rules state phys-line order prep write-fn)
                    ^String tr-line (write-fn tr)]
                (.write wtr out-line)
                (.newLine wtr)
                (.write trace-wtr tr-line)
                (.newLine trace-wtr)
                (recur (inc phys-line) (inc n))))))
        (do
          (.flush wtr)
          (.flush trace-wtr)
          n)))))

;; ---- REPL interactive explain helper (for Portal / Clerk via tap>) ----

(defn explain-orders
  "Runs a small batch of order maps in-memory and returns [{:quote q :trace tr} ...]."
  [rules orders]
  (let [state (make-fast-state)
        ^HashMap seen (:seen state)]
    (loop [rem orders
           line-num (long 1)
           acc (transient [])]
      (if (empty? rem)
        (persistent! acc)
        (let [o (first rem)
              oid (:order_id o)]
          (if-let [prev (.get seen oid)]
            (let [dup-q (jsonista-read (nth prev 0))
                  tr {:line line-num
                      :order_id oid
                      :created_at (:created_at o)
                      :status (nth prev 2)
                      :duplicate true
                      :duplicate_of_line (nth prev 1)
                      :payload_changed (not= (hash o) (nth prev 4))
                      :reason (nth prev 3)
                      :fired_check "duplicate_order_id"}]
              (recur (rest rem) (inc line-num) (conj! acc {:quote dup-q :trace tr})))
            (let [prep (prepare-order rules o true)
                  [out-line tr] (dispatch-traced! rules state line-num o prep jsonista-write)
                  q (jsonista-read out-line)]
              (recur (rest rem) (inc line-num) (conj! acc {:quote q :trace tr})))))))))

(defn tap-traces!
  "Emits traces to Clojure's built-in tap> for Portal or Clerk inspection.
   Intended for small interactive batches (tap>'s queue holds 1024 items and drops when full)."
  [explained]
  (let [traces (mapv :trace explained)]
    (tap> (with-meta traces {:portal.viewer/default :portal.viewer/table}))
    (doseq [tr traces]
      (tap> (with-meta tr {:portal.viewer/default :portal.viewer/inspector})))
    (count traces)))

;; ---- CLI arg parsing & main ----

(defn parse-args [args]
  (loop [rem args
         opts {:data-dir "./data" :trace nil}]
    (if (empty? rem)
      opts
      (let [a (first rem)]
        (cond
          (= a "--trace")
          (recur (nnext rem) (assoc opts :trace (second rem)))

          (str/starts-with? a "--trace=")
          (recur (next rem) (assoc opts :trace (subs a (count "--trace="))))

          :else
          (recur (next rem) (assoc opts :data-dir a)))))))

(defn -main [& args]
  (let [{:keys [data-dir trace]} (parse-args args)
        rules (load-rules data-dir)]
    (with-open [rdr (BufferedReader. (InputStreamReader. System/in StandardCharsets/UTF_8) 65536)
                wtr (BufferedWriter. (OutputStreamWriter. System/out StandardCharsets/UTF_8) 65536)]
      (if (nil? trace)
        (process-stream-fast! rules rdr wtr jsonista-read jsonista-write)
        (if (= trace "stderr")
          (let [tw (BufferedWriter. (OutputStreamWriter. System/err StandardCharsets/UTF_8) 65536)]
            (try
              (process-stream-traced! rules rdr wtr tw jsonista-read jsonista-write)
              (finally (.flush tw))))
          (with-open [tw (BufferedWriter. (OutputStreamWriter. (FileOutputStream. ^String trace) StandardCharsets/UTF_8) 65536)]
            (process-stream-traced! rules rdr wtr tw jsonista-read jsonista-write)))))))
