(ns threeway.unit-records
  (:require [clojure.string :as str]
            [malli.core :as m]
            [threeway.common :as c])
  (:import [java.time LocalDate]
           [java.util HashMap]))

(set! *warn-on-reflection* true)

(defrecord WeightGrams [^long grams])
(defrecord MoneyVnd [^long vnd])
(defrecord DistanceKm [^long km])
(defrecord HubKey [vehicle hub-name])

(defn nonneg-long? [n] (and (integer? n) (<= 0 n Long/MAX_VALUE)))
(defn weight? [x] (and (instance? WeightGrams x) (nonneg-long? (:grams x))))
(defn money? [x] (and (instance? MoneyVnd x) (nonneg-long? (:vnd x))))
(defn distance? [x] (and (instance? DistanceKm x) (nonneg-long? (:km x))))

(defn weight-grams [g]
  {:post [(instance? WeightGrams %)]}
  (when-not (nonneg-long? g) (throw (ex-info "Invalid WeightGrams" {:grams g})))
  (->WeightGrams (long g)))

(defn money-vnd [v]
  {:post [(instance? MoneyVnd %)]}
  (when-not (nonneg-long? v) (throw (ex-info "Invalid MoneyVnd" {:vnd v})))
  (->MoneyVnd (long v)))

(defn distance-km [k]
  {:post [(instance? DistanceKm %)]}
  (when-not (nonneg-long? k) (throw (ex-info "Invalid DistanceKm" {:km k})))
  (->DistanceKm (long k)))

(defn hub-key [vehicle hub-name]
  {:post [(instance? HubKey %)]}
  (when-not (and (#{:vehicle/motorbike :vehicle/truck} vehicle) (string? hub-name) (seq hub-name))
    (throw (ex-info "Invalid HubKey" {:vehicle vehicle :hub-name hub-name})))
  (->HubKey vehicle hub-name))

(def zero-weight (weight-grams 0))

(def lane-schema [:enum :lane/local :lane/same-province :lane/same-region :lane/cross-region])
(def vehicle-schema [:enum :vehicle/motorbike :vehicle/truck])
(def weight-schema [:fn weight?])
(def money-schema [:fn money?])

(defn lane-name [l]
  (case l :lane/local "LOCAL" :lane/same-province "SAME_PROVINCE" :lane/same-region "SAME_REGION" :lane/cross-region "CROSS_REGION"))
(defn parse-lane [s]
  (case s "LOCAL" :lane/local "SAME_PROVINCE" :lane/same-province "SAME_REGION" :lane/same-region "CROSS_REGION" :lane/cross-region))
(defn parse-vehicle [s] (case s "motorbike" :vehicle/motorbike "truck" :vehicle/truck))

(defn adapt-rules [raw-rules]
  (-> raw-rules
      (update-in [:fees :first_block_g] weight-grams)
      (update-in [:fees :extra_block_g] weight-grams)
      (update-in [:fees :lanes]
                 #(into {} (map (fn [[k v]]
                                  [(parse-lane k)
                                   {:first_block (money-vnd (:first_block v))
                                    :per_extra_block (money-vnd (:per_extra_block v))
                                    :vehicle (parse-vehicle (:vehicle v))
                                    :transit_days (:transit_days v)}]) %)))
      (update-in [:fees :fuel]
                 #(into {} (map (fn [[k v]]
                                  [(parse-vehicle k) {:type (:type v) :ref (money-vnd (:ref v))}]) %)))
      (update-in [:fuel-boards :boards]
                 #(mapv (fn [b] (assoc b :petrol (money-vnd (:petrol b)) :diesel (money-vnd (:diesel b)))) %))
      (update-in [:cap-boards :boards]
                 #(mapv (fn [b]
                          (assoc b
                                 :motorbike (into {} (map (fn [[k v]] [k (weight-grams v)]) (:motorbike b)))
                                 :truck (into {} (map (fn [[k v]] [k (weight-grams v)]) (:truck b))))) %))
      (update-in [:roads :motorbike_max_km] distance-km)
      (update-in [:roads :extra_day_km] distance-km)))

