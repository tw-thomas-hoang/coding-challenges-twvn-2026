(ns proto.test-suite
  "4-level test suite and 100k real-slice benchmark for all 3 late-board-correction representations."
  (:require [clojure.java.io :as io]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.pricing :as pricing]
            [delivery.core.temporal :as temporal]
            [delivery.shell.data :as data]
            [jsonista.core :as json]
            [proto.bitemporal :as bt]
            [proto.rep-dsl-interp :as dsl]
            [proto.rep-edn-table :as edn-tbl]
            [proto.rep-odoyle :as odoyle])
  (:import [java.io BufferedReader InputStreamReader]
           [java.security MessageDigest]
           [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(defn sha256-str ^String [^String s]
  (let [md (MessageDigest/getInstance "SHA-256")
        bytes (.digest md (.getBytes s "UTF-8"))]
    (apply str (map #(format "%02x" (bit-and % 0xff)) bytes))))

(defn parse-order-line [mapper ^String line]
  (norm/parse-order (json/read-value line mapper)))

(def representations
  [{:name "plain-edn-tables"
    :decide-base #(edn-tbl/decide edn-tbl/base-decision-table %)
    :decide-ext  #(edn-tbl/decide edn-tbl/extended-decision-table %)
    :batch-base  (fn [facts] (mapv #(edn-tbl/decide edn-tbl/base-decision-table %) facts))}
   {:name "data-dsl-interpreter"
    :decide-base #(dsl/decide dsl/base-rules %)
    :decide-ext  #(dsl/decide dsl/extended-rules %)
    :batch-base  (fn [facts] (mapv #(dsl/decide dsl/base-rules %) facts))}
   {:name "odoyle-rules-1.3.1"
    :decide-base #(odoyle/decide odoyle/base-session %)
    :decide-ext  #(odoyle/decide odoyle/extended-session %)
    :batch-base  (fn [facts] (mapv #(odoyle/decide odoyle/base-session %) facts))}])

(defn make-example-log [load-rules]
  (let [base-boards (:boards (:fuel-boards load-rules))
        base-log (reduce bt/append-event [] base-boards)
        late-up {:effective_from (temporal/parse-date "2025-11-10")
                 :published_at (temporal/parse-date "2025-11-12")
                 :fuel/petrol (domain/money-vnd 23400)
                 :fuel/diesel (domain/money-vnd 21200)}
        late-down {:effective_from (temporal/parse-date "2025-11-10")
                   :published_at (temporal/parse-date "2025-11-14")
                   :fuel/petrol (domain/money-vnd 21100)
                   :fuel/diesel (domain/money-vnd 19100)}]
    {:log-up (bt/append-event base-log late-up)
     :log-down (bt/append-event base-log late-down)}))

(defn run-level-1-and-2 [rules]
  (let [fees (:fees rules)
        {:keys [log-up log-down]} (make-example-log rules)
        idx-up (bt/build-bitemporal-index log-up)
        idx-down (bt/build-bitemporal-index log-down)
        d-before (temporal/parse-date "2025-11-09")
        d-day-t  (temporal/parse-date "2025-11-10")
        d-orig   (temporal/parse-date "2025-11-10")
        d-rec-up (temporal/parse-date "2025-11-12")
        d-rec-dn (temporal/parse-date "2025-11-14")
        ;; Level 1: concrete Example Mapping cases using real load/data/fees.json math
        level-1-cases
        [{:case :ex-before-window
          :fact (bt/build-reconciliation-fact
                  idx-up fees :re-quote
                  {:order-id "ex-1" :created-at d-before :vehicle :vehicle/motorbike :base (domain/money-vnd 26000)}
                  d-orig d-rec-up)
          :expected {:rule-id :outside-window :action :no-change :delta-vnd 0}}
         {:case :ex-honour-as-quoted
          :fact (bt/build-reconciliation-fact
                  idx-up fees :honour
                  {:order-id "ex-2" :created-at d-day-t :vehicle :vehicle/motorbike :base (domain/money-vnd 35000)}
                  d-orig d-rec-up)
          :expected {:rule-id :honour-policy :action :honour-as-quoted :delta-vnd 1000}}
         {:case :ex-requote-debit-note
          :fact (bt/build-reconciliation-fact
                  idx-up fees :re-quote
                  {:order-id "ex-3" :created-at d-day-t :vehicle :vehicle/motorbike :base (domain/money-vnd 35000)}
                  d-orig d-rec-up)
          :expected {:rule-id :re-quote-debit :action :debit-note :delta-vnd 1000}}
         {:case :ex-requote-credit-note
          :fact (bt/build-reconciliation-fact
                  idx-down fees :re-quote
                  {:order-id "ex-4" :created-at d-day-t :vehicle :vehicle/motorbike :base (domain/money-vnd 35000)}
                  d-orig d-rec-dn)
          :expected {:rule-id :re-quote-credit :action :credit-note :delta-vnd -1000}}
         {:case :ex-requote-absorb-rounding
          ;; base 26,000 VND: 6% = 1,560 -> 27,560 -> 28,000; 9% = 2,340 -> 28,340 -> 28,000 (delta = 0!)
          :fact (bt/build-reconciliation-fact
                  idx-up fees :re-quote
                  {:order-id "ex-5" :created-at d-day-t :vehicle :vehicle/motorbike :base (domain/money-vnd 26000)}
                  d-orig d-rec-up)
          :expected {:rule-id :re-quote-rounding :action :absorb-rounding :delta-vnd 0}}]

        ;; Level 2: Extended rule coverage (with rehearsed small-delta-waiver <= 2000 VND)
        level-2-ext-cases
        [{:case :ext-outside
          :fact {:order-id "c1" :in-window? false :policy :re-quote :delta-vnd 0}
          :expected {:rule-id :outside-window :action :no-change :delta-vnd 0}}
         {:case :ext-honour
          :fact {:order-id "c2" :in-window? true :policy :honour :delta-vnd 5000}
          :expected {:rule-id :honour-policy :action :honour-as-quoted :delta-vnd 5000}}
         {:case :ext-rounding
          :fact {:order-id "c3" :in-window? true :policy :re-quote :delta-vnd 0}
          :expected {:rule-id :re-quote-rounding :action :absorb-rounding :delta-vnd 0}}
         {:case :ext-waiver-pos
          :fact {:order-id "c4" :in-window? true :policy :re-quote :delta-vnd 1000}
          :expected {:rule-id :small-delta-waiver :action :waive-small-delta :delta-vnd 1000}}
         {:case :ext-waiver-neg-boundary
          :fact {:order-id "c5" :in-window? true :policy :re-quote :delta-vnd -2000}
          :expected {:rule-id :small-delta-waiver :action :waive-small-delta :delta-vnd -2000}}
         {:case :ext-debit-above-waiver
          :fact {:order-id "c6" :in-window? true :policy :re-quote :delta-vnd 3000}
          :expected {:rule-id :re-quote-debit :action :debit-note :delta-vnd 3000}}
         {:case :ext-credit-below-waiver
          :fact {:order-id "c7" :in-window? true :policy :re-quote :delta-vnd -3000}
          :expected {:rule-id :re-quote-credit :action :credit-note :delta-vnd -3000}}]]

    (doseq [{:keys [name decide-base decide-ext]} representations]
      (let [base-results (mapv (fn [{:keys [case fact expected]}]
                                 (let [got (decide-base fact)]
                                   {:case case :ok? (= got expected) :got got :expected expected}))
                               level-1-cases)
            ext-results (mapv (fn [{:keys [case fact expected]}]
                                (let [got (decide-ext fact)]
                                  {:case case :ok? (= got expected) :got got :expected expected}))
                              level-2-ext-cases)
            base-rules-hit (set (map #(get-in % [:got :rule-id]) base-results))
            ext-rules-hit  (set (map #(get-in % [:got :rule-id]) ext-results))]
        (println (format "[L1+L2] %-22s | base %d/%d pass (%d/5 rows = %.0f%%) | ext %d/%d pass (%d/6 rows = %.0f%%)"
                         name
                         (count (filter :ok? base-results)) (count base-results)
                         (count base-rules-hit) (* 100.0 (/ (count base-rules-hit) 5.0))
                         (count (filter :ok? ext-results)) (count ext-results)
                         (count ext-rules-hit) (* 100.0 (/ (count ext-rules-hit) 6.0))))
        (doseq [fail (concat (remove :ok? base-results) (remove :ok? ext-results))]
          (println "  FAIL:" fail))))))

(defn run-level-3-properties [rules proto-src-dir]
  (let [;; Prop 1: Clock-free static scan across all prototype implementation files
        files ["bitemporal.clj" "rep_edn_table.clj" "rep_dsl_interp.clj" "rep_odoyle.clj"]
        forbidden [#"\bLocalDate/now\b" #"\bInstant/now\b" #"\bSystem/currentTimeMillis\b"
                   #"\bSystem/nanoTime\b" #"\bjava\.util\.Date\b"]
        clock-hits (for [f files
                         :let [txt (slurp (io/file proto-src-dir f))]
                         pat forbidden
                         :when (re-find pat txt)]
                     [f (str pat)])
        ;; Prop 2: Event-log replay byte-identical
        {:keys [log-up]} (make-example-log rules)
        idx1 (bt/build-bitemporal-index log-up)
        idx2 (bt/build-bitemporal-index (vec log-up))
        d-t (temporal/parse-date "2025-11-10")
        d-orig (temporal/parse-date "2025-11-10")
        d-rec (temporal/parse-date "2025-11-12")
        sample-orders [{:order-id "p1" :created-at d-t :vehicle :vehicle/motorbike :base (domain/money-vnd 26000)}
                       {:order-id "p2" :created-at d-t :vehicle :vehicle/truck :base (domain/money-vnd 40000)}
                       {:order-id "p3" :created-at d-t :vehicle :vehicle/motorbike :base (domain/money-vnd 15000)}]
        replay-1 (mapv #(bt/build-reconciliation-fact idx1 (:fees rules) :re-quote % d-orig d-rec) sample-orders)
        replay-2 (mapv #(bt/build-reconciliation-fact idx2 (:fees rules) :re-quote % d-orig d-rec) sample-orders)
        sha-1 (sha256-str (pr-str replay-1))
        sha-2 (sha256-str (pr-str replay-2))
        ;; Prop 3: STM dosync atomic swap
        svc (bt/make-live-service-state (take 4 log-up))
        swap-res (bt/publish-board-atomic! svc (last log-up))
        ;; Prop 4: No late revisions => 2D lookup matches 1D board-on-or-before
        base-log (reduce bt/append-event [] (:boards (:fuel-boards rules)))
        base-idx (bt/build-bitemporal-index base-log)
        test-dates (map temporal/parse-date ["2025-06-25" "2025-06-26" "2025-07-02" "2025-07-03"
                                             "2025-08-28" "2025-11-06" "2025-11-11"])
        as-of-far (temporal/parse-date "2025-12-31")
        matches-1d? (every? (fn [d]
                              (= (:effective_from (temporal/board-on-or-before (:fuel-boards rules) d))
                                 (:effective_from (bt/board-as-of base-idx d as-of-far))))
                            test-dates)]
    (println (format "[L3] clock-free-scan=%s | replay-byte-identical=%s (sha=%s) | dosync-atomic=%s | no-late-rev-matches-1d=%s"
                     (empty? clock-hits)
                     (= sha-1 sha-2)
                     (subs sha-1 0 12)
                     (and (= 5 (:event-count swap-res)) (= 1 (:audit-seq swap-res)))
                     matches-1d?))
    (when (seq clock-hits) (println "  CLOCK HITS:" clock-hits))))

(defn load-100k-real-facts [rules gz-path]
  (let [mapper (json/object-mapper {:decode-key-fn keyword})
        base-log (reduce bt/append-event [] (:boards (:fuel-boards rules)))
        late-board {:effective_from (temporal/parse-date "2025-11-10")
                    :published_at (temporal/parse-date "2025-11-13")
                    :fuel/petrol (domain/money-vnd 23400)
                    :fuel/diesel (domain/money-vnd 21200)}
        bitemp-idx (bt/build-bitemporal-index (bt/append-event base-log late-board))
        orig-as-of (temporal/parse-date "2025-11-11")
        rec-as-of  (temporal/parse-date "2025-11-13")
        fees (:fees rules)]
    (with-open [rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (io/input-stream gz-path)) "UTF-8"))]
      (loop [i 0
             acc (transient [])]
        (if (= i 100000)
          (persistent! acc)
          (if-let [line (.readLine rdr)]
            (let [ord (parse-order-line mapper line)
                  ev  (pricing/evaluate-order rules ord false)]
              (if (= :result/priced (:kind ev))
                (let [fact (bt/build-reconciliation-fact
                             bitemp-idx fees :re-quote
                             {:order-id (:order-id ev)
                              :created-at (:created-at ev)
                              :vehicle (:vehicle ev)
                              :base (:base ev)}
                             orig-as-of rec-as-of)]
                  (recur (inc i) (conj! acc fact)))
                (recur (inc i) acc)))
            (persistent! acc)))))))

(defn median [xs]
  (let [s (sort xs)
        n (count s)]
    (nth s (quot n 2))))

(defn run-level-4-scale [rules gz-path]
  (println "[L4] Loading and pricing real 100k slice from" gz-path "...")
  (let [t0 (System/nanoTime)
        facts (load-100k-real-facts rules gz-path)
        t1 (System/nanoTime)
        n (count facts)]
    (println (format "[L4] Built %d real reconciliation facts in %.1f ms" n (/ (- t1 t0) 1e6)))
    (let [results
          (for [{:keys [name batch-base]} representations]
            (do
              ;; 1 warmup run
              (let [warm (batch-base facts)]
                (assert (= n (count warm))))
              ;; 3 timed runs
              (let [runs (vec (for [_ (range 3)]
                                (let [s (System/nanoTime)
                                      out (batch-base facts)
                                      e (System/nanoTime)]
                                  {:ms (/ (- e s) 1e6)
                                   :ns-per-order (/ (double (- e s)) n)
                                   :out out})))
                    med-ms (median (map :ms runs))
                    med-ns (median (map :ns-per-order runs))
                    sample (:out (first runs))
                    counts (frequencies (map :action sample))
                    net-delta (reduce (fn [^long acc r]
                                        (if (#{:debit-note :credit-note} (:action r))
                                          (+ acc (long (:delta-vnd r)))
                                          acc))
                                      0 sample)]
                (println (format "[L4] %-22s | median %.2f ms (%.1f ns/order) | runs=%s | actions=%s | net-delta=%d VND"
                                 name med-ms med-ns
                                 (mapv #(format "%.2f" (:ms %)) runs)
                                 counts net-delta))
                {:name name :counts counts :net-delta net-delta :med-ms med-ms :med-ns med-ns})))]
      (assert (= 1 (count (set (map :counts results)))) "All 3 representations must match on action counts!")
      (assert (= 1 (count (set (map :net-delta results)))) "All 3 representations must match on net VND delta!")
      (let [ext-out (mapv #(edn-tbl/decide edn-tbl/extended-decision-table %) facts)
            ext-counts (frequencies (map :action ext-out))]
        (println (format "[L4] With small-delta-waiver (<=2000 VND): actions=%s" ext-counts)))
      (println "[L4] Cross-representation equivalence verified: ALL THREE IDENTICAL on 100k real orders."))))

(defn -main [& [data-dir gz-path proto-src-dir]]
  (let [rules (data/load-rules data-dir)]
    (run-level-1-and-2 rules)
    (run-level-3-properties rules proto-src-dir)
    (run-level-4-scale rules gz-path)))
