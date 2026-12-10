(ns ch.bench
  "Level 4: 11.11 scale scenario benchmark on the real 100k slice from load/orders-1m.jsonl.gz.
   Measures median of 3 warmed runs for:
   - Single-hub atom
   - Hub + dedup dosync refs
   - Append-only event-log replay
   across all 3 representations, verifying zero oversells and byte-identical replay."
  (:require [ch.common :as common]
            [ch.rep-data-dsl :as dsl]
            [ch.rep-edn-tables :as edn]
            [ch.rep-fulcro :as fulcro]
            [clojure.java.io :as io]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.normalize :as norm]
            [delivery.core.pricing :as pricing]
            [delivery.core.temporal :as temporal]
            [delivery.shell.data :as ddata]
            [delivery.shell.stream :as dstream])
  (:import [java.io BufferedReader InputStreamReader]
           [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(defn load-100k-workload
  "Loads the real 100k orders slice, computes each order's real hub and chargeable weight,
   and generates a realistic 11.11 sale hold-then-book / hold-then-release / hold-then-expire stream."
  [data-dir orders-path]
  (let [rules (ddata/load-rules data-dir)
        cap-map (volatile! {})
        events (volatile! (transient []))
        order-count (volatile! 0)]
    (with-open [rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (io/input-stream orders-path)) "UTF-8") 65536)]
      (loop [i (long 0)]
        (when (< i 100000)
          (when-let [line (.readLine rdr)]
          (let [order (norm/parse-order (dstream/read-json-line line))
                ev    (pricing/evaluate-order rules order)]
            (when (not= :result/rejected (:kind ev))
              (let [day (:created-at ev)
                    hub-obj (dispatch/hub-key-for-day rules ev day)
                    hub-id  (str (name (:vehicle hub-obj)) ":" (:hub-name hub-obj))
                    board   (temporal/board-on-or-before (:cap-boards rules) day)
                    cap-g   (long (:grams (dispatch/daily-capacity-g board hub-obj)))
                    w-g     (long (:grams (:chargeable-g ev)))
                    oid     (:order-id ev)
                    t       (* i 60) ;; 60 ms spacing -> 100 min sale window, 10 min TTL = 10k active window
                    bucket  (mod i 20)]
                (vswap! cap-map assoc hub-id cap-g)
                (vswap! order-count inc)
                ;; Primary request
                (vswap! events conj! {:hub hub-id :op :request :hold-id oid :weight-g w-g :now t :ttl-ms 600000})
                ;; 5% duplicate request (tests dosync dedup)
                (when (zero? bucket)
                  (vswap! events conj! {:hub hub-id :op :request :hold-id oid :weight-g w-g :now (+ t 500) :ttl-ms 600000}))
                ;; Lifecycle follow-up: 60% book, 15% release, 25% expire (half of which try late book)
                (cond
                  (< bucket 12)
                  (vswap! events conj! {:hub hub-id :op :book :hold-id oid :now (+ t 120000)})

                  (< bucket 15)
                  (vswap! events conj! {:hub hub-id :op :release :hold-id oid :now (+ t 60000)})

                  (even? bucket)
                  (vswap! events conj! {:hub hub-id :op :book :hold-id oid :now (+ t 660000)})))))
            (recur (inc i))))))
    (let [sorted-evts (vec (sort-by :now (persistent! @events)))]
      {:order-count @order-count
       :event-count (count sorted-evts)
       :hub-caps    @cap-map
       :events      sorted-evts})))

(defn- median [xs]
  (let [s (sort xs)]
    (nth s (quot (count s) 2))))

(defn- run-atom-pass [step-fn hub-caps events]
  (let [hubs (reduce-kv (fn [m k cap] (assoc m k (common/make-atom-hub cap))) {} hub-caps)
        t0 (System/nanoTime)]
    (doseq [e events]
      (common/step-atom-hub! step-fn (get hubs (:hub e)) (dissoc e :hub)))
    (let [elapsed-ms (/ (- (System/nanoTime) t0) 1e6)
          states (reduce-kv (fn [m k a] (assoc m k @a)) {} hubs)]
      {:elapsed-ms elapsed-ms :states states})))

