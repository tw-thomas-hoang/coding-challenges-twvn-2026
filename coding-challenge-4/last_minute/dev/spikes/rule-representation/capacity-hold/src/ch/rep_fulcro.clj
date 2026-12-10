(ns ch.rep-fulcro
  "Representation 3: fulcro-statecharts (com.fulcrologic/statecharts 1.4.0).
   Pure synchronous hot-path invocation using WorkingMemoryDataModel."
  (:require [ch.common :as common]
            [com.fulcrologic.statecharts :as sc]
            [com.fulcrologic.statecharts.chart :as chart]
            [com.fulcrologic.statecharts.data-model.operations :as ops]
            [com.fulcrologic.statecharts.elements :as ele]
            [com.fulcrologic.statecharts.events :as evts]
            [com.fulcrologic.statecharts.protocols :as sp]
            [com.fulcrologic.statecharts.simple :as simple]
            [taoensso.timbre :as timbre]))

(set! *warn-on-reflection* true)
(timbre/set-min-level! :error)

(def ^:private dm-key :com.fulcrologic.statecharts.data-model.working-memory-data-model/data-model)

(defn- track-guard [cov-atom k ok]
  (when cov-atom
    (swap! cov-atom update-in [:guards k ok] (fnil inc 0)))
  ok)

(defn- track-trans [cov-atom k]
  (when cov-atom
    (swap! cov-atom update-in [:transitions k] (fnil inc 0))))

