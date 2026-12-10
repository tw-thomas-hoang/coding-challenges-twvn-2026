(ns threeway.malli-maps
  (:require [clojure.string :as str]
            [malli.core :as m]
            [threeway.common :as c])
  (:import [java.time LocalDate]
           [java.util HashMap]))

(set! *warn-on-reflection* true)

(def nonneg-int [:and int? [:>= 0]])
(def lane-schema [:enum :lane/local :lane/same-province :lane/same-region :lane/cross-region])
(def vehicle-schema [:enum :vehicle/motorbike :vehicle/truck])
(def dims-schema [:map [:parcel/length-cm pos-int?] [:parcel/width-cm pos-int?] [:parcel/height-cm pos-int?]])
(def weight-map-schema [:map [:parcel/weight-g nonneg-int]])
(def chargeable-map-schema [:map [:parcel/chargeable-g nonneg-int]])
(def base-map-schema [:map [:quote/base-vnd nonneg-int]])
(def surcharge-map-schema [:map [:quote/surcharge-vnd nonneg-int]])
(def total-map-schema [:map [:quote/total-vnd nonneg-int]])

(defn lane-name [l]
  (case l :lane/local "LOCAL" :lane/same-province "SAME_PROVINCE" :lane/same-region "SAME_REGION" :lane/cross-region "CROSS_REGION"))
(defn parse-lane [s]
  (case s "LOCAL" :lane/local "SAME_PROVINCE" :lane/same-province "SAME_REGION" :lane/same-region "CROSS_REGION" :lane/cross-region))
(defn parse-vehicle [s] (case s "motorbike" :vehicle/motorbike "truck" :vehicle/truck))

