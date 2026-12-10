(ns proto.state
  "Shared architectural layer for all three prototypes:
   - Pure, clock-free date arithmetic (java.time.LocalDate only on explicit input dates).
   - Concurrency: atom per hub for single-hub updates; refs in one dosync when
     hub capacity and dedup store change together; no agents.
   - Persistence: append-only event log replayed through the exact same pure functions."
  (:import [java.time LocalDate]))

(defn parse-date ^LocalDate [^String s]
  (LocalDate/parse s))

(defn plus-days ^String [^String date-str ^long n]
  (.toString (.plusDays (LocalDate/parse date-str) n)))

(defn first-eligible-day ^String [^String created-date cutoff-decision]
  (if (= :next-day cutoff-decision)
    (plus-days created-date 1)
    created-date))

;; Pure allocation over an immutable hub-usage map: {day-str -> used-g}
(defn pure-allocate-day
  "Pure function: finds the first eligible day starting from start-day where
   calendar-fn returns a capacity that fits weight-g. Returns
   {:status :allocated :pickup-day d :slip-days s :calendar-reason r :hub-usage updated-map}
   or {:status :rejected :reason r :slip-days s :hub-usage hub-usage}."
  [hub-usage {:keys [hub start-day weight-g base-cap-g max-slip-days]} calendar-fn]
  (let [max-slip (long (or max-slip-days 10))]
    (loop [slip 0]
      (let [day (if (zero? slip) start-day (plus-days start-day slip))
            cal (calendar-fn {:hub hub
                              :day day
                              :base-cap-g base-cap-g
                              :slip-days slip
                              :max-slip-days max-slip})
            action (:action cal)
            cap-g (long (:cap-g cal))]
        (cond
          (= action :closed-reject)
          {:status :rejected
           :reason (:reason cal)
           :slip-days slip
           :hub-usage hub-usage}

          (= action :closed-slide)
          (if (>= slip max-slip)
            {:status :rejected
             :reason :max-slip-exceeded
             :slip-days slip
             :hub-usage hub-usage}
            (recur (inc slip)))

          ;; :normal or :scaled-cap
          :else
          (let [used-g (long (get hub-usage day 0))
                next-g (+ used-g (long weight-g))]
            (cond
              (> (long weight-g) base-cap-g)
              {:status :rejected
               :reason :too-heavy
               :slip-days slip
               :hub-usage hub-usage}

              (<= next-g cap-g)
              {:status :allocated
               :pickup-day day
               :slip-days slip
               :calendar-reason (:reason cal)
               :hub-usage (assoc hub-usage day next-g)}

              (>= slip max-slip)
              {:status :rejected
               :reason :max-slip-exceeded
               :slip-days slip
               :hub-usage hub-usage}

              :else
              (recur (inc slip)))))))))

;; Concurrency Pattern 1: atom per hub when only one hub changes
(defn make-hub-atoms [hub-names]
  (into {} (map (fn [h] [h (atom {})]) hub-names)))

(defn allocate-hub-atom!
  "Updates a single hub's atom using compare-and-swap (swap-vals!)."
  [hub-atoms req calendar-fn]
  (let [a (get hub-atoms (:hub req))
        result-box (volatile! nil)]
    (swap! a (fn [usage]
               (let [res (pure-allocate-day usage req calendar-fn)]
                 (vreset! result-box res)
                 (:hub-usage res))))
    (dissoc @result-box :hub-usage)))

;; Concurrency Pattern 2: refs in one dosync when hub and dedup store change together
(defn make-tx-state [hub-names]
  {:hub-refs (into {} (map (fn [h] [h (ref {})]) hub-names))
   :dedup-ref (ref {})})

(defn allocate-with-dedup-dosync!
  "Atomically checks/records order-id in dedup-ref and allocates capacity in hub-ref
   inside a single STM dosync transaction. No agents."
  [{:keys [hub-refs dedup-ref]} order-id req calendar-fn]
  (dosync
    (if-let [prev (get @dedup-ref order-id)]
      (assoc prev :duplicate true)
      (let [hub-ref (get hub-refs (:hub req))
            res (pure-allocate-day @hub-ref req calendar-fn)
            out (-> (dissoc res :hub-usage)
                    (assoc :order-id order-id :duplicate false))]
        (ref-set hub-ref (:hub-usage res))
        (alter dedup-ref assoc order-id out)
        out))))

;; Persistence: append-only event log replayed through the exact same pure functions
(defn process-order-pure
  "Pure pipeline over immutable state {:hubs {hub {day g}} :dedup {id out}}
   and policy evaluator fns {:price-lock fn :cutoff fn :calendar fn}."
  [state order {:keys [price-lock cutoff calendar]}]
  (let [oid (:order-id order)]
    (if-let [prev (get-in state [:dedup oid])]
      {:state state
       :result (assoc prev :duplicate true)}
      (let [lock-res (price-lock (:lock-input order))
            cutoff-res (cutoff (:cutoff-input order))]
        (if (= :reject (:decision lock-res))
          (let [out {:order-id oid
                     :status :rejected
                     :reason (:reason lock-res)
                     :lock-decision (:decision lock-res)
                     :cutoff-decision (:decision cutoff-res)
                     :duplicate false}]
            {:state (assoc-in state [:dedup oid] out)
             :result out})
          (let [start-day (first-eligible-day (:created-date order) (:decision cutoff-res))
                hub (:hub order)
                hub-usage (get-in state [:hubs hub] {})
                alloc (pure-allocate-day hub-usage
                                         {:hub hub
                                          :start-day start-day
                                          :weight-g (:weight-g order)
                                          :base-cap-g (:base-cap-g order)
                                          :max-slip-days (:max-slip-days order)}
                                         calendar)
                out {:order-id oid
                     :status (:status alloc)
                     :pickup-day (:pickup-day alloc)
                     :slip-days (:slip-days alloc)
                     :reason (or (:reason alloc) (:calendar-reason alloc))
                     :lock-decision (:decision lock-res)
                     :lock-reason (:reason lock-res)
                     :cutoff-decision (:decision cutoff-res)
                     :duplicate false}]
            {:state (-> state
                        (assoc-in [:hubs hub] (:hub-usage alloc))
                        (assoc-in [:dedup oid] out))
             :result out}))))))

(defn replay-event-log
  "Replays an append-only sequence of order events through process-order-pure.
   Returns {:state final-state :outputs vector-of-outputs}."
  [events policy-fns]
  (reduce (fn [{:keys [state outputs]} event]
            (let [{:keys [state result]} (process-order-pure state event policy-fns)]
              {:state state
               :outputs (conj outputs result)}))
          {:state {:hubs {} :dedup {}} :outputs []}
          events))
