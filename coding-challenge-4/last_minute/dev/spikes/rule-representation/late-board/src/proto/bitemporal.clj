(ns proto.bitemporal
  "Pure append-only fuel-board event log and 2D (effective_from, published_at) lookup.
   All time checks compare data against explicit (valid-date, as-of-recorded) inputs.
   Never reads the system clock."
  (:require [delivery.core.domain :as domain]
            [delivery.core.pricing :as pricing]
            [delivery.core.temporal :as temporal])
  (:import [java.time LocalDate]
           [java.util Arrays]))

(set! *warn-on-reflection* true)

(defn ->board-event
  "Normalizes a raw fuel board map into an immutable append-only event record.
   If :published_at is absent (baseline static file), defaults to :effective_from."
  [idx board]
  (let [eff (if (instance? LocalDate (:effective_from board))
              (:effective_from board)
              (temporal/parse-date (:effective_from board)))
        pub (cond
              (instance? LocalDate (:published_at board)) (:published_at board)
              (string? (:published_at board)) (temporal/parse-date (:published_at board))
              :else eff)]
    (assoc board
           :event-seq (long idx)
           :effective_from eff
           :published_at pub)))

(defn append-event
  "Appends an immutable fuel board event to the append-only event log."
  [event-log raw-board]
  (conj (vec event-log) (->board-event (count event-log) raw-board)))

(defn build-bitemporal-index
  "Replays an append-only vector of board events into a 2D immutable index:
   - :eff-dates   LocalDate[] sorted ascending by :effective_from
   - :buckets     vector of {:pub-dates LocalDate[] :revisions vec} sorted by (:published_at, :event-seq)"
  [event-log]
  (let [grouped (group-by :effective_from event-log)
        eff-dates (vec (sort (keys grouped)))
        buckets (mapv (fn [eff]
                        (let [revs (vec (sort-by (juxt :published_at :event-seq)
                                                 (get grouped eff)))]
                          {:pub-dates (into-array LocalDate (map :published_at revs))
                           :revisions revs}))
                      eff-dates)]
    {:eff-dates (into-array LocalDate eff-dates)
     :buckets buckets
     :event-count (count event-log)}))

(defn- latest-on-or-before-idx
  "Binary searches sorted LocalDate[] for the rightmost index whose date <= target.
   Returns -1 if all dates are strictly after target."
  ^long [^"[Ljava.time.LocalDate;" dates ^LocalDate target]
  (let [n (alength dates)]
    (if (zero? n)
      -1
      (let [idx (Arrays/binarySearch dates target)]
        (if (>= idx 0)
          ;; Handle duplicate published_at timestamps: advance to rightmost match
          (loop [i idx]
            (if (and (< (inc i) n) (.equals ^LocalDate (aget dates (inc i)) target))
              (recur (inc i))
              i))
          (let [ins (- (- idx) 1)]
            (dec ins)))))))

(defn board-as-of
  "Returns the fuel board active for valid-date as known at as-of-recorded,
   or nil if no board was effective and published by those dates.
   Depends ONLY on (index, valid-date, as-of-recorded)."
  [{:keys [^"[Ljava.time.LocalDate;" eff-dates buckets]} ^LocalDate valid-date ^LocalDate as-of-recorded]
  (let [start-idx (latest-on-or-before-idx eff-dates valid-date)]
    (loop [i start-idx]
      (when (>= i 0)
        (let [{:keys [^"[Ljava.time.LocalDate;" pub-dates revisions]} (nth buckets i)
              rev-idx (latest-on-or-before-idx pub-dates as-of-recorded)]
          (if (>= rev-idx 0)
            (nth revisions rev-idx)
            (recur (dec i))))))))

(defn price-with-board
  "Recomputes rounded VND total for an already-priced order using a specific fuel board."
  [fees vehicle base-money board]
  (let [{:keys [surcharge]} (pricing/compute-fuel-surcharge fees board vehicle base-money)]
    (long (:vnd (pricing/compute-total base-money surcharge)))))

(defn build-reconciliation-fact
  "Computes the pure decision input fact for one order given two explicit as-of dates."
  [bitemporal-idx fees policy {:keys [order-id created-at vehicle base]}
   ^LocalDate original-as-of ^LocalDate reconcile-as-of]
  (let [orig-board (board-as-of bitemporal-idx created-at original-as-of)
        rev-board  (board-as-of bitemporal-idx created-at reconcile-as-of)
        in-window? (boolean (and orig-board rev-board
                                 (not= (:event-seq orig-board) (:event-seq rev-board))))
        orig-total (when orig-board (price-with-board fees vehicle base orig-board))
        rev-total  (when rev-board  (price-with-board fees vehicle base rev-board))
        delta-vnd  (if (and orig-total rev-total)
                     (- (long rev-total) (long orig-total))
                     0)]
    {:order-id order-id
     :valid-date created-at
     :original-as-of original-as-of
     :reconcile-as-of reconcile-as-of
     :in-window? in-window?
     :policy policy
     :original-total orig-total
     :revised-total rev-total
     :delta-vnd delta-vnd}))

;; Concurrency demonstration for a live service (not used in batch CLI):
;; Immutable board log + STM refs coordinated via dosync so board snapshot swaps
;; atomically with audit/dedup state. Never uses Clojure agents for request/response.
(defn make-live-service-state [initial-events]
  {:board-log-ref (ref (vec initial-events))
   :board-idx-ref (ref (build-bitemporal-index initial-events))
   :audit-seq-ref (ref 0)})

(defn publish-board-atomic!
  "Atomically appends a revised board, rebuilds the 2D index, and advances audit seq via dosync."
  [{:keys [board-log-ref board-idx-ref audit-seq-ref]} raw-board]
  (dosync
    (let [new-log (append-event @board-log-ref raw-board)
          new-idx (build-bitemporal-index new-log)]
      (ref-set board-log-ref new-log)
      (ref-set board-idx-ref new-idx)
      (alter audit-seq-ref inc)
      {:event-count (count new-log) :audit-seq @audit-seq-ref})))