(defn rejected-quote [order-id reason]
  {:order_id order-id :status "rejected" :lane nil :chargeable_g nil
   :base nil :surcharge nil :total nil :distance_km nil :pickup_date nil
   :promised_date nil :duplicate false :reason reason})

(defn volumetric-weight-g [{:keys [length width height]}]
  {:pre [(pos-int? length) (pos-int? width) (pos-int? height)]
   :post [(weight? %)]}
  (weight-grams (quot (+ (* (long length) (long width) (long height)) 4) 5)))

(defn chargeable-weight-g [^WeightGrams w ^WeightGrams vol]
  {:pre [(weight? w) (weight? vol)]
   :post [(weight? %)]}
  (if (>= (.-grams w) (.-grams vol)) w vol))

(defn compute-base-fee [fees lane ^WeightGrams weight]
  {:pre [(weight? weight)]
   :post [(money? %)]}
  (let [cfg (get (:lanes fees) lane)
        first-g (.-grams ^WeightGrams (:first_block_g fees))
        extra-g (.-grams ^WeightGrams (:extra_block_g fees))
        over (max 0 (- (.-grams weight) first-g))
        blocks (quot (+ over (dec extra-g)) extra-g)]
    (money-vnd (+ (.-vnd ^MoneyVnd (:first_block cfg))
                  (* blocks (.-vnd ^MoneyVnd (:per_extra_block cfg)))))))

(defn compute-fuel-surcharge [fees board vehicle ^MoneyVnd base ^LocalDate order-date]
  {:pre [(money? base) (instance? LocalDate order-date)]
   :post [(money? %)]}
  (let [cfg (get (:fuel fees) vehicle)
        ^MoneyVnd price (get board (:type cfg))
        ^MoneyVnd reference (:ref cfg)
        steps (max 0 (quot (- (.-vnd price) (.-vnd reference)) 1000))
        ov (:cap_override fees)
        cap (long (if (and ov (not (.isBefore order-date ^LocalDate (:effective_from ov)))) (:cap_percent ov) (:cap_percent fees)))
        pct (min cap (* steps (long (:surcharge_percent_per_step fees))))]
    (money-vnd (quot (* (.-vnd base) pct) 100))))

(defn compute-total [^MoneyVnd base ^MoneyVnd surcharge]
  {:pre [(money? base) (money? surcharge)]
   :post [(money? %) (zero? (rem (.-vnd ^MoneyVnd %) 1000))]}
  (money-vnd (* (quot (+ (.-vnd base) (.-vnd surcharge) 500) 1000) 1000)))

