(ns ch.rep-edn-tables
  "Representation 1: plain-edn-tables.
   Plain pure Clojure functions over an EDN transition table."
  (:require [ch.common :as common]))

(set! *warn-on-reflection* true)

(def transition-table
  {[:requested :request] [{:id :request->held         :guard :fits-capacity?      :to :held         :effect :reserve}
                          {:id :request->rejected-cap :guard :always              :to :rejected-cap :effect :reject-cap}]
   [:held      :book]    [{:id :held->booked          :guard :before-expiry?      :to :booked       :effect :confirm}
                          {:id :held->expired-on-book :guard :always              :to :expired      :effect :expire-and-reject}]
   [:held      :release] [{:id :held->released        :guard :before-expiry?      :to :released     :effect :release}
                          {:id :held->expired-on-rel  :guard :always              :to :expired      :effect :expire-and-reject}]
   [:held      :expire]  [{:id :held->expired         :guard :at-or-after-expiry? :to :expired      :effect :expire}
                          {:id :held->expire-noop     :guard :always              :to :held         :effect :reject-not-expired}]
   [:expired   :book]    [{:id :expired->booked-rej   :guard :always              :to :expired      :effect :reject-expired}]
   [:expired   :release] [{:id :expired->released-rej :guard :always              :to :expired      :effect :reject-expired}]
   [:booked    :release] [{:id :booked->released-rej  :guard :always              :to :booked       :effect :reject-booked}]
   [:booked    :book]    [{:id :booked->booked-rej    :guard :always              :to :booked       :effect :reject-booked}]
   [:released  :book]    [{:id :released->booked-rej  :guard :always              :to :released     :effect :reject-released}]
   [:released  :release] [{:id :released->rel-rej     :guard :always              :to :released     :effect :reject-released}]})

(def guards
  {:always              (fn [_ _ _] true)
   :fits-capacity?      (fn [{:keys [cap-g confirmed-g active-held-g]} _ {:keys [weight-g ttl-ms]}]
                          (and (pos? (long weight-g))
                               (pos? (long ttl-ms))
                               (<= (+ (long confirmed-g) (long active-held-g) (long weight-g))
                                   (long cap-g))))
   :before-expiry?      (fn [_ hold {:keys [now]}]
                          (< (long now) (long (:expires-at hold))))
   :at-or-after-expiry? (fn [_ hold {:keys [now]}]
                          (>= (long now) (long (:expires-at hold))))})

(def effects
  {:reserve
   (fn [st _ {:keys [hold-id weight-g now ttl-ms]}]
     (let [w (long weight-g)
           exp (+ (long now) (long ttl-ms))
           hold {:state :held :weight-g w :created-at (long now) :expires-at exp :extensions 0}]
       [(-> st
            (update :active-held-g + w)
            (assoc-in [:holds hold-id] hold)
            (update :expiry-index conj [exp hold-id]))
        {:status :ok :state :held :hold-id hold-id :expires-at exp}]))

   :reject-cap
   (fn [st _ {:keys [hold-id]}]
     [st {:status :rejected :state :rejected-cap :hold-id hold-id :reason :over-capacity}])

   :confirm
   (fn [st hold {:keys [hold-id]}]
     (let [w (long (:weight-g hold))]
       [(-> st
            (update :active-held-g - w)
            (update :confirmed-g + w)
            (assoc-in [:holds hold-id :state] :booked)
            (update :expiry-index disj [(:expires-at hold) hold-id]))
        {:status :ok :state :booked :hold-id hold-id}]))

   :release
   (fn [st hold {:keys [hold-id]}]
     (let [w (long (:weight-g hold))]
       [(-> st
            (update :active-held-g - w)
            (assoc-in [:holds hold-id :state] :released)
            (update :expiry-index disj [(:expires-at hold) hold-id]))
        {:status :ok :state :released :hold-id hold-id}]))

   :expire
   (fn [st hold {:keys [hold-id]}]
     (let [w (long (:weight-g hold))]
       [(-> st
            (update :active-held-g - w)
            (assoc-in [:holds hold-id :state] :expired)
            (update :expiry-index disj [(:expires-at hold) hold-id]))
        {:status :ok :state :expired :hold-id hold-id}]))

   :expire-and-reject
   (fn [st hold {:keys [hold-id]}]
     (let [w (long (:weight-g hold))]
       [(-> st
            (update :active-held-g - w)
            (assoc-in [:holds hold-id :state] :expired)
            (update :expiry-index disj [(:expires-at hold) hold-id]))
        {:status :rejected :state :expired :hold-id hold-id :reason :hold-expired}]))

   :reject-not-expired
   (fn [st _ {:keys [hold-id]}]
     [st {:status :rejected :state :held :hold-id hold-id :reason :not-expired}])

   :reject-expired
   (fn [st _ {:keys [hold-id]}]
     [st {:status :rejected :state :expired :hold-id hold-id :reason :hold-expired}])

   :reject-booked
   (fn [st _ {:keys [hold-id]}]
     [st {:status :rejected :state :booked :hold-id hold-id :reason :already-booked}])

   :reject-released
   (fn [st _ {:keys [hold-id]}]
     [st {:status :rejected :state :released :hold-id hold-id :reason :already-released}])})

