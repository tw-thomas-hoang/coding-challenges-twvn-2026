(ns proto.data-dsl
  "Representation 2: data-dsl-interpreter.
   EDN condition/action rules evaluated by a small pure data-DSL interpreter.")

;; --- Pure Data-DSL Interpreter ---

(defn- resolve-val [facts x]
  (if (and (vector? x) (= :ref (first x)))
    (get facts (second x))
    x))

(defn- eval-clause [facts [op field & args]]
  (let [v (get facts field)]
    (case op
      :nil?     (nil? v)
      :not-nil? (some? v)
      :=        (= v (resolve-val facts (first args)))
      :<=       (and (some? v) (some? (resolve-val facts (first args)))
                     (<= (compare v (resolve-val facts (first args))) 0))
      :>        (and (some? v) (some? (resolve-val facts (first args)))
                     (> (compare v (resolve-val facts (first args))) 0))
      :<        (< (long v) (long (resolve-val facts (first args))))
      :>=       (>= (long v) (long (resolve-val facts (first args))))
      (throw (ex-info "Unknown DSL operator" {:op op :clause [op field args]})))))

(defn- matches-rule? [facts rule]
  (every? #(eval-clause facts %) (:when rule)))

(defn- materialize-action [facts rule]
  (let [base (assoc (:then rule) :row-id (:id rule))]
    (if-let [scale (:scale-cap base)]
      (-> base
          (dissoc :scale-cap)
          (assoc :cap-g (long (* (double (:base-cap-g facts)) (double scale)))))
      (if (= :base-cap (:cap-g base))
        (assoc base :cap-g (long (:base-cap-g facts)))
        base))))

(defn eval-ruleset [ruleset facts disabled-result]
  (if-not (:enabled? ruleset)
    disabled-result
    (if-let [rule (some #(when (matches-rule? facts %) %) (:rules ruleset))]
      (materialize-action facts rule)
      (:default ruleset))))

;; --- Standalone EDN Condition/Action Rulesets ---

(def price-lock-rules
  {:enabled? true
   :default {:decision :reject :reason :no-matching-rule :row-id :none}
   :rules
   [{:id :pl-no-lock
     :when [[:nil? :expires-at]]
     :then {:decision :re-quote :reason :no-lock}}
    {:id :pl-active-unchanged
     :when [[:not-nil? :expires-at]
            [:<= :request-time [:ref :expires-at]]
            [:= :fuel-changed? false]]
     :then {:decision :honour :reason :lock-active}}
    {:id :pl-active-fuel-changed
     :when [[:not-nil? :expires-at]
            [:<= :request-time [:ref :expires-at]]
            [:= :fuel-changed? true]]
     :then {:decision :honour :reason :lock-protected}}
    {:id :pl-expired-unchanged
     :when [[:not-nil? :expires-at]
            [:> :request-time [:ref :expires-at]]
            [:= :fuel-changed? false]]
     :then {:decision :honour :reason :price-unchanged}}
    {:id :pl-expired-requote
     :when [[:not-nil? :expires-at]
            [:> :request-time [:ref :expires-at]]
            [:= :fuel-changed? true]
            [:= :expired-policy :re-quote]]
     :then {:decision :re-quote :reason :expired-fuel-changed}}
    {:id :pl-expired-reject
     :when [[:not-nil? :expires-at]
            [:> :request-time [:ref :expires-at]]
            [:= :fuel-changed? true]
            [:= :expired-policy :reject]]
     :then {:decision :reject :reason :lock-expired}}]})

(def pickup-cutoff-rules
  {:enabled? true
   :default {:decision :next-day :cutoff "17:00" :row-id :co-default-moto}
   :rules
   [{:id :co-hcm-motorbike
     :when [[:= :hub "Hồ Chí Minh"] [:= :vehicle :motorbike] [:<= :request-time "17:00"]]
     :then {:decision :same-day :cutoff "17:00"}}
    {:id :co-hcm-motorbike
     :when [[:= :hub "Hồ Chí Minh"] [:= :vehicle :motorbike] [:> :request-time "17:00"]]
     :then {:decision :next-day :cutoff "17:00"}}
    {:id :co-hcm-truck
     :when [[:= :hub "Hồ Chí Minh"] [:= :vehicle :truck] [:<= :request-time "15:00"]]
     :then {:decision :same-day :cutoff "15:00"}}
    {:id :co-hcm-truck
     :when [[:= :hub "Hồ Chí Minh"] [:= :vehicle :truck] [:> :request-time "15:00"]]
     :then {:decision :next-day :cutoff "15:00"}}
    {:id :co-hn-motorbike
     :when [[:= :hub "Hà Nội"] [:= :vehicle :motorbike] [:<= :request-time "16:30"]]
     :then {:decision :same-day :cutoff "16:30"}}
    {:id :co-hn-motorbike
     :when [[:= :hub "Hà Nội"] [:= :vehicle :motorbike] [:> :request-time "16:30"]]
     :then {:decision :next-day :cutoff "16:30"}}
    {:id :co-default-truck
     :when [[:= :vehicle :truck] [:<= :request-time "15:30"]]
     :then {:decision :same-day :cutoff "15:30"}}
    {:id :co-default-truck
     :when [[:= :vehicle :truck] [:> :request-time "15:30"]]
     :then {:decision :next-day :cutoff "15:30"}}
    {:id :co-default-moto
     :when [[:= :vehicle :motorbike] [:<= :request-time "17:00"]]
     :then {:decision :same-day :cutoff "17:00"}}
    {:id :co-default-moto
     :when [[:= :vehicle :motorbike] [:> :request-time "17:00"]]
     :then {:decision :next-day :cutoff "17:00"}}]})

(def capacity-calendar-rules
  {:enabled? true
   :default {:action :normal :cap-g :base-cap :reason :normal :row-id :cal-normal}
   :rules
   [{:id :cal-tet-closed-reject
     :when [[:= :day "2026-02-17"] [:>= :slip-days [:ref :max-slip-days]]]
     :then {:action :closed-reject :cap-g 0 :reason :max-slip-exceeded}}
    {:id :cal-tet-closed
     :when [[:= :day "2026-02-17"] [:< :slip-days [:ref :max-slip-days]]]
     :then {:action :closed-slide :cap-g 0 :reason :tet-holiday}}
    {:id :cal-typhoon-dn
     :when [[:= :hub "Đà Nẵng"] [:= :day "2025-11-11"]]
     :then {:action :scaled-cap :scale-cap 0.5 :reason :typhoon-partial}}
    {:id :cal-hn-closed-reject
     :when [[:= :hub "Hà Nội"] [:= :day "2025-11-12"] [:>= :slip-days [:ref :max-slip-days]]]
     :then {:action :closed-reject :cap-g 0 :reason :max-slip-exceeded}}
    {:id :cal-hn-closed
     :when [[:= :hub "Hà Nội"] [:= :day "2025-11-12"] [:< :slip-days [:ref :max-slip-days]]]
     :then {:action :closed-slide :cap-g 0 :reason :hub-closed}}
    {:id :cal-normal
     :when []
     :then {:action :normal :cap-g :base-cap :reason :normal}}]})

(defn make-evaluators
  ([] (make-evaluators price-lock-rules pickup-cutoff-rules capacity-calendar-rules))
  ([pl-rules co-rules cal-rules]
   {:price-lock (fn [facts]
                  (eval-ruleset pl-rules
                                (update facts :fuel-changed? boolean)
                                {:decision :re-quote :reason :policy-disabled :row-id :disabled}))
    :cutoff     (fn [facts]
                  (eval-ruleset co-rules
                                facts
                                {:decision :same-day :cutoff nil :row-id :disabled}))
    :calendar   (fn [facts]
                  (eval-ruleset cal-rules
                                facts
                                {:action :normal :cap-g (long (:base-cap-g facts)) :reason :normal :row-id :disabled}))}))
