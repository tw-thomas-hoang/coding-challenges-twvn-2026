(ns proto.test-suite
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [proto.state :as st]
            [proto.plain-edn :as plain]
            [proto.data-dsl :as dsl]
            [proto.odoyle-engine :as odoyle])
  (:import [java.util.zip GZIPInputStream]))

;; --- Test Harness ---

(defn run-level-1-and-2
  "Runs Level 1 (Example Mapping) + Level 2 (100% Row & Boundary Coverage)
   against one representation's evaluator map."
  [rep-name {:keys [price-lock cutoff calendar]}]
  (let [pl-cases
        [;; [name input expected-decision expected-reason expected-row-id]
         ["L1/L2 no-lock"
          {:request-time "2025-11-11T10:00:00" :expires-at nil :fuel-changed? false :expired-policy :re-quote}
          :re-quote :no-lock :pl-no-lock]
         ["L1/L2 active-unchanged (before expiry)"
          {:request-time "2025-11-11T10:00:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? false :expired-policy :re-quote}
          :honour :lock-active :pl-active-unchanged]
         ["L2 boundary request-time == expires-at (unchanged)"
          {:request-time "2025-11-11T12:00:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? false :expired-policy :reject}
          :honour :lock-active :pl-active-unchanged]
         ["L1/L2 active-fuel-changed (within window)"
          {:request-time "2025-11-11T11:30:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :reject}
          :honour :lock-protected :pl-active-fuel-changed]
         ["L2 boundary request-time == expires-at (fuel changed)"
          {:request-time "2025-11-11T12:00:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :reject}
          :honour :lock-protected :pl-active-fuel-changed]
         ["L1/L2 expired-unchanged"
          {:request-time "2025-11-11T12:00:01" :expires-at "2025-11-11T12:00:00" :fuel-changed? false :expired-policy :reject}
          :honour :price-unchanged :pl-expired-unchanged]
         ["L1/L2 expired-fuel-changed re-quote"
          {:request-time "2025-11-11T12:00:01" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :re-quote}
          :re-quote :expired-fuel-changed :pl-expired-requote]
         ["L1/L2 expired-fuel-changed reject"
          {:request-time "2025-11-11T12:00:01" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :reject}
          :reject :lock-expired :pl-expired-reject]]

        co-cases
        [["L1/L2 hcm-motorbike before cutoff"
          {:hub "Hồ Chí Minh" :vehicle :motorbike :request-time "16:59"} :same-day :co-hcm-motorbike]
         ["L2 boundary hcm-motorbike == cutoff"
          {:hub "Hồ Chí Minh" :vehicle :motorbike :request-time "17:00"} :same-day :co-hcm-motorbike]
         ["L1/L2 hcm-motorbike after cutoff"
          {:hub "Hồ Chí Minh" :vehicle :motorbike :request-time "17:01"} :next-day :co-hcm-motorbike]
         ["L2 boundary hcm-truck == cutoff"
          {:hub "Hồ Chí Minh" :vehicle :truck :request-time "15:00"} :same-day :co-hcm-truck]
         ["L1/L2 hcm-truck after cutoff"
          {:hub "Hồ Chí Minh" :vehicle :truck :request-time "15:01"} :next-day :co-hcm-truck]
         ["L2 boundary hn-motorbike == cutoff"
          {:hub "Hà Nội" :vehicle :motorbike :request-time "16:30"} :same-day :co-hn-motorbike]
         ["L1/L2 hn-motorbike after cutoff"
          {:hub "Hà Nội" :vehicle :motorbike :request-time "16:31"} :next-day :co-hn-motorbike]
         ["L2 boundary default-truck == cutoff"
          {:hub "Nam" :vehicle :truck :request-time "15:30"} :same-day :co-default-truck]
         ["L1/L2 default-truck after cutoff"
          {:hub "Nam" :vehicle :truck :request-time "15:31"} :next-day :co-default-truck]
         ["L2 boundary default-moto == cutoff"
          {:hub "Đà Nẵng" :vehicle :motorbike :request-time "17:00"} :same-day :co-default-moto]
         ["L1/L2 default-moto after cutoff"
          {:hub "Đà Nẵng" :vehicle :motorbike :request-time "17:01"} :next-day :co-default-moto]]

        cal-cases
        [["L1/L2 tet closed slide"
          {:hub "Hồ Chí Minh" :day "2026-02-17" :base-cap-g 87000000 :slip-days 0 :max-slip-days 10}
          :closed-slide 0 :tet-holiday :cal-tet-closed]
         ["L2 tet closed max-slip reject"
          {:hub "Hồ Chí Minh" :day "2026-02-17" :base-cap-g 87000000 :slip-days 10 :max-slip-days 10}
          :closed-reject 0 :max-slip-exceeded :cal-tet-closed-reject]
         ["L1/L2 typhoon partial 50pct cap Da Nang"
          {:hub "Đà Nẵng" :day "2025-11-11" :base-cap-g 8000000 :slip-days 0 :max-slip-days 10}
          :scaled-cap 4000000 :typhoon-partial :cal-typhoon-dn]
         ["L1/L2 unplanned hub closure Ha Noi slide"
          {:hub "Hà Nội" :day "2025-11-12" :base-cap-g 8000000 :slip-days 1 :max-slip-days 10}
          :closed-slide 0 :hub-closed :cal-hn-closed]
         ["L2 unplanned hub closure Ha Noi reject"
          {:hub "Hà Nội" :day "2025-11-12" :base-cap-g 8000000 :slip-days 10 :max-slip-days 10}
          :closed-reject 0 :max-slip-exceeded :cal-hn-closed-reject]
         ["L1/L2 normal day"
          {:hub "Hồ Chí Minh" :day "2025-11-11" :base-cap-g 87000000 :slip-days 0 :max-slip-days 10}
          :normal 87000000 :normal :cal-normal]]

        passed (atom 0)
        failed (atom [])
        hit-rows (atom #{})]

    (doseq [[label input exp-dec exp-rsn exp-row] pl-cases]
      (let [got (price-lock input)]
        (swap! hit-rows conj (:row-id got))
        (if (and (= exp-dec (:decision got))
                 (= exp-rsn (:reason got))
                 (= exp-row (:row-id got)))
          (swap! passed inc)
          (swap! failed conj {:rep rep-name :case label :expected [exp-dec exp-rsn exp-row] :got got}))))

    (doseq [[label input exp-dec exp-row] co-cases]
      (let [got (cutoff input)]
        (swap! hit-rows conj (:row-id got))
        (if (and (= exp-dec (:decision got))
                 (= exp-row (:row-id got)))
          (swap! passed inc)
          (swap! failed conj {:rep rep-name :case label :expected [exp-dec exp-row] :got got}))))

    (doseq [[label input exp-act exp-cap exp-rsn exp-row] cal-cases]
      (let [got (calendar input)]
        (swap! hit-rows conj (:row-id got))
        (if (and (= exp-act (:action got))
                 (= exp-cap (:cap-g got))
                 (= exp-rsn (:reason got))
                 (= exp-row (:row-id got)))
          (swap! passed inc)
          (swap! failed conj {:rep rep-name :case label :expected [exp-act exp-cap exp-rsn exp-row] :got got}))))

    {:passed @passed
     :failed @failed
     :total (+ (count pl-cases) (count co-cases) (count cal-cases))
     :covered-rows (count @hit-rows)
     :expected-rows 17}))

(defn run-level-3-properties
  "Runs Level 3 properties:
   1. Clock-independence (pure data comparison, zero wall-clock calls)
   2. Atom-per-hub concurrency
   3. Refs in one dosync (hub + dedup atomic update, no agents)
   4. Append-only event-log replay is byte-identical
   5. Disabled policies preserve baseline pass-through behavior"
  [rep-name enabled-fns disabled-fns]
  (let [passed (atom 0)
        failed (atom [])
        check (fn [label pred detail]
                (if pred
                  (swap! passed inc)
                  (swap! failed conj {:rep rep-name :case label :detail detail})))]

    ;; Prop 1: Clock-independence (same input evaluated at different wall instants -> identical)
    (let [pl-in {:request-time "2025-11-11T12:00:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :reject}
          co-in {:hub "Hồ Chí Minh" :vehicle :motorbike :request-time "17:00"}
          r1 [((:price-lock enabled-fns) pl-in) ((:cutoff enabled-fns) co-in)]
          _ (Thread/sleep 5)
          r2 [((:price-lock enabled-fns) pl-in) ((:cutoff enabled-fns) co-in)]]
      (check "L3 clock-independence" (= r1 r2) {:r1 r1 :r2 r2}))

    ;; Prop 2: Atom-per-hub concurrency (distinct hubs updated concurrently via per-hub atoms)
    (let [hub-atoms (st/make-hub-atoms ["Hồ Chí Minh" "Đà Nẵng"])
          f1 (future (st/allocate-hub-atom! hub-atoms {:hub "Hồ Chí Minh" :start-day "2025-11-11" :weight-g 5000000 :base-cap-g 87000000 :max-slip-days 10} (:calendar enabled-fns)))
          f2 (future (st/allocate-hub-atom! hub-atoms {:hub "Đà Nẵng" :start-day "2025-11-11" :weight-g 4000000 :base-cap-g 8000000 :max-slip-days 10} (:calendar enabled-fns)))
          r1 @f1
          r2 @f2]
      (check "L3 atom-per-hub concurrent update"
             (and (= :allocated (:status r1))
                  (= "2025-11-11" (:pickup-day r1))
                  (= :allocated (:status r2))
                  (= :typhoon-partial (:calendar-reason r2))
                  (= 4000000 (get @(get hub-atoms "Đà Nẵng") "2025-11-11")))
             {:r1 r1 :r2 r2}))

    ;; Prop 3: Refs in one dosync (hub + dedup atomic update; duplicate takes zero capacity)
    (let [tx (st/make-tx-state ["Đà Nẵng"])
          req {:hub "Đà Nẵng" :start-day "2025-11-11" :weight-g 3000000 :base-cap-g 8000000 :max-slip-days 10}
          f1 (future (st/allocate-with-dedup-dosync! tx "ord-dup-1" req (:calendar enabled-fns)))
          f2 (future (st/allocate-with-dedup-dosync! tx "ord-dup-1" req (:calendar enabled-fns)))
          res [@f1 @f2]
          dup-flags (set (map :duplicate res))
          used (get @(get-in tx [:hub-refs "Đà Nẵng"]) "2025-11-11")]
      (check "L3 refs-in-dosync atomic dedup + hub"
             (and (= #{false true} dup-flags)
                  (= 3000000 used))
             {:res res :used used}))

    ;; Prop 4: Append-only event-log replay is byte-identical
    (let [events [{:order-id "e-1" :created-date "2025-11-11" :hub "Đà Nẵng" :weight-g 3000000 :base-cap-g 8000000 :max-slip-days 10
                   :lock-input {:request-time "2025-11-11T16:00:00" :expires-at "2025-11-11T17:00:00" :fuel-changed? true :expired-policy :re-quote}
                   :cutoff-input {:hub "Đà Nẵng" :vehicle :motorbike :request-time "16:00"}}
                  {:order-id "e-2" :created-date "2025-11-11" :hub "Đà Nẵng" :weight-g 3000000 :base-cap-g 8000000 :max-slip-days 10
                   :lock-input {:request-time "2025-11-11T16:30:00" :expires-at "2025-11-11T16:00:00" :fuel-changed? true :expired-policy :re-quote}
                   :cutoff-input {:hub "Đà Nẵng" :vehicle :motorbike :request-time "16:30"}}
                  {:order-id "e-1" :created-date "2025-11-11" :hub "Đà Nẵng" :weight-g 3000000 :base-cap-g 8000000 :max-slip-days 10
                   :lock-input {:request-time "2025-11-11T16:00:00" :expires-at "2025-11-11T17:00:00" :fuel-changed? true :expired-policy :re-quote}
                   :cutoff-input {:hub "Đà Nẵng" :vehicle :motorbike :request-time "16:00"}}
                  {:order-id "e-3" :created-date "2025-11-11" :hub "Hà Nội" :weight-g 1000000 :base-cap-g 8000000 :max-slip-days 10
                   :lock-input {:request-time "2025-11-11T17:15:00" :expires-at "2025-11-11T17:00:00" :fuel-changed? true :expired-policy :reject}
                   :cutoff-input {:hub "Hà Nội" :vehicle :motorbike :request-time "17:15"}}
                  {:order-id "e-4" :created-date "2025-11-11" :hub "Hà Nội" :weight-g 1000000 :base-cap-g 8000000 :max-slip-days 10
                   :lock-input {:request-time "2025-11-11T17:15:00" :expires-at nil :fuel-changed? false :expired-policy :re-quote}
                   :cutoff-input {:hub "Hà Nội" :vehicle :motorbike :request-time "17:15"}}]
          run1 (pr-str (st/replay-event-log events enabled-fns))
          run2 (pr-str (st/replay-event-log events enabled-fns))]
      (check "L3 append-only event-log replay byte-identical"
             (= run1 run2)
             {:len1 (count run1) :len2 (count run2)})
      ;; Also verify e-4 rolled from 11-11 (>16:30 cutoff) to 11-12 (HN closed) to 11-13!
      (let [out4 (nth (:outputs (st/replay-event-log events enabled-fns)) 4)]
        (check "L3 cutoff + closed-day composition (11-11 -> 11-12 closed -> 11-13)"
               (= "2025-11-13" (:pickup-day out4))
               {:out4 out4})))

    ;; Prop 5: Disabled policies preserve baseline pass-through behavior
    (let [pl-d ((:price-lock disabled-fns) {:request-time "2025-11-11T18:00:00" :expires-at "2025-11-11T12:00:00" :fuel-changed? true :expired-policy :reject})
          co-d ((:cutoff disabled-fns) {:hub "Hồ Chí Minh" :vehicle :motorbike :request-time "23:59"})
          cal-d ((:calendar disabled-fns) {:hub "Đà Nẵng" :day "2025-11-11" :base-cap-g 8000000 :slip-days 0 :max-slip-days 10})]
      (check "L3 disabled policies pass-through"
             (and (= :re-quote (:decision pl-d))
                  (= :policy-disabled (:reason pl-d))
                  (= :same-day (:decision co-d))
                  (= :normal (:action cal-d))
                  (= 8000000 (:cap-g cal-d)))
             {:pl-d pl-d :co-d co-d :cal-d cal-d}))

    {:passed @passed :failed @failed :total (+ @passed (count @failed))}))

(defn check-no-clock-or-agent! [src-dir]
  (let [forbidden [#"System/currentTimeMillis" #"Instant/now" #"LocalDate/now"
                   #"LocalTime/now" #"ZonedDateTime/now" #"java\.util\.Date"
                   #"\(agent\s"]
        files (->> (file-seq (io/file src-dir))
                   (filter #(and (.isFile %) (str/ends-with? (.getName %) ".clj"))))
        hits (for [f files
                   :let [txt (slurp f)]
                   pat forbidden
                   :when (re-find pat txt)]
               {:file (.getName f) :pattern (str pat)})]
    {:clean? (empty? hits) :hits (vec hits)}))

;; --- Level 4: Real 100k Slice from load/orders-1m.jsonl.gz ---

(defn load-100k-slice [gz-path n]
  (let [mapper (json/object-mapper {:decode-key-fn keyword})
        hub-caps {"Hồ Chí Minh" 87000000
                  "Đồng Nai"    23000000
                  "Hà Nội"       8000000
                  "Đà Nẵng"      8000000
                  "Nam"        119000000
                  "Trung"       64000000
                  "Bắc"         44000000}
        times ["09:15" "11:30" "14:45" "15:00" "15:15" "16:30" "16:45" "17:00" "17:30" "19:00"]
        hubs ["Hồ Chí Minh" "Hà Nội" "Đà Nẵng" "Đồng Nai" "Nam" "Trung" "Bắc"]]
    (with-open [rdr (io/reader (GZIPInputStream. (io/input-stream gz-path)))]
      (->> (line-seq rdr)
           (take n)
           (map-indexed
             (fn [i line]
               (let [raw (json/read-value line mapper)
                     from-prov (get-in raw [:from :province])
                     vehicle (if (zero? (mod i 3)) :truck :motorbike)
                     hub (if (= vehicle :truck)
                           (nth ["Nam" "Trung" "Bắc"] (mod i 3))
                           (if (contains? hub-caps from-prov)
                             from-prov
                             (nth hubs (mod i 4))))
                     hhmm (nth times (mod i (count times)))
                     created-date (:created_at raw)
                     req-ts (str created-date "T" hhmm ":00")
                     has-lock? (not (zero? (mod i 5)))
                     expires-at (when has-lock?
                                  (if (zero? (mod i 4))
                                    (str created-date "T14:00:00")
                                    (str created-date "T20:00:00")))
                     fuel-changed? (zero? (mod i 7))
                     expired-policy (if (zero? (mod i 2)) :re-quote :reject)]
                 {:order-id (:order_id raw)
                  :created-date created-date
                  :hub hub
                  :weight-g (long (:weight_g raw))
                  :base-cap-g (long (get hub-caps hub 8000000))
                  :max-slip-days 14
                  :lock-input {:request-time req-ts
                               :expires-at expires-at
                               :fuel-changed? fuel-changed?
                               :expired-policy expired-policy}
                  :cutoff-input {:hub hub :vehicle vehicle :request-time hhmm}})))
           vec))))

(defn run-100k-once [orders policy-fns]
  (let [t0 (System/nanoTime)
        {:keys [outputs]} (st/replay-event-log orders policy-fns)
        t1 (System/nanoTime)
        elapsed-ms (/ (- t1 t0) 1e6)
        n (count outputs)
        counts (reduce (fn [acc o]
                         (-> acc
                             (update-in [:status (:status o)] (fnil inc 0))
                             (update-in [:lock (:lock-decision o)] (fnil inc 0))
                             (update-in [:cutoff (:cutoff-decision o)] (fnil inc 0))))
                       {}
                       outputs)]
    {:elapsed-ms elapsed-ms
     :us-per-order (/ (* elapsed-ms 1000.0) n)
     :counts counts}))

(defn median [xs]
  (let [s (sort xs)
        n (count s)]
    (nth s (quot n 2))))

(defn -main [& [src-dir-arg gz-path-arg]]
  (let [src-dir (or src-dir-arg (System/getenv "CC4_SPIKE_SRC") "../last_minute/dev/spikes/rule-representation/time-and-calendar/src")
        gz-path (or gz-path-arg (System/getenv "CC4_ORDERS_GZ") "../load/orders-1m.jsonl.gz")
        reps [[:plain-edn-tables
               (plain/make-evaluators)
               (plain/make-evaluators (assoc plain/price-lock-table :enabled? false)
                                      (assoc plain/pickup-cutoff-table :enabled? false)
                                      (assoc plain/capacity-calendar-table :enabled? false))]
              [:data-dsl-interpreter
               (dsl/make-evaluators)
               (dsl/make-evaluators (assoc dsl/price-lock-rules :enabled? false)
                                    (assoc dsl/pickup-cutoff-rules :enabled? false)
                                    (assoc dsl/capacity-calendar-rules :enabled? false))]
              [:odoyle-rules
               (odoyle/make-evaluators true true true)
               (odoyle/make-evaluators false false false)]]]

    (println "=== STATIC PURITY CHECK (no clock, no agent) ===")
    (println (check-no-clock-or-agent! src-dir))

    (println "\n=== LEVEL 1, 2, 3 TEST RESULTS ===")
    (doseq [[rname en dis] reps]
      (let [l12 (run-level-1-and-2 rname en)
            l3 (run-level-3-properties rname en dis)]
        (println (format "%-22s | L1+L2: %d/%d (rows %d/%d = %.0f%%) | L3: %d/%d | fails: %s"
                         (name rname)
                         (:passed l12) (:total l12)
                         (:covered-rows l12) (:expected-rows l12)
                         (* 100.0 (/ (:covered-rows l12) (:expected-rows l12)))
                         (:passed l3) (:total l3)
                         (pr-str (concat (:failed l12) (:failed l3)))))))

    (println "\n=== LEVEL 4: 100,000 REAL ORDERS (load/orders-1m.jsonl.gz) ===")
    (let [orders (load-100k-slice gz-path 100000)
          _ (println "Loaded" (count orders) "real orders from load/orders-1m.jsonl.gz")
          all-counts (atom {})]
      (doseq [[rname en _] reps]
        ;; 1 warmup run (5k orders) + 3 full 100k measured runs
        (run-100k-once (subvec orders 0 5000) en)
        (let [runs (vec (for [_ (range 3)] (run-100k-once orders en)))
              ms-list (mapv :elapsed-ms runs)
              med-ms (median ms-list)
              med-us (/ (* med-ms 1000.0) (count orders))
              counts (:counts (first runs))]
          (swap! all-counts assoc rname counts)
          (println (format "%-22s | median: %7.1f ms (runs: %.1f, %.1f, %.1f ms) | %.2f us/order (%.0f ns/order)"
                           (name rname) med-ms
                           (nth ms-list 0) (nth ms-list 1) (nth ms-list 2)
                           med-us (* med-us 1000.0)))))
      (let [c1 (:plain-edn-tables @all-counts)
            c2 (:data-dsl-interpreter @all-counts)
            c3 (:odoyle-rules @all-counts)]
        (println "\nAll 3 representations agree on 100k counts?" (= c1 c2 c3))
        (println "100k summary counts:" c1)))))