(defn build-chart
  "Builds the Fulcro statechart for a single hold lifecycle."
  ([cov-atom] (build-chart cov-atom false))
  ([cov-atom with-extend?]
   (chart/statechart {}
     (ele/state {:id :requested}
       (ele/transition
        {:event :request :target :held
         :cond (fn [_ data]
                 (let [{:keys [weight-g ttl-ms available-g]} (get-in data [:_event :data])
                       ok (and (pos? (long weight-g))
                               (pos? (long ttl-ms))
                               (<= (long weight-g) (long available-g)))]
                   (track-guard cov-atom :fits-capacity? ok)))}
         (ele/script
          {:expr (fn [_ data]
                   (track-trans cov-atom :request->held)
                   (let [{:keys [hold-id weight-g now ttl-ms]} (get-in data [:_event :data])
                         exp (+ (long now) (long ttl-ms))]
                     [(ops/assign :weight-g (long weight-g))
                      (ops/assign :created-at (long now))
                      (ops/assign :expires-at exp)
                      (ops/assign :extensions 0)
                      (ops/assign :delta-held (long weight-g))
                      (ops/assign :delta-confirmed 0)
                      (ops/assign :index-op [:add exp hold-id])
                      (ops/assign :outcome {:status :ok :state :held :hold-id hold-id :expires-at exp})]))}))
       (ele/transition
        {:event :request :target :rejected-cap}
         (ele/script
          {:expr (fn [_ data]
                   (track-trans cov-atom :request->rejected-cap)
                   (let [{:keys [hold-id]} (get-in data [:_event :data])]
                     [(ops/assign :delta-held 0)
                      (ops/assign :delta-confirmed 0)
                      (ops/assign :index-op nil)
                      (ops/assign :outcome {:status :rejected :state :rejected-cap :hold-id hold-id :reason :over-capacity})]))})))

     (apply ele/state {:id :held}
       (concat
        [(ele/transition
          {:event :book :target :booked
           :cond (fn [_ data]
                   (let [ok (< (long (get-in data [:_event :data :now])) (long (:expires-at data)))]
                     (track-guard cov-atom :before-expiry? ok)))}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->booked)
                     (let [w (long (:weight-g data))
                           hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held (- w))
                        (ops/assign :delta-confirmed w)
                        (ops/assign :index-op [:del (:expires-at data) hid])
                        (ops/assign :outcome {:status :ok :state :booked :hold-id hid})]))}))
         (ele/transition
          {:event :book :target :expired}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->expired-on-book)
                     (let [w (long (:weight-g data))
                           hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held (- w))
                        (ops/assign :delta-confirmed 0)
                        (ops/assign :index-op [:del (:expires-at data) hid])
                        (ops/assign :outcome {:status :rejected :state :expired :hold-id hid :reason :hold-expired})]))}))
         (ele/transition
          {:event :release :target :released
           :cond (fn [_ data]
                   (let [ok (< (long (get-in data [:_event :data :now])) (long (:expires-at data)))]
                     (track-guard cov-atom :before-expiry? ok)))}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->released)
                     (let [w (long (:weight-g data))
                           hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held (- w))
                        (ops/assign :delta-confirmed 0)
                        (ops/assign :index-op [:del (:expires-at data) hid])
                        (ops/assign :outcome {:status :ok :state :released :hold-id hid})]))}))
         (ele/transition
          {:event :release :target :expired}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->expired-on-rel)
                     (let [w (long (:weight-g data))
                           hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held (- w))
                        (ops/assign :delta-confirmed 0)
                        (ops/assign :index-op [:del (:expires-at data) hid])
                        (ops/assign :outcome {:status :rejected :state :expired :hold-id hid :reason :hold-expired})]))}))
         (ele/transition
          {:event :expire :target :expired
           :cond (fn [_ data]
                   (let [ok (>= (long (get-in data [:_event :data :now])) (long (:expires-at data)))]
                     (track-guard cov-atom :at-or-after-expiry? ok)))}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->expired)
                     (let [w (long (:weight-g data))
                           hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held (- w))
                        (ops/assign :delta-confirmed 0)
                        (ops/assign :index-op [:del (:expires-at data) hid])
                        (ops/assign :outcome {:status :ok :state :expired :hold-id hid})]))}))
         (ele/transition
          {:event :expire :target :held}
           (ele/script
            {:expr (fn [_ data]
                     (track-trans cov-atom :held->expire-noop)
                     (let [hid (get-in data [:_event :data :hold-id])]
                       [(ops/assign :delta-held 0)
                        (ops/assign :delta-confirmed 0)
                        (ops/assign :index-op nil)
                        (ops/assign :outcome {:status :rejected :state :held :hold-id hid :reason :not-expired})]))}))]
        (when with-extend?
          [(ele/transition
            {:event :extend :target :held
             :cond (fn [_ data]
                     (let [{:keys [now extend-ms max-extensions]} (get-in data [:_event :data])
                           ok (and (pos? (long extend-ms))
                                   (< (long now) (long (:expires-at data)))
                                   (< (long (:extensions data 0)) (long max-extensions)))]
                       (track-guard cov-atom :can-extend? ok)))}
             (ele/script
              {:expr (fn [_ data]
                       (track-trans cov-atom :held->extended)
                       (let [{:keys [hold-id extend-ms]} (get-in data [:_event :data])
                             old-exp (long (:expires-at data))
                             new-exp (+ old-exp (long extend-ms))]
                         [(ops/assign :expires-at new-exp)
                          (ops/assign :extensions (inc (long (:extensions data 0))))
                          (ops/assign :delta-held 0)
                          (ops/assign :delta-confirmed 0)
                          (ops/assign :index-op [:move old-exp new-exp hold-id])
                          (ops/assign :outcome {:status :ok :state :held :hold-id hold-id :expires-at new-exp})]))}))
           (ele/transition
            {:event :extend :target :expired
             :cond (fn [_ data]
                     (>= (long (get-in data [:_event :data :now])) (long (:expires-at data))))}
             (ele/script
              {:expr (fn [_ data]
                       (track-trans cov-atom :held->extend-exp-rej)
                       (let [w (long (:weight-g data))
                             hid (get-in data [:_event :data :hold-id])]
                         [(ops/assign :delta-held (- w))
                          (ops/assign :delta-confirmed 0)
                          (ops/assign :index-op [:del (:expires-at data) hid])
                          (ops/assign :outcome {:status :rejected :state :expired :hold-id hid :reason :hold-expired})]))}))
           (ele/transition
            {:event :extend :target :held}
             (ele/script
              {:expr (fn [_ data]
                       (track-trans cov-atom :held->extend-cap-rej)
                       (let [hid (get-in data [:_event :data :hold-id])]
                         [(ops/assign :delta-held 0)
                          (ops/assign :delta-confirmed 0)
                          (ops/assign :index-op nil)
                          (ops/assign :outcome {:status :rejected :state :held :hold-id hid :reason :max-extensions})]))}))])))

     (ele/state {:id :expired}
       (ele/transition {:event :book :target :expired}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :expired->booked-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :expired :hold-id (get-in data [:_event :data :hold-id]) :reason :hold-expired})])}))
       (ele/transition {:event :release :target :expired}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :expired->released-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :expired :hold-id (get-in data [:_event :data :hold-id]) :reason :hold-expired})])})))

     (ele/state {:id :booked}
       (ele/transition {:event :release :target :booked}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :booked->released-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :booked :hold-id (get-in data [:_event :data :hold-id]) :reason :already-booked})])}))
       (ele/transition {:event :book :target :booked}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :booked->booked-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :booked :hold-id (get-in data [:_event :data :hold-id]) :reason :already-booked})])})))

     (ele/state {:id :released}
       (ele/transition {:event :book :target :released}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :released->booked-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :released :hold-id (get-in data [:_event :data :hold-id]) :reason :already-released})])}))
       (ele/transition {:event :release :target :released}
         (ele/script {:expr (fn [_ data]
                              (track-trans cov-atom :released->rel-rej)
                              [(ops/assign :delta-held 0) (ops/assign :delta-confirmed 0) (ops/assign :index-op nil)
                               (ops/assign :outcome {:status :rejected :state :released :hold-id (get-in data [:_event :data :hold-id]) :reason :already-released})])})))

     (ele/state {:id :rejected-cap}))))

