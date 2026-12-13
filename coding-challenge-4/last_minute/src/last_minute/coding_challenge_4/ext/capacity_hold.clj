(ns last-minute.coding-challenge-4.ext.capacity-hold
  "Clock-free per-hub capacity-hold state machine and standalone append-only EDN WAL
  demonstration helpers.

  Boundaries: owns pure state transitions (`apply-command`) and capacity read calculations
  over a single hub's state map; leaves wall-clock time, concurrency synchronization,
  HTTP transport, and durable storage orchestration to callers (such as `ext.http-ring`).
  Expiry is evaluated against explicit `:now-epoch-s` in each command, clamped by a
  per-hub monotonic `:high-water-s` so backward timestamps cannot revive expired holds.

  Calculations: `canonical-day?`, `empty-hub-state`, `confirmed-weight-g`,
  `active-held-weight-g`, `effective-cap-g`, `apply-command`.
  Actions: `load-policy`, `append-wal!`, `replay-wal` (and `default-policy` at load time)."
  (:require [clojure.edn :as edn]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [last-minute.coding-challenge-4.ext.data :as ext-data])
  (:import [java.io File FileWriter]
           [java.time LocalDate]
           [java.time.format DateTimeParseException]))

(set! *warn-on-reflection* true)

(defn load-policy
  "Loads and validates `capacity-hold-policy.json` from `path` (file or directory;
  defaults to `\"data/ext\"`) via `ext.data/load-capacity-hold-policy`."
  ([] (ext-data/load-capacity-hold-policy "data/ext"))
  ([path] (ext-data/load-capacity-hold-policy path)))

(def default-policy
  "Capacity-hold policy map loaded eagerly at namespace load time from
  `\"data/ext/capacity-hold-policy.json\"` via `load-policy`. Requires that file to exist
  relative to the process working directory when this namespace loads."
  (load-policy))

