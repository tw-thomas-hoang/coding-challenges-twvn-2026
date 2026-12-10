(ns ch.rep-data-dsl
  "Representation 2: data-dsl-interpreter.
   Transitions, guards, and effects are declared purely as EDN data, executed by a small pure interpreter."
  (:require [ch.common :as common]))

(set! *warn-on-reflection* true)

;; ---------------------------------------------------------------------------
;; Pure EDN specification (zero Clojure functions; standalone readable)
;; ---------------------------------------------------------------------------

(def hold-spec
  {:initial :requested
   :transitions
   [{:id :request->held
     :from :requested :on :request :to :held
     :when [:and [:> :cmd/weight-g 0]
                 [:> :cmd/ttl-ms 0]
                 [:<= [:+ :hub/confirmed-g :hub/active-held-g :cmd/weight-g] :hub/cap-g]]
     :effects [[:add :hub/active-held-g :cmd/weight-g]
               [:put-hold {:state :held
                           :weight-g :cmd/weight-g
                           :created-at :cmd/now
                           :expires-at [:+ :cmd/now :cmd/ttl-ms]
                           :extensions 0}]
               [:index-add [:+ :cmd/now :cmd/ttl-ms] :cmd/hold-id]
               [:reply {:status :ok :state :held :hold-id :cmd/hold-id :expires-at [:+ :cmd/now :cmd/ttl-ms]}]]}

    {:id :request->rejected-cap
     :from :requested :on :request :to :rejected-cap
     :when true
     :effects [[:reply {:status :rejected :state :rejected-cap :hold-id :cmd/hold-id :reason :over-capacity}]]}

    {:id :held->booked
     :from :held :on :book :to :booked
     :when [:< :cmd/now :hold/expires-at]
     :effects [[:sub :hub/active-held-g :hold/weight-g]
               [:add :hub/confirmed-g :hold/weight-g]
               [:update-hold {:state :booked}]
               [:index-del :hold/expires-at :cmd/hold-id]
               [:reply {:status :ok :state :booked :hold-id :cmd/hold-id}]]}

    {:id :held->expired-on-book
     :from :held :on :book :to :expired
     :when true
     :effects [[:sub :hub/active-held-g :hold/weight-g]
               [:update-hold {:state :expired}]
               [:index-del :hold/expires-at :cmd/hold-id]
               [:reply {:status :rejected :state :expired :hold-id :cmd/hold-id :reason :hold-expired}]]}

    {:id :held->released
     :from :held :on :release :to :released
     :when [:< :cmd/now :hold/expires-at]
     :effects [[:sub :hub/active-held-g :hold/weight-g]
               [:update-hold {:state :released}]
               [:index-del :hold/expires-at :cmd/hold-id]
               [:reply {:status :ok :state :released :hold-id :cmd/hold-id}]]}

    {:id :held->expired-on-rel
     :from :held :on :release :to :expired
     :when true
     :effects [[:sub :hub/active-held-g :hold/weight-g]
               [:update-hold {:state :expired}]
               [:index-del :hold/expires-at :cmd/hold-id]
               [:reply {:status :rejected :state :expired :hold-id :cmd/hold-id :reason :hold-expired}]]}

    {:id :held->expired
     :from :held :on :expire :to :expired
     :when [:>= :cmd/now :hold/expires-at]
     :effects [[:sub :hub/active-held-g :hold/weight-g]
               [:update-hold {:state :expired}]
               [:index-del :hold/expires-at :cmd/hold-id]
               [:reply {:status :ok :state :expired :hold-id :cmd/hold-id}]]}

    {:id :held->expire-noop
     :from :held :on :expire :to :held
     :when true
     :effects [[:reply {:status :rejected :state :held :hold-id :cmd/hold-id :reason :not-expired}]]}

    {:id :expired->booked-rej
     :from :expired :on :book :to :expired
     :when true
     :effects [[:reply {:status :rejected :state :expired :hold-id :cmd/hold-id :reason :hold-expired}]]}

    {:id :expired->released-rej
     :from :expired :on :release :to :expired
     :when true
     :effects [[:reply {:status :rejected :state :expired :hold-id :cmd/hold-id :reason :hold-expired}]]}

    {:id :booked->released-rej
     :from :booked :on :release :to :booked
     :when true
     :effects [[:reply {:status :rejected :state :booked :hold-id :cmd/hold-id :reason :already-booked}]]}

    {:id :booked->booked-rej
     :from :booked :on :book :to :booked
     :when true
     :effects [[:reply {:status :rejected :state :booked :hold-id :cmd/hold-id :reason :already-booked}]]}

    {:id :released->booked-rej
     :from :released :on :book :to :released
     :when true
     :effects [[:reply {:status :rejected :state :released :hold-id :cmd/hold-id :reason :already-released}]]}

    {:id :released->rel-rej
     :from :released :on :release :to :released
     :when true
     :effects [[:reply {:status :rejected :state :released :hold-id :cmd/hold-id :reason :already-released}]]}]})

;; ---------------------------------------------------------------------------
;; Small pure interpreter (~65 lines)
;; ---------------------------------------------------------------------------