(defn- run-dosync-pass [step-fn hub-caps events]
  (let [hubs (reduce-kv (fn [m k cap] (assoc m k (common/make-dosync-hub cap))) {} hub-caps)
        t0 (System/nanoTime)]
    (doseq [e events]
      (common/step-dosync-hub! step-fn (get hubs (:hub e)) (dissoc e :hub)))
    (let [elapsed-ms (/ (- (System/nanoTime) t0) 1e6)
          states (reduce-kv (fn [m k h] (assoc m k @(:hub-ref h))) {} hubs)]
      {:elapsed-ms elapsed-ms :states states})))

(defn- run-replay-pass [step-fn hub-caps recorded-states]
  (let [t0 (System/nanoTime)
        replayed (reduce-kv (fn [m k st]
                              (let [[rst _] (common/replay-log step-fn (get hub-caps k) (:log st))]
                                (assoc m k rst)))
                            {}
                            recorded-states)
        elapsed-ms (/ (- (System/nanoTime) t0) 1e6)]
    {:elapsed-ms elapsed-ms :states replayed}))

(defn- summarize-states [states]
  (reduce-kv
   (fn [acc _ st]
     (assert (nil? (common/check-invariants st))
             (str "Invariant violation! " (common/check-invariants st)))
     (let [counts (frequencies (map :state (vals (:holds st))))]
       (-> acc
           (update :booked + (get counts :booked 0))
           (update :expired + (get counts :expired 0))
           (update :released + (get counts :released 0))
           (update :held + (get counts :held 0)))))
   {:booked 0 :expired 0 :released 0 :held 0}
   states))

(defn run-all! []
  (let [data-dir (or (System/getenv "CC4_LOAD_DATA") "../load/data")
        orders-path (or (System/getenv "CC4_ORDERS_GZ") "../load/orders-1m.jsonl.gz")
        _ (println "Loading 100k real orders workload...")
        {:keys [order-count event-count hub-caps events]} (load-100k-workload data-dir orders-path)
        _ (println (format "Workload ready: %d real orders, %d hold lifecycle commands across %d hubs"
                           order-count event-count (count hub-caps)))
        reps [{:name "plain-edn-tables"     :step edn/step}
              {:name "data-dsl-interpreter" :step dsl/step}
              {:name "fulcro-statecharts"   :step fulcro/step}]]
    (doseq [{:keys [name step]} reps]
      (println (str "\n=== Benchmarking " name " ==="))
      ;; Warmup
      (let [w (run-atom-pass step hub-caps events)]
        (println (format "  warmup atom: %.1f ms | states: %s"
                         (:elapsed-ms w) (pr-str (summarize-states (:states w))))))
      ;; 3 timed atom runs
      (let [atom-runs (mapv (fn [_] (run-atom-pass step hub-caps events)) (range 3))
            atom-ms   (median (map :elapsed-ms atom-runs))
            rec-states (:states (first atom-runs))
            ;; 3 timed dosync runs
            _ (run-dosync-pass step hub-caps events) ;; warmup dosync
            dosync-runs (mapv (fn [_] (run-dosync-pass step hub-caps events)) (range 3))
            dosync-ms   (median (map :elapsed-ms dosync-runs))
            ;; 3 timed replay runs
            replay-runs (mapv (fn [_] (run-replay-pass step hub-caps rec-states)) (range 3))
            replay-ms   (median (map :elapsed-ms replay-runs))
            ;; Verify byte-identical replay on all hubs
            byte-id? (every? (fn [[k st]]
                               (= (pr-str st) (pr-str (get-in (first replay-runs) [:states k]))))
                             rec-states)]
        (assert byte-id? (str name " replay was NOT byte-identical!"))
        (summarize-states (:states (first dosync-runs)))
        (println (format "  [RESULT] %-22s | atom: %7.1f ms (%5.2f us/order) | dosync: %7.1f ms (%5.2f us/order) | replay: %7.1f ms (%5.2f us/order) | byte-identical=%s | oversells=0"
                         name
                         atom-ms (/ (* atom-ms 1000.0) order-count)
                         dosync-ms (/ (* dosync-ms 1000.0) order-count)
                         replay-ms (/ (* replay-ms 1000.0) order-count)
                         byte-id?))))))