(defn make-step-single
  "Builds a single-command step function over table, guard-map, effect-map, with optional coverage atom."
  ([table guard-map effect-map] (make-step-single table guard-map effect-map nil))
  ([table guard-map effect-map cov-atom]
   (fn [st {:keys [op hold-id] :as cmd}]
     (let [hold (get-in st [:holds hold-id])
           cur-state (if hold (:state hold) :requested)
           rules (get table [cur-state op])]
       (if-let [rule (some (fn [{:keys [guard] :as r}]
                             (let [ok ((get guard-map guard) st hold cmd)]
                               (when cov-atom
                                 (swap! cov-atom update-in [:guards guard ok] (fnil inc 0)))
                               (when ok r)))
                           rules)]
         (do
           (when cov-atom
             (swap! cov-atom update-in [:transitions (:id rule)] (fnil inc 0)))
           ((get effect-map (:effect rule)) st hold cmd))
         [st {:status :rejected :state cur-state :hold-id hold-id :reason :invalid-transition}])))))

(def step-single (make-step-single transition-table guards effects))
(def step (common/make-step step-single))

;; ---------------------------------------------------------------------------
;; Rehearsed rule change: extend-hold (held -> held with max-extensions guard)
;; ---------------------------------------------------------------------------

(def transition-table+extend
  (assoc transition-table
         [:held :extend] [{:id :held->extended       :guard :can-extend?    :to :held    :effect :extend}
                          {:id :held->extend-exp-rej :guard :at-or-after-expiry? :to :expired :effect :expire-and-reject}
                          {:id :held->extend-cap-rej :guard :always         :to :held    :effect :reject-max-extensions}]))

(def guards+extend
  (assoc guards
         :can-extend? (fn [st hold {:keys [now extend-ms]}]
                        (and (pos? (long extend-ms))
                             (< (long now) (long (:expires-at hold)))
                             (< (long (:extensions hold 0))
                                (long (get-in st [:policy :max-extensions] 2)))))))

(def effects+extend
  (assoc effects
         :extend (fn [st hold {:keys [hold-id extend-ms]}]
                   (let [old-exp (long (:expires-at hold))
                         new-exp (+ old-exp (long extend-ms))]
                     [(-> st
                          (assoc-in [:holds hold-id :expires-at] new-exp)
                          (update-in [:holds hold-id :extensions] (fnil inc 0))
                          (update :expiry-index disj [old-exp hold-id])
                          (update :expiry-index conj [new-exp hold-id]))
                      {:status :ok :state :held :hold-id hold-id :expires-at new-exp}]))
         :reject-max-extensions (fn [st _ {:keys [hold-id]}]
                                  [st {:status :rejected :state :held :hold-id hold-id :reason :max-extensions}])))

(def step+extend (common/make-step (make-step-single transition-table+extend guards+extend effects+extend)))
