(ns ch.common
  "Shared pure hub state, lazy expiry driver, concurrency wrappers (atom per hub,
   refs in dosync for hub+dedup), and append-only event-log replay.")

(set! *warn-on-reflection* true)

(def default-policy
  {:max-extensions 2})

(defn empty-hub
  "Creates an initial pure hub-day state with daily capacity cap-g (grams)."
  ([cap-g] (empty-hub cap-g default-policy))
  ([cap-g policy]
   {:cap-g         (long cap-g)
    :confirmed-g   0
    :active-held-g 0
    :holds         {}
    :expiry-index  (sorted-set)
    :policy        policy
    :log           []}))

(defn prune-expired
  "Lazily expires all :held holds with expires-at <= now via the engine's own :expire transition.
   Depends strictly on request-time `now`, never on a system clock."
  [step-single-fn state now]
  (let [now (long now)]
    (loop [st state]
      (if-let [[exp-at hid] (first (:expiry-index st))]
        (if (<= (long exp-at) now)
          (let [[st' _] (step-single-fn st {:op :expire :hold-id hid :now now})]
            (recur st'))
          st)
        st))))

(defn make-step
  "Wraps a representation's single-command pure transition fn so that:
   1. Any expired holds (expires-at <= (:now cmd)) are lazily expired first on :request.
   2. The command is executed through step-single-fn.
   3. The command is appended to the append-only :log."
  [step-single-fn]
  (fn [state cmd]
    (let [state0 (if (= :request (:op cmd))
                   (prune-expired step-single-fn state (:now cmd))
                   state)
          [state1 outcome] (step-single-fn state0 cmd)
          state2 (update state1 :log conj cmd)]
      [state2 outcome])))

(defn replay-log
  "Replays an append-only event log from an empty hub through the exact same pure step-fn."
  ([step-fn cap-g event-log] (replay-log step-fn cap-g default-policy event-log))
  ([step-fn cap-g policy event-log]
   (reduce
    (fn [[st outcomes] cmd]
      (let [[st' out] (step-fn st cmd)]
        [st' (conj outcomes out)]))
    [(empty-hub cap-g policy) []]
    event-log)))

;; ---------------------------------------------------------------------------
;; Concurrency wrappers (NO agents; atom per hub, refs in dosync for hub+dedup)
;; ---------------------------------------------------------------------------

(defn make-atom-hub
  "Single-hub concurrency wrapper using one Clojure atom per hub."
  ([cap-g] (atom (empty-hub cap-g)))
  ([cap-g policy] (atom (empty-hub cap-g policy))))

(defn step-atom-hub!
  "Applies cmd to a single-hub atom via pure swap! (compare-and-swap)."
  [step-fn hub-atom cmd]
  (let [out-box (volatile! nil)]
    (swap! hub-atom
           (fn [st]
             (let [[st' out] (step-fn st cmd)]
               (vreset! out-box out)
               st')))
    @out-box))

(defn make-dosync-hub
  "Hub + dedup store concurrency wrapper using Clojure refs coordinated in one dosync."
  ([cap-g] (make-dosync-hub cap-g default-policy))
  ([cap-g policy]
   {:hub-ref   (ref (empty-hub cap-g policy))
    :dedup-ref (ref {})}))

(defn step-dosync-hub!
  "Atomically checks dedup-ref and updates hub-ref + dedup-ref in a single dosync transaction.
   Keyed by [(:op cmd) (:hold-id cmd) (:cmd-id cmd)] or (:cmd-id cmd) when present, falling back
   to (:hold-id cmd) for :request idempotency."
  [step-fn {:keys [hub-ref dedup-ref]} cmd]
  (let [dedup-key (or (:cmd-id cmd)
                      (when (= :request (:op cmd)) [:request (:hold-id cmd)]))]
    (dosync
     (if (and dedup-key (contains? @dedup-ref dedup-key))
       (assoc (get @dedup-ref dedup-key) :duplicate true)
       (let [[st' out] (step-fn @hub-ref cmd)]
         (ref-set hub-ref st')
         (when dedup-key
           (alter dedup-ref assoc dedup-key out))
         (assoc out :duplicate false))))))

;; ---------------------------------------------------------------------------
;; Invariants & coverage helpers
;; ---------------------------------------------------------------------------

(defn check-invariants
  "Returns nil if all hub invariants hold, or a descriptive map on violation."
  [{:keys [cap-g confirmed-g active-held-g holds]}]
  (let [sum-held (reduce (fn [^long acc [_ h]]
                           (if (= :held (:state h))
                             (+ acc (long (:weight-g h)))
                             acc))
                         0
                         holds)]
    (cond
      (< confirmed-g 0) {:error :negative-confirmed :confirmed-g confirmed-g}
      (< active-held-g 0) {:error :negative-held :active-held-g active-held-g}
      (not= active-held-g sum-held) {:error :held-sum-mismatch
                                     :active-held-g active-held-g
                                     :sum-held sum-held}
      (> (+ confirmed-g active-held-g) cap-g) {:error :over-allocated
                                               :confirmed-g confirmed-g
                                               :active-held-g active-held-g
                                               :cap-g cap-g}
      :else nil)))
