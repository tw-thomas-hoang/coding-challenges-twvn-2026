(ns threeway.plain-maps
  (:require [clojure.string :as str]
            [threeway.common :as c])
  (:import [java.time LocalDate]
           [java.util HashMap]))

(set! *warn-on-reflection* true)

(defn rejected-quote [order-id reason]
  {:order_id order-id :status "rejected" :lane nil :chargeable_g nil
   :base nil :surcharge nil :total nil :distance_km nil :pickup_date nil
   :promised_date nil :duplicate false :reason reason})

(defn volumetric-weight-g ^long [^long l ^long w ^long h]
  (quot (+ (* l w h) 4) 5))

(defn chargeable-weight-g ^long [^long w ^long vol]
  (if (>= w vol) w vol))

(defn compute-base-fee ^long [fees lane ^long weight-g]
  (let [cfg (get (:lanes fees) lane)
        first-g (long (:first_block_g fees))
        extra-g (long (:extra_block_g fees))
        over (max 0 (- weight-g first-g))
        blocks (quot (+ over (dec extra-g)) extra-g)]
    (+ (long (:first_block cfg)) (* blocks (long (:per_extra_block cfg))))))

(defn compute-fuel-surcharge [fees board vehicle base ^LocalDate order-date]
  (let [cfg (get (:fuel fees) vehicle)
        price (long (get board (:type cfg)))
        steps (max 0 (quot (- price (long (:ref cfg))) 1000))
        ov (:cap_override fees)
        cap (long (if (and ov (not (.isBefore order-date ^LocalDate (:effective_from ov)))) (:cap_percent ov) (:cap_percent fees)))
        pct (min cap (* steps (long (:surcharge_percent_per_step fees))))]
    (quot (* (long base) pct) 100)))

(defn compute-total ^long [^long base ^long surcharge]
  (* (quot (+ base surcharge 500) 1000) 1000))

(defn- resolve-post-merger [rules addr province]
  (let [d (:district addr)
        nw (c/normalize-name (:ward addr))]
    (if-not (str/blank? d)
      (if-let [info (.get ^HashMap (:old->new rules) [province (c/normalize-name d) nw])]
        {:ok info}
        {:err "UNKNOWN_WARD"})
      (if-let [info (.get ^HashMap (:new->info rules) [province nw])]
        {:ok info}
        {:err "UNKNOWN_NEW_ADDRESS"}))))

