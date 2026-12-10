(ns last-minute.coding-challenge-4.ext.capacity-hold
  "Post-baseline capacity-hold state machine and append-only WAL replay.
  Clock-free: expiry is evaluated against explicit :now-epoch-s in each command."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [last-minute.coding-challenge-4.ext.data :as ext-data])
  (:import [java.io File FileWriter]))

(set! *warn-on-reflection* true)

(defn load-policy
  "Loads and validates capacity-hold policy JSON from `path` (default \"data/ext\")."
  ([] (ext-data/load-capacity-hold-policy "data/ext"))
  ([path] (ext-data/load-capacity-hold-policy path)))

;; Loaded from data/ext/capacity-hold-policy.json (validated with Malli); no policy values
;; are hardcoded in Clojure source.
(def default-policy
  (load-policy))

(defn empty-hub-state
  "Returns an empty single-hub state {:confirmed {} :holds {}}."
  []
  {:confirmed {}
   :holds {}})

(defn confirmed-weight-g
  "Returns permanently booked grams for `day` in `state`."
  ^long [state day]
  (long (get-in state [:confirmed day] 0)))

(defn- hold-active? [h ^long now-s]
  (and (= :held (:status h))
       (< now-s (long (:expires-at h)))))

(defn active-held-weight-g
  "Returns sum of active held grams for `day` in `state` at `now-s` epoch seconds.
  Counts :held entries strictly while `now-s` < :expires-at; does not mutate `state`."
  ^long [state day ^long now-s]
  (reduce-kv
   (fn [^long acc _ h]
     (if (and (= day (:day h)) (hold-active? h now-s))
       (+ acc (long (:weight-g h)))
       acc))
   0
   (:holds state)))

(defn- active-holds-for-account ^long [state account-id ^long now-s]
  (reduce-kv
   (fn [^long acc _ h]
     (if (and (= account-id (:account-id h)) (hold-active? h now-s))
       (inc acc)
       acc))
   0
   (:holds state)))

(defn effective-cap-g
  "Returns `base-cap-g` adjusted by `policy` :overbook-percent (default 0) via integer
  quotient by 100; does not validate `policy` sign or range."
  ^long [policy ^long base-cap-g]
  (quot (* base-cap-g (+ 100 (long (:overbook-percent policy 0)))) 100))

(defn apply-command
  "Returns [next-state result] for `op` and `hold-id` using `state`, `policy`, and
  `hub-cap-g` grams (:request-hold also uses `account-id`, `day`, `weight-g`).
  Requires monotone `now-epoch-s` timestamps; does not reconstruct historical snapshots.
  Reserves hold IDs across terminal states, applies account limits across days within `state`,
  and evaluates expiry lazily without sweeping. Stored states: :held, :booked, :released,
  :expired. Response-only statuses: :rejected-invalid-weight, :rejected-account-cap,
  :rejected-no-capacity, :rejected-released, :rejected-expired, :rejected-not-found,
  :rejected-unknown-op."
  [state policy hub-cap-g {:keys [op hold-id account-id day weight-g now-epoch-s]}]
  (let [now-s (long now-epoch-s)
        cap-g (effective-cap-g policy (long hub-cap-g))]
    (case op
      :request-hold
      (if-let [existing (get-in state [:holds hold-id])]
        (if (hold-active? existing now-s)
          [state {:status :held :hold-id hold-id :expires-at (:expires-at existing)}]
          [state {:status (if (= :held (:status existing)) :expired (:status existing))
                  :hold-id hold-id}])
        (if-not (and (int? weight-g) (pos? (long weight-g)))
          [state {:status :rejected-invalid-weight :hold-id hold-id}]
          (let [wg (long weight-g)
                used (+ (confirmed-weight-g state day) (active-held-weight-g state day now-s))
                acct-count (active-holds-for-account state account-id now-s)]
            (cond
              (>= acct-count (long (:max-active-holds-per-account policy 10)))
              [state {:status :rejected-account-cap :hold-id hold-id}]

              (> (+ used wg) cap-g)
              [state {:status :rejected-no-capacity :hold-id hold-id}]

              :else
              (let [expires-at (+ now-s (long (:hold-duration-s policy 900)))
                    entry {:hold-id hold-id
                           :account-id account-id
                           :day day
                           :weight-g wg
                           :status :held
                           :expires-at expires-at}]
                [(assoc-in state [:holds hold-id] entry)
                 {:status :held :hold-id hold-id :expires-at expires-at}])))))

      :book-hold
      (if-let [existing (get-in state [:holds hold-id])]
        (case (:status existing)
          :booked [state {:status :booked :hold-id hold-id}]
          :released [state {:status :rejected-released :hold-id hold-id}]
          :held
          (if (>= now-s (long (:expires-at existing)))
            [(assoc-in state [:holds hold-id :status] :expired)
             {:status :rejected-expired :hold-id hold-id}]
            (let [d (:day existing)
                  wg (long (:weight-g existing))
                  next-state (-> state
                                 (assoc-in [:holds hold-id :status] :booked)
                                 (update-in [:confirmed d] (fnil + 0) wg))]
              [next-state {:status :booked :hold-id hold-id}]))
          [state {:status :rejected-expired :hold-id hold-id}])
        [state {:status :rejected-not-found :hold-id hold-id}])

      :release-hold
      (if-let [existing (get-in state [:holds hold-id])]
        (if (= :held (:status existing))
          [(assoc-in state [:holds hold-id :status] :released)
           {:status :released :hold-id hold-id}]
          [state {:status (:status existing) :hold-id hold-id}])
        [state {:status :released :hold-id hold-id}])

      [state {:status :rejected-unknown-op :op op}])))

(defn append-wal!
  "Standalone demonstration helper: appends one EDN command line and flushes FileWriter.
  Does not perform fsync or append-before-ack HTTP orchestration; HTTP handlers are volatile."
  [^File wal-file cmd]
  (with-open [fw (FileWriter. wal-file true)]
    (.write fw (str (pr-str cmd) "\n"))
    (.flush fw)))

(defn replay-wal
  "Standalone single-hub demonstration helper: replays an append-only EDN WAL file under
  one fixed policy and hub-cap-g. Returns empty state when wal-file is absent; does not
  handle truncated/corrupt EDN or historical policy/capacity version changes."
  [^File wal-file policy hub-cap-g]
  (if-not (.isFile wal-file)
    (empty-hub-state)
    (with-open [rdr (io/reader wal-file :encoding "UTF-8")]
      (reduce
       (fn [st line]
         (if (str/blank? line)
           st
           (first (apply-command st policy hub-cap-g (edn/read-string line)))))
       (empty-hub-state)
       (line-seq rdr)))))