(defn adapt-rules [raw-rules]
  (-> raw-rules
      (update-in [:fees :lanes] #(into {} (map (fn [[k v]] [(parse-lane k) (update v :vehicle parse-vehicle)]) %)))
      (update-in [:fees :fuel] #(into {} (map (fn [[k v]] [(parse-vehicle k) v]) %)))))

(defn rejected-quote [order-id reason]
  {:order_id order-id :status "rejected" :lane nil :chargeable_g nil
   :base nil :surcharge nil :total nil :distance_km nil :pickup_date nil
   :promised_date nil :duplicate false :reason reason})

(defn volumetric-weight-g [{:parcel/keys [length-cm width-cm height-cm]}]
  {:parcel/volumetric-g (quot (+ (* (long length-cm) (long width-cm) (long height-cm)) 4) 5)})

(defn chargeable-weight-g [{:parcel/keys [weight-g]} {:parcel/keys [volumetric-g]}]
  {:parcel/chargeable-g (max (long weight-g) (long volumetric-g))})

(defn compute-base-fee [fees lane {:parcel/keys [chargeable-g]}]
  (let [cfg (get (:lanes fees) lane)
        first-g (long (:first_block_g fees))
        extra-g (long (:extra_block_g fees))
        over (max 0 (- (long chargeable-g) first-g))
        blocks (quot (+ over (dec extra-g)) extra-g)]
    {:quote/base-vnd (+ (long (:first_block cfg)) (* blocks (long (:per_extra_block cfg))))}))

(defn compute-fuel-surcharge [fees board vehicle {:quote/keys [base-vnd]} ^LocalDate order-date]
  (let [cfg (get (:fuel fees) vehicle)
        price (long (get board (:type cfg)))
        steps (max 0 (quot (- price (long (:ref cfg))) 1000))
        ov (:cap_override fees)
        cap (long (if (and ov (not (.isBefore order-date ^LocalDate (:effective_from ov)))) (:cap_percent ov) (:cap_percent fees)))
        pct (min cap (* steps (long (:surcharge_percent_per_step fees))))]
    {:quote/surcharge-vnd (quot (* (long base-vnd) pct) 100)}))

(defn compute-total [{:quote/keys [base-vnd]} {:quote/keys [surcharge-vnd]}]
  {:quote/total-vnd (* (quot (+ (long base-vnd) (long surcharge-vnd) 500) 1000) 1000)})

(m/=> volumetric-weight-g [:=> [:cat dims-schema] [:map [:parcel/volumetric-g nonneg-int]]])
(m/=> chargeable-weight-g [:=> [:cat weight-map-schema [:map [:parcel/volumetric-g nonneg-int]]] chargeable-map-schema])
(m/=> compute-base-fee [:=> [:cat :map lane-schema chargeable-map-schema] base-map-schema])
(m/=> compute-fuel-surcharge [:=> [:cat :map :map vehicle-schema base-map-schema [:fn #(instance? LocalDate %)]] surcharge-map-schema])
(m/=> compute-total [:=> [:cat base-map-schema surcharge-map-schema] total-map-schema])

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
      {:result/kind :result/rejected :result/quote (rejected-quote order-id "NO_PRICE_BOARD")}
      (let [from (:from raw) to (:to raw)
            fp (c/normalize-name (:province from)) tp (c/normalize-name (:province to))]
        (if-not (and (contains? (:provinces rules) fp) (contains? (:provinces rules) tp))
          {:result/kind :result/rejected :result/quote (rejected-quote order-id "UNKNOWN_PROVINCE")}
          (let [fd (:district from) td (:district to)]
            (if (and pre-merger? (or (str/blank? fd) (str/blank? td)))
              {:result/kind :result/rejected :result/quote (rejected-quote order-id "MISSING_DISTRICT")}
              (let [w (c/parse-pos-whole (:weight_g raw))]
                (if-not w
                  {:result/kind :result/rejected :result/quote (rejected-quote order-id "BAD_WEIGHT")}
                  (let [rl (:length_cm raw) rw (:width_cm raw) rh (:height_cm raw)
                        any-dim? (or (some? rl) (some? rw) (some? rh))
                        pl (when any-dim? (c/parse-pos-whole rl))
                        pw (when any-dim? (c/parse-pos-whole rw))
                        ph (when any-dim? (c/parse-pos-whole rh))]
                    (if (and any-dim? (not (and pl pw ph)))
                      {:result/kind :result/rejected :result/quote (rejected-quote order-id "BAD_DIMENSIONS")}
                      (let [vol-m (if any-dim?
                                    (volumetric-weight-g {:parcel/length-cm pl :parcel/width-cm pw :parcel/height-cm ph})
                                    {:parcel/volumetric-g 0})
                            cg-m (chargeable-weight-g {:parcel/weight-g w} vol-m)
                            cg (long (:parcel/chargeable-g cg-m))
                            mapped (when-not pre-merger?
                                     (let [rf (resolve-post-merger rules from fp)]
                                       (if (:err rf) rf
                                           (let [rt (resolve-post-merger rules to tp)]
                                             (if (:err rt) rt {:from (:ok rf) :to (:ok rt)})))))]
                        (if (:err mapped)
                          {:result/kind :result/rejected :result/quote (rejected-quote order-id (:err mapped))}
                          (let [roads (:roads rules)
                                post-roads? (not (.isBefore created-at ^LocalDate (:effective_from roads)))
                                dist (when post-roads?
                                       (c/shortest-route-km roads (:depot (:from mapped)) (:depot (:to mapped))))]
                            (if (and post-roads? (nil? dist))
                              {:result/kind :result/rejected :result/quote (rejected-quote order-id "NO_ROUTE")}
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
                                              (if (<= (long dist) (long (:motorbike_max_km roads))) :vehicle/motorbike :vehicle/truck)
                                              (:vehicle lcfg))
                                    extra (if post-roads? (quot (long dist) (long (:extra_day_km roads))) (long 0))
                                    base-m (compute-base-fee fees lane cg-m)
                                    sur-m (compute-fuel-surcharge fees fuel-board vehicle base-m created-at)
                                    tot-m (compute-total base-m sur-m)
                                    origin (if pre-merger? fp (:province (:from mapped)))
                                    merged (or (.get ^HashMap (:old-prov->new-prov rules) origin) origin)
                                    region (get regions origin)
                                    cboard (c/board-on-or-before (:cap-boards rules) created-at)
                                    cap (long (if (= vehicle :vehicle/motorbike)
                                                (get (:motorbike cboard) origin)
                                                (get (:truck cboard) region)))]
                                (if (> cg cap)
                                  {:result/kind :result/rejected :result/quote (rejected-quote order-id "TOO_HEAVY")}
                                  {:result/kind :result/priced :order/id order-id :order/created-at created-at
                                   :quote/lane lane :parcel/chargeable-g cg
                                   :quote/base-vnd (:quote/base-vnd base-m)
                                   :quote/surcharge-vnd (:quote/surcharge-vnd sur-m)
                                   :quote/total-vnd (:quote/total-vnd tot-m)
                                   :route/distance-km dist :quote/vehicle vehicle
                                   :hub/origin origin :hub/merged merged :hub/region region
                                   :quote/transit-days (+ (long (:transit_days lcfg)) extra)})))))))))))))))))

(defn run-stream! [rules lines]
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
                                    q (if (= :result/rejected (:result/kind ev))
                                        (:result/quote ev)
                                        (let [cg (long (:parcel/chargeable-g ev))
                                              truck? (= :vehicle/truck (:quote/vehicle ev))]
                                          (loop [^LocalDate d (:order/created-at ev)]
                                            (let [hk (if truck?
                                                       [:truck (:hub/region ev)]
                                                       [:motorbike (if (.isBefore d merger-date) (:hub/origin ev) (:hub/merged ev))])
                                                  cb (c/board-on-or-before (:cap-boards rules) d)
                                                  cap (long (get (get cb (nth hk 0)) (nth hk 1)))
                                                  lk [hk d]
                                                  next-g (+ (long (.getOrDefault hub-load lk (long 0))) cg)]
                                              (if (<= next-g cap)
                                                (do (.put hub-load lk next-g)
                                                    {:order_id oid :status "quoted" :lane (lane-name (:quote/lane ev))
                                                     :chargeable_g cg :base (:quote/base-vnd ev)
                                                     :surcharge (:quote/surcharge-vnd ev) :total (:quote/total-vnd ev)
                                                     :distance_km (:route/distance-km ev)
                                                     :pickup_date (.toString d)
                                                     :promised_date (.toString (.plusDays d (long (:quote/transit-days ev))))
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