(defn evaluate-order [rules raw]
  (let [order-id (:order_id raw)
        ^LocalDate created-at (c/parse-date (:created_at raw))
        pre-merger? (.isBefore created-at ^LocalDate (:merger-date rules))
        fuel-board (c/board-on-or-before (:fuel-boards rules) created-at)]
    (if-not fuel-board
      {:kind :rejected :quote (rejected-quote order-id "NO_PRICE_BOARD")}
      (let [from (:from raw) to (:to raw)
            fp (c/normalize-name (:province from)) tp (c/normalize-name (:province to))]
        (if-not (and (contains? (:provinces rules) fp) (contains? (:provinces rules) tp))
          {:kind :rejected :quote (rejected-quote order-id "UNKNOWN_PROVINCE")}
          (let [fd (:district from) td (:district to)]
            (if (and pre-merger? (or (str/blank? fd) (str/blank? td)))
              {:kind :rejected :quote (rejected-quote order-id "MISSING_DISTRICT")}
              (let [w (c/parse-pos-whole (:weight_g raw))]
                (if-not w
                  {:kind :rejected :quote (rejected-quote order-id "BAD_WEIGHT")}
                  (let [rl (:length_cm raw) rw (:width_cm raw) rh (:height_cm raw)
                        any-dim? (or (some? rl) (some? rw) (some? rh))
                        pl (when any-dim? (c/parse-pos-whole rl))
                        pw (when any-dim? (c/parse-pos-whole rw))
                        ph (when any-dim? (c/parse-pos-whole rh))]
                    (if (and any-dim? (not (and pl pw ph)))
                      {:kind :rejected :quote (rejected-quote order-id "BAD_DIMENSIONS")}
                      (let [vol (if any-dim? (volumetric-weight-g (long pl) (long pw) (long ph)) (long 0))
                            cg (chargeable-weight-g (long w) vol)
                            mapped (when-not pre-merger?
                                     (let [rf (resolve-post-merger rules from fp)]
                                       (if (:err rf) rf
                                           (let [rt (resolve-post-merger rules to tp)]
                                             (if (:err rt) rt {:from (:ok rf) :to (:ok rt)})))))]
                        (if (:err mapped)
                          {:kind :rejected :quote (rejected-quote order-id (:err mapped))}
                          (let [roads (:roads rules)
                                post-roads? (not (.isBefore created-at ^LocalDate (:effective_from roads)))
                                dist (when post-roads?
                                       (c/shortest-route-km roads (:depot (:from mapped)) (:depot (:to mapped))))]
                            (if (and post-roads? (nil? dist))
                              {:kind :rejected :quote (rejected-quote order-id "NO_ROUTE")}
                              (let [regions (:regions rules)
                                    lane (if pre-merger?
                                           (if (= fp tp)
                                             (if (= (c/normalize-name fd) (c/normalize-name td)) "LOCAL" "SAME_PROVINCE")
                                             (if (= (get regions fp) (get regions tp)) "SAME_REGION" "CROSS_REGION"))
                                           (let [mpf (:province (:from mapped)) mpt (:province (:to mapped))]
                                             (if (= mpf mpt)
                                               (if (= (:ward (:from mapped)) (:ward (:to mapped))) "LOCAL" "SAME_PROVINCE")
                                               (if (= (get regions mpf) (get regions mpt)) "SAME_REGION" "CROSS_REGION"))))
                                    fees (:fees rules)
                                    lcfg (get (:lanes fees) lane)
                                    vehicle (if post-roads?
                                              (if (<= (long dist) (long (:motorbike_max_km roads))) "motorbike" "truck")
                                              (:vehicle lcfg))
                                    extra (if post-roads? (quot (long dist) (long (:extra_day_km roads))) (long 0))
                                    base (compute-base-fee fees lane cg)
                                    surcharge (compute-fuel-surcharge fees fuel-board vehicle base created-at)
                                    total (compute-total base surcharge)
                                    origin (if pre-merger? fp (:province (:from mapped)))
                                    merged (or (.get ^HashMap (:old-prov->new-prov rules) origin) origin)
                                    region (get regions origin)
                                    cboard (c/board-on-or-before (:cap-boards rules) created-at)
                                    cap (long (if (= vehicle "motorbike")
                                                (get (:motorbike cboard) origin)
                                                (get (:truck cboard) region)))]
                                (if (> cg cap)
                                  {:kind :rejected :quote (rejected-quote order-id "TOO_HEAVY")}
                                  {:kind :priced :order-id order-id :created-at created-at
                                   :lane lane :chargeable-g cg :base base :surcharge surcharge :total total
                                   :distance-km dist :vehicle vehicle
                                   :origin origin :merged merged :region region
                                   :transit (+ (long (:transit_days lcfg)) extra)})))))))))))))))))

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
                                    q (if (= :rejected (:kind ev))
                                        (:quote ev)
                                        (let [cg (long (:chargeable-g ev))
                                              truck? (= "truck" (:vehicle ev))]
                                          (loop [^LocalDate d (:created-at ev)]
                                            (let [hk (if truck?
                                                       [:truck (:region ev)]
                                                       [:motorbike (if (.isBefore d merger-date) (:origin ev) (:merged ev))])
                                                  cb (c/board-on-or-before (:cap-boards rules) d)
                                                  cap (long (get (get cb (nth hk 0)) (nth hk 1)))
                                                  lk [hk d]
                                                  next-g (+ (long (.getOrDefault hub-load lk (long 0))) cg)]
                                              (if (<= next-g cap)
                                                (do (.put hub-load lk next-g)
                                                    {:order_id oid :status "quoted" :lane (:lane ev)
                                                     :chargeable_g cg :base (:base ev) :surcharge (:surcharge ev)
                                                     :total (:total ev) :distance_km (:distance-km ev)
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