(def ^:private canonical-day-re #"^\d{4}-\d{2}-\d{2}$")

(defn canonical-day?
  "Returns `true` when `day` is a strict ISO `YYYY-MM-DD` calendar date string.
  Returns `false` for `nil`, non-strings, signed years (such as `\"+02025-06-25\"`), and
  nonexistent dates (such as `\"2025-02-30\"`)."
  [day]
  (boolean
   (and (string? day)
        (re-matches canonical-day-re day)
        (try
          (LocalDate/parse day)
          true
          (catch DateTimeParseException _ false)))))

(defn empty-hub-state
  "Returns an empty single-hub state map with active-hold indexes and a monotonic clock
  high-water mark:
  - `:confirmed` `{day-str -> long-grams}` permanently booked weight per day
  - `:holds` `{hold-id -> {:hold-id :account-id :day :weight-g :status :expires-at}}`
    where `:status` is `:held`, `:booked`, `:released`, or `:expired` and `:expires-at`
    is Unix epoch seconds
  - `:active-by-day` `{day-str -> long-grams}` active `:held` weight per day
  - `:active-by-account` `{account-id -> long-count}` active `:held` count per account
  - `:expiry-queue` `sorted-set` of `[expires-at-epoch-s hold-id]` pairs for active holds
  - `:high-water-s` highest observed epoch second (`long`), or `nil` before any command."
  []
  {:confirmed {}
   :holds {}
   :active-by-day {}
   :active-by-account {}
   :expiry-queue (sorted-set)
   :high-water-s nil})

(defn- dec-map-val [m k ^long delta]
  (let [next-v (- (long (get m k 0)) delta)]
    (if (pos? next-v)
      (assoc m k next-v)
      (dissoc m k))))

(defn- remove-active-index
  "Removes a currently :held entry from active-by-day, active-by-account, and expiry-queue."
  [state {:keys [hold-id account-id day weight-g expires-at]}]
  (-> state
      (update :active-by-day dec-map-val day (long weight-g))
      (update :active-by-account dec-map-val account-id 1)
      (update :expiry-queue disj [(long expires-at) hold-id])))

(defn- sweep-expired
  "Lazily expires only entries in :expiry-queue with expires-at <= now-s."
  [state ^long now-s]
  (loop [st state]
    (if-let [[exp hid :as entry] (first (:expiry-queue st))]
      (if (<= (long exp) now-s)
        (let [h (get-in st [:holds hid])
              st' (if (and h (= :held (:status h)))
                    (-> (remove-active-index st h)
                        (assoc-in [:holds hid :status] :expired))
                    (update st :expiry-queue disj entry))]
          (recur st'))
        st)
      st)))

(defn confirmed-weight-g
  "Returns permanently booked weight in grams (`long`) for `day` in `state`, or `0` when
  `day` has no confirmed bookings."
  ^long [state day]
  (long (get-in state [:confirmed day] 0)))

(defn active-held-weight-g
  "Returns active `:held` weight in grams (`long`) for `day` in `state` at `now-s` epoch
  seconds. Evaluates expiry at `max(:high-water-s, now-s)` on a local swept copy without
  mutating `state`. Checks the `:expiry-queue` head (`O(log active)`) and reads
  `:active-by-day` without scanning historical holds; sweeps only expiring entries."
  ^long [state day ^long now-s]
  (let [eff-now (if-let [hw (:high-water-s state)]
                  (max (long hw) now-s)
                  now-s)
        swept (sweep-expired state eff-now)]
    (long (get-in swept [:active-by-day day] 0))))

(defn effective-cap-g
  "Returns `base-cap-g` (grams) adjusted by `(:overbook-percent policy 0)` as the integer
  quotient `(quot (* base-cap-g (+ 100 pct)) 100)`, computed without overflow. Returns
  `base-cap-g` unchanged at 0%. Caps the result at `Long/MAX_VALUE`; every hold weight
  is a signed long, so the cap changes no capacity comparison."
  ^long [policy ^long base-cap-g]
  (let [pct (long (:overbook-percent policy 0))]
    (if (zero? pct)
      base-cap-g
      (long (min Long/MAX_VALUE (quot (*' base-cap-g (+ 100 pct)) 100))))))

(defn- valid-hold-id? [hold-id]
  (and (string? hold-id) (not (str/blank? hold-id))))

(defn- payload-matches? [existing account-id day weight-g]
  (and (= (:account-id existing) account-id)
       (= (:day existing) day)
       (int? weight-g)
       (= (long (:weight-g existing)) (long weight-g))))

(defn apply-command
  "Applies command map `{:op :hold-id :account-id :day :weight-g :now-epoch-s}` to hub
  `state` (see `empty-hub-state`) under `policy` and `hub-cap-g` (grams), returning
  `[next-state result]`.

  Rejects non-integer `now-epoch-s` (`:rejected-invalid-time`) or blank/non-string
  `hold-id` (`:rejected-invalid-hold-id`) without changing `state`. For all other calls,
  advances `:high-water-s` monotonically to `max(:high-water-s, now-epoch-s)` and sweeps
  holds with `expires-at <= eff-now` to `:expired` before dispatching `:op`; `next-state`
  retains the advanced high-water mark and swept expirations even when the command is
  rejected.

  Operations:
  - `:request-hold`: requires canonical `day` and positive integer `weight-g` (grams).
    Reusing `hold-id` with a different `(account-id, day, weight-g)` returns
    `:rejected-conflict`; identical payload returns the existing status idempotently.
    Enforces `:max-active-holds-per-account` (default 10) and remaining capacity via
    `(> weight-g (- cap-g used))` to avoid `used + weight-g` overflow. Grants a hold for
    `(:hold-duration-s policy 900)` seconds. Does not validate `account-id` type or
    non-blankness, and always frees expired holds regardless of `:backfill-expired?`.
  - `:book-hold`: transitions `:held` to `:booked` (moving weight to `:confirmed`),
    idempotent on `:booked`, rejects `:released`, `:expired`, or missing `hold-id`.
  - `:release-hold`: transitions `:held` to `:released`, idempotent on `:released`,
    rejects `:booked`, `:expired`, or missing `hold-id`.
  - Any other `:op`: returns `:rejected-unknown-op`."
  [state policy hub-cap-g {:keys [op hold-id account-id day weight-g now-epoch-s]}]
  (cond
    (not (int? now-epoch-s))
    [state {:status :rejected-invalid-time :hold-id hold-id}]

    (not (valid-hold-id? hold-id))
    [state {:status :rejected-invalid-hold-id :hold-id hold-id}]

    :else
    (let [raw-now (long now-epoch-s)
          eff-now (if-let [hw (:high-water-s state)]
                    (max (long hw) raw-now)
                    raw-now)
          st (-> state
                 (assoc :high-water-s eff-now)
                 (sweep-expired eff-now))
          cap-g (effective-cap-g policy (long hub-cap-g))]
      (case op
        :request-hold
        (if-let [existing (get-in st [:holds hold-id])]
          (if-not (payload-matches? existing account-id day weight-g)
            [st {:status :rejected-conflict :hold-id hold-id}]
            (if (= :held (:status existing))
              [st {:status :held :hold-id hold-id :expires-at (:expires-at existing)}]
              [st {:status (:status existing) :hold-id hold-id}]))
          (cond
            (not (canonical-day? day))
            [st {:status :rejected-invalid-day :hold-id hold-id}]

            (not (and (int? weight-g) (pos? (long weight-g))))
            [st {:status :rejected-invalid-weight :hold-id hold-id}]

            :else
            (let [wg (long weight-g)
                  used (+ (confirmed-weight-g st day)
                          (long (get-in st [:active-by-day day] 0)))
                  acct-count (long (get-in st [:active-by-account account-id] 0))]
              (cond
                (>= acct-count (long (:max-active-holds-per-account policy 10)))
                [st {:status :rejected-account-cap :hold-id hold-id}]

                (> wg (- cap-g used))
                [st {:status :rejected-no-capacity :hold-id hold-id}]

                :else
                (let [expires-at (+ eff-now (long (:hold-duration-s policy 900)))
                      entry {:hold-id hold-id
                             :account-id account-id
                             :day day
                             :weight-g wg
                             :status :held
                             :expires-at expires-at}
                      next-st (-> st
                                  (assoc-in [:holds hold-id] entry)
                                  (update-in [:active-by-day day] (fnil + 0) wg)
                                  (update-in [:active-by-account account-id] (fnil inc 0))
                                  (update :expiry-queue conj [expires-at hold-id]))]
                  [next-st {:status :held :hold-id hold-id :expires-at expires-at}])))))

        :book-hold
        (if-let [existing (get-in st [:holds hold-id])]
          (case (:status existing)
            :booked [st {:status :booked :hold-id hold-id}]
            :released [st {:status :rejected-released :hold-id hold-id}]
            :expired [st {:status :rejected-expired :hold-id hold-id}]
            :held
            (let [d (:day existing)
                  wg (long (:weight-g existing))
                  next-st (-> (remove-active-index st existing)
                              (assoc-in [:holds hold-id :status] :booked)
                              (update-in [:confirmed d] (fnil + 0) wg))]
              [next-st {:status :booked :hold-id hold-id}]))
          [st {:status :rejected-not-found :hold-id hold-id}])

        :release-hold
        (if-let [existing (get-in st [:holds hold-id])]
          (case (:status existing)
            :held
            (let [next-st (-> (remove-active-index st existing)
                              (assoc-in [:holds hold-id :status] :released))]
              [next-st {:status :released :hold-id hold-id}])
            :released [st {:status :released :hold-id hold-id}]
            :booked [st {:status :rejected-already-booked :hold-id hold-id}]
            :expired [st {:status :rejected-expired :hold-id hold-id}])
          [st {:status :rejected-not-found :hold-id hold-id}])

        [st {:status :rejected-unknown-op :op op}]))))

(defn append-wal!
  "Appends one `pr-str` EDN line for `cmd` to `wal-file` (`java.io.File`) and flushes
  `FileWriter`. Standalone demonstration helper: does not call `fsync`, does not lock
  against concurrent writers, and is not wired into `ext.http-ring` (which keeps hold
  state only in memory)."
  [^File wal-file cmd]
  (with-open [fw (FileWriter. wal-file true)]
    (.write fw (str (pr-str cmd) "\n"))
    (.flush fw)))

(defn replay-wal
  "Replays an append-only EDN WAL `wal-file` (`java.io.File`) line by line through
  `apply-command` under one fixed `policy` and `hub-cap-g` (grams), returning the
  resulting hub state map. Returns `(empty-hub-state)` when `wal-file` does not exist
  and skips blank lines. Non-goals: does not recover from truncated or malformed EDN
  lines, and does not replay historical policy or capacity changes."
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