(m/=> volumetric-weight-g [:=> [:cat [:map [:length pos-int?] [:width pos-int?] [:height pos-int?]]] weight-schema])
(m/=> chargeable-weight-g [:=> [:cat weight-schema weight-schema] weight-schema])
(m/=> compute-base-fee [:=> [:cat :map lane-schema weight-schema] money-schema])
(m/=> compute-fuel-surcharge [:=> [:cat :map :map vehicle-schema money-schema [:fn #(instance? LocalDate %)]] money-schema])
(m/=> compute-total [:=> [:cat money-schema money-schema] money-schema])

(defn- resolve-post-merger [rules addr province]
  (let [d (:district addr) nw (c/normalize-name (:ward addr))]
    (if-not (str/blank? d)
      (if-let [info (.get ^HashMap (:old->new rules) [province (c/normalize-name d) nw])]
        {:ok info} {:err "UNKNOWN_WARD"})
      (if-let [info (.get ^HashMap (:new->info rules) [province nw])]
        {:ok info} {:err "UNKNOWN_NEW_ADDRESS"}))))

(defn evaluate-order [rules raw]
  (let [order-id (:order_id raw)
        ^LocalDate created-at (c/parse-date (:created_at raw))
        pre-merger? (.isBefore created-at ^LocalDate (:merger-date rules))
        fuel-board (c/board-on-or-before (:fuel-boards rules) created-at)]
    (if-not fuel-board
      {:kind :result/rejected :quote (rejected-quote order-id "NO_PRICE_BOARD")}
      (let [from (:from raw) to (:to raw)
            fp (c/normalize-name (:province from)) tp (c/normalize-name (:province to))]
        (if-not (and (contains? (:provinces rules) fp) (contains? (:provinces rules) tp))
          {:kind :result/rejected :quote (rejected-quote order-id "UNKNOWN_PROVINCE")}
          (let [fd (:district from) td (:district to)]
            (if (and pre-merger? (or (str/blank? fd) (str/blank? td)))
              {:kind :result/rejected :quote (rejected-quote order-id "MISSING_DISTRICT")}
              (let [w (c/parse-pos-whole (:weight_g raw))]
                (if-not w
                  {:kind :result/rejected :quote (rejected-quote order-id "BAD_WEIGHT")}
                  (let [rl (:length_cm raw) rw (:width_cm raw) rh (:height_cm raw)
                        any-dim? (or (some? rl) (some? rw) (some? rh))
                        pl (when any-dim? (c/parse-pos-whole rl))
                        pw (when any-dim? (c/parse-pos-whole rw))
                        ph (when any-dim? (c/parse-pos-whole rh))]
                    (if (and any-dim? (not (and pl pw ph)))
                      {:kind :result/rejected :quote (rejected-quote order-id "BAD_DIMENSIONS")}
                      (let [vol (if any-dim? (volumetric-weight-g {:length pl :width pw :height ph}) zero-weight)
                            ^WeightGrams cg (chargeable-weight-g (weight-grams w) vol)
                            mapped (when-not pre-merger?
                                     (let [rf (resolve-post-merger rules from fp)]
                                       (if (:err rf) rf
                                           (let [rt (resolve-post-merger rules to tp)]
                                             (if (:err rt) rt {:from (:ok rf) :to (:ok rt)})))))]
                        (if (:err mapped)
                          {:kind :result/rejected :quote (rejected-quote order-id (:err mapped))}
                          (let [roads (:roads rules)
                                post-roads? (not (.isBefore created-at ^LocalDate (:effective_from roads)))
                                dist-long (when post-roads?
                                            (c/shortest-route-km roads (:depot (:from mapped)) (:depot (:to mapped))))
                                ^DistanceKm dist (when dist-long (distance-km dist-long))]
                            (if (and post-roads? (nil? dist))
                              {:kind :result/rejected :quote (rejected-quote order-id "NO_ROUTE")}
                              (let [regions (:regions rules)
                                    lane (if pre-merger?
                                           (if (= fp tp)
                                             (if (= (c/normalize-name fd) (c/normalize-name td)) :lane/local :lane/same-province)
                                             (if (= (get regions fp) (get regions tp)) :lane/same-region :lane/cross-region))
                                           (let [mpf (:province (:from mapped)) mpt (:province (:to mapped))]
                                             (if (= mpf mpt)
                                               (if (= (:ward (:from mapped)) (:ward (:to mapped))) :lane/local :lane/same-province)
                                               (if (= (get regions mpf) (get regions mpt)) :lane/same-region :lane/cross-region))))
                                    fees (:fees rules)
                                    lcfg (get (:lanes fees) lane)
                                    vehicle (if post-roads?
                                              (if (<= (.-km dist) (.-km ^DistanceKm (:motorbike_max_km roads))) :vehicle/motorbike :vehicle/truck)
                                              (:vehicle lcfg))
                                    extra (if post-roads? (quot (.-km dist) (.-km ^DistanceKm (:extra_day_km roads))) (long 0))
                                    ^MoneyVnd base (compute-base-fee fees lane cg)
                                    ^MoneyVnd surcharge (compute-fuel-surcharge fees fuel-board vehicle base created-at)
                                    ^MoneyVnd total (compute-total base surcharge)
                                    origin (if pre-merger? fp (:province (:from mapped)))
                                    merged (or (.get ^HashMap (:old-prov->new-prov rules) origin) origin)
                                    region (get regions origin)
                                    hub (hub-key vehicle (if (= vehicle :vehicle/truck) region origin))
                                    mhub (if (or (= vehicle :vehicle/truck) (= origin merged)) hub (hub-key vehicle merged))
                                    cboard (c/board-on-or-before (:cap-boards rules) created-at)
                                    slot (if (= vehicle :vehicle/motorbike) :motorbike :truck)
                                    ^WeightGrams cap (get-in cboard [slot (:hub-name hub)])]
                                (if (> (.-grams cg) (.-grams cap))
                                  {:kind :result/rejected :quote (rejected-quote order-id "TOO_HEAVY")}
                                  {:kind :result/priced :order-id order-id :created-at created-at
                                   :lane lane :chargeable-g cg :base base :surcharge surcharge :total total
                                   :distance-km dist :order-hub hub :post-merger-hub mhub
                                   :transit (+ (long (:transit_days lcfg)) extra)})))))))))))))))))

(defn run-stream! [rules lines vec-key?]
  (let [seen (HashMap. 16384)
        hub-load (HashMap. 1024)
        ^LocalDate merger-date (:merger-date rules)
        baos (java.io.ByteArrayOutputStream. (* (count lines) 240))]
    (with-open [wtr (java.io.BufferedWriter. (java.io.OutputStreamWriter. baos java.nio.charset.StandardCharsets/UTF_8) 65536)]
      (doseq [^String line lines]
        (let [raw (c/read-json-line line)
              oid (:order_id raw)
              ^String out (or (.get seen oid)
                              (let [ev (evaluate-order rules raw)
                                    q (if (= :result/rejected (:kind ev))
                                        (:quote ev)
                                        (let [cg (.-grams ^WeightGrams (:chargeable-g ev))]
                                          (loop [^LocalDate d (:created-at ev)]
                                            (let [^HubKey hub (if (.isBefore d merger-date) (:order-hub ev) (:post-merger-hub ev))
                                                  cb (c/board-on-or-before (:cap-boards rules) d)
                                                  slot (if (= :vehicle/motorbike (.-vehicle hub)) :motorbike :truck)
                                                  ^WeightGrams cap (get (get cb slot) (.-hub-name hub))
                                                  lk (if vec-key? [slot (.-hub-name hub) d] [hub d])
                                                  ^WeightGrams used (.getOrDefault hub-load lk zero-weight)
                                                  next-g (+ (.-grams used) cg)]
                                              (if (<= next-g (.-grams cap))
                                                (do (.put hub-load lk (weight-grams next-g))
                                                    {:order_id oid :status "quoted" :lane (lane-name (:lane ev))
                                                     :chargeable_g cg
                                                     :base (.-vnd ^MoneyVnd (:base ev))
                                                     :surcharge (.-vnd ^MoneyVnd (:surcharge ev))
                                                     :total (.-vnd ^MoneyVnd (:total ev))
                                                     :distance_km (when-let [^DistanceKm dk (:distance-km ev)] (.-km dk))
                                                     :pickup_date (.toString d)
                                                     :promised_date (.toString (.plusDays d (long (:transit ev))))
                                                     :duplicate false :reason nil})
                                                (recur (.plusDays d 1)))))))
                                    first-s (c/write-json-line q)
                                    dup-s (c/write-json-line (assoc q :duplicate true))]
                                (.put seen oid dup-s)
                                first-s))]
          (.write wtr out)
          (.newLine wtr)))
      (.flush wtr))
    (let [bs (.toByteArray baos)]
      {:bytes (alength bs) :sha (c/sha256-bytes bs)})))