(defn make-step-single
  ([cov-atom] (make-step-single cov-atom false))
  ([cov-atom with-extend?]
   (let [env (simple/simple-env)
         chart-id (if with-extend? ::hold-ext ::hold)
         _ (simple/register! env chart-id (build-chart cov-atom with-extend?))
         proc (::sc/processor env)
         base-wm (sp/start! proc env chart-id {::sc/session-id ::template})]
     (fn [st {:keys [op hold-id] :as cmd}]
       (let [existing (get-in st [:holds hold-id])
             wm0 (if existing
                   (update (:wm existing) dm-key dissoc :outcome :delta-held :delta-confirmed :index-op)
                   (assoc base-wm ::sc/session-id hold-id))
             avail (- (long (:cap-g st)) (+ (long (:confirmed-g st)) (long (:active-held-g st))))
             evt-data (assoc cmd
                             :available-g avail
                             :max-extensions (get-in st [:policy :max-extensions] 2))
             wm1 (sp/process-event! proc env wm0 (evts/new-event {:name op :data evt-data}))
             dm  (get wm1 dm-key)
             new-state (first (::sc/configuration wm1))
             outcome (:outcome dm)]
         (if outcome
           (let [dh (long (or (:delta-held dm) 0))
                 dc (long (or (:delta-confirmed dm) 0))
                 idx-op (:index-op dm)
                 st1 (-> st
                         (update :active-held-g + dh)
                         (update :confirmed-g + dc)
                         (cond->
                           (= :add (first idx-op))
                           (update :expiry-index conj [(second idx-op) (nth idx-op 2)])

                           (= :del (first idx-op))
                           (update :expiry-index disj [(second idx-op) (nth idx-op 2)])

                           (= :move (first idx-op))
                           (-> (update :expiry-index disj [(second idx-op) (nth idx-op 3)])
                               (update :expiry-index conj [(nth idx-op 2) (nth idx-op 3)])))
                         (cond->
                           (not= :rejected-cap new-state)
                           (assoc-in [:holds hold-id]
                                     {:state new-state
                                      :weight-g (:weight-g dm)
                                      :created-at (:created-at dm)
                                      :expires-at (:expires-at dm)
                                      :extensions (:extensions dm 0)
                                      :wm wm1})))]
             [st1 outcome])
           [st {:status :rejected :state (if existing (:state existing) :requested)
                :hold-id hold-id :reason :invalid-transition}]))))))

(def step-single (make-step-single nil false))
(def step (common/make-step step-single))
(def step+extend (common/make-step (make-step-single nil true)))