(defn- resolve-ref [k st hold cmd]
  (let [ns-name (namespace k)
        field   (keyword (name k))]
    (case ns-name
      "hub"    (get st field)
      "hold"   (get hold field)
      "cmd"    (get cmd field)
      "policy" (get-in st [:policy field])
      k)))

(defn eval-expr [expr st hold cmd]
  (cond
    (keyword? expr) (if (namespace expr) (resolve-ref expr st hold cmd) expr)
    (vector? expr)  (let [[op & args] expr]
                      (case op
                        :+   (reduce (fn [^long a x] (+ a (long (eval-expr x st hold cmd)))) 0 args)
                        :<   (< (long (eval-expr (first args) st hold cmd))
                                (long (eval-expr (second args) st hold cmd)))
                        :<=  (<= (long (eval-expr (first args) st hold cmd))
                                 (long (eval-expr (second args) st hold cmd)))
                        :>   (> (long (eval-expr (first args) st hold cmd))
                                (long (eval-expr (second args) st hold cmd)))
                        :>=  (>= (long (eval-expr (first args) st hold cmd))
                                 (long (eval-expr (second args) st hold cmd)))
                        :and (every? #(boolean (eval-expr % st hold cmd)) args)))
    (map? expr)     (reduce-kv (fn [m k v] (assoc m k (eval-expr v st hold cmd))) {} expr)
    :else           expr))

(defn- apply-effect [[st outcome] [op & args] hold cmd]
  (let [hid (:hold-id cmd)]
    (case op
      :add         [(update st (keyword (name (first args))) + (long (eval-expr (second args) st hold cmd))) outcome]
      :sub         [(update st (keyword (name (first args))) - (long (eval-expr (second args) st hold cmd))) outcome]
      :put-hold    [(assoc-in st [:holds hid] (eval-expr (first args) st hold cmd)) outcome]
      :update-hold [(update-in st [:holds hid] merge (eval-expr (first args) st hold cmd)) outcome]
      :index-add   [(update st :expiry-index conj [(long (eval-expr (first args) st hold cmd))
                                                   (eval-expr (second args) st hold cmd)]) outcome]
      :index-del   [(update st :expiry-index disj [(long (eval-expr (first args) st hold cmd))
                                                   (eval-expr (second args) st hold cmd)]) outcome]
      :reply       [st (eval-expr (first args) st hold cmd)])))

(defn compile-spec
  "Indexes the EDN spec by [from-state event] for O(1) lookup, returning a pure step-single fn."
  ([spec] (compile-spec spec nil))
  ([spec cov-atom]
   (let [by-key (group-by (juxt :from :on) (:transitions spec))
         initial (:initial spec)]
     (fn [st {:keys [op hold-id] :as cmd}]
       (let [hold (get-in st [:holds hold-id])
             cur-state (if hold (:state hold) initial)
             rules (get by-key [cur-state op])]
         (if-let [rule (some (fn [{:keys [id] guard :when :as r}]
                               (let [ok (boolean (eval-expr guard st hold cmd))]
                                 (when cov-atom
                                   (swap! cov-atom update-in [:guards id ok] (fnil inc 0)))
                                 (when ok r)))
                             rules)]
           (do
             (when cov-atom
               (swap! cov-atom update-in [:transitions (:id rule)] (fnil inc 0)))
             (reduce (fn [acc eff] (apply-effect acc eff hold cmd)) [st nil] (:effects rule)))
           [st {:status :rejected :state cur-state :hold-id hold-id :reason :invalid-transition}]))))))

(def step-single (compile-spec hold-spec))
(def step (common/make-step step-single))

;; ---------------------------------------------------------------------------
;; Rehearsed rule change: extend-hold (100% pure EDN data, 0 interpreter edits)
;; ---------------------------------------------------------------------------

(def hold-spec+extend
  (update hold-spec :transitions into
          [{:id :held->extended
            :from :held :on :extend :to :held
            :when [:and [:> :cmd/extend-ms 0]
                        [:< :cmd/now :hold/expires-at]
                        [:< :hold/extensions :policy/max-extensions]]
            :effects [[:index-del :hold/expires-at :cmd/hold-id]
                      [:index-add [:+ :hold/expires-at :cmd/extend-ms] :cmd/hold-id]
                      [:update-hold {:expires-at [:+ :hold/expires-at :cmd/extend-ms]
                                     :extensions [:+ :hold/extensions 1]}]
                      [:reply {:status :ok :state :held :hold-id :cmd/hold-id
                               :expires-at [:+ :hold/expires-at :cmd/extend-ms]}]]}
           {:id :held->extend-exp-rej
            :from :held :on :extend :to :expired
            :when [:>= :cmd/now :hold/expires-at]
            :effects [[:sub :hub/active-held-g :hold/weight-g]
                      [:update-hold {:state :expired}]
                      [:index-del :hold/expires-at :cmd/hold-id]
                      [:reply {:status :rejected :state :expired :hold-id :cmd/hold-id :reason :hold-expired}]]}
           {:id :held->extend-cap-rej
            :from :held :on :extend :to :held
            :when true
            :effects [[:reply {:status :rejected :state :held :hold-id :cmd/hold-id :reason :max-extensions}]]}]))

(def step+extend (common/make-step (compile-spec hold-spec+extend)))
