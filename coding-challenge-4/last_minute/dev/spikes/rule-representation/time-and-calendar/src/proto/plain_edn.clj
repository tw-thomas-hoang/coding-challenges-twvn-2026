(ns proto.plain-edn
  "Representation 1: plain-edn-tables.
   Plain pure Clojure functions over flat EDN decision tables.")

;; --- Standalone EDN Decision Tables ---

(def price-lock-table
  {:enabled? true
   :rows
   [{:id :pl-no-lock
     :has-lock? false :within-window? :any :fuel-changed? :any :expired-policy :any
     :decision :re-quote :reason :no-lock}
    {:id :pl-active-unchanged
     :has-lock? true :within-window? true :fuel-changed? false :expired-policy :any
     :decision :honour :reason :lock-active}
    {:id :pl-active-fuel-changed
     :has-lock? true :within-window? true :fuel-changed? true :expired-policy :any
     :decision :honour :reason :lock-protected}
    {:id :pl-expired-unchanged
     :has-lock? true :within-window? false :fuel-changed? false :expired-policy :any
     :decision :honour :reason :price-unchanged}
    {:id :pl-expired-requote
     :has-lock? true :within-window? false :fuel-changed? true :expired-policy :re-quote
     :decision :re-quote :reason :expired-fuel-changed}
    {:id :pl-expired-reject
     :has-lock? true :within-window? false :fuel-changed? true :expired-policy :reject
     :decision :reject :reason :lock-expired}]})

(def pickup-cutoff-table
  {:enabled? true
   :rows
   [{:id :co-hcm-motorbike :hub "Hồ Chí Minh" :vehicle :motorbike :cutoff "17:00"}
    {:id :co-hcm-truck     :hub "Hồ Chí Minh" :vehicle :truck     :cutoff "15:00"}
    {:id :co-hn-motorbike  :hub "Hà Nội"      :vehicle :motorbike :cutoff "16:30"}
    {:id :co-default-truck :hub :any          :vehicle :truck     :cutoff "15:30"}
    {:id :co-default-moto  :hub :any          :vehicle :motorbike :cutoff "17:00"}]})

(def capacity-calendar-table
  {:enabled? true
   :rows
   [{:id :cal-tet-closed
     :hub :any :day "2026-02-17" :kind :holiday-closed :scale 0.0 :reason :tet-holiday}
    {:id :cal-typhoon-dn
     :hub "Đà Nẵng" :day "2025-11-11" :kind :typhoon-partial :scale 0.5 :reason :typhoon-partial}
    {:id :cal-hn-closed
     :hub "Hà Nội" :day "2025-11-12" :kind :hub-closed :scale 0.0 :reason :hub-closed}]})

;; --- Pure evaluators ---

(defn- field-match? [expected actual]
  (or (= expected :any) (= expected actual)))

(defn eval-price-lock
  [table {:keys [request-time expires-at fuel-changed? expired-policy]}]
  (if-not (:enabled? table)
    {:decision :re-quote :reason :policy-disabled :row-id :disabled}
    (let [has-lock? (some? expires-at)
          within-window? (and has-lock? (<= (compare request-time expires-at) 0))]
      (if-let [row (some (fn [r]
                           (when (and (field-match? (:has-lock? r) has-lock?)
                                      (field-match? (:within-window? r) within-window?)
                                      (field-match? (:fuel-changed? r) (boolean fuel-changed?))
                                      (field-match? (:expired-policy r) expired-policy))
                             r))
                         (:rows table))]
        {:decision (:decision row) :reason (:reason row) :row-id (:id row)}
        {:decision :reject :reason :no-matching-rule :row-id :none}))))

(defn eval-pickup-cutoff
  [table {:keys [hub vehicle request-time]}]
  (if-not (:enabled? table)
    {:decision :same-day :cutoff nil :row-id :disabled}
    (let [row (some (fn [r]
                      (when (and (field-match? (:hub r) hub)
                                 (field-match? (:vehicle r) vehicle))
                        r))
                    (:rows table))
          cutoff (:cutoff row)
          decision (if (<= (compare request-time cutoff) 0) :same-day :next-day)]
      {:decision decision :cutoff cutoff :row-id (:id row)})))

(defn eval-capacity-calendar
  [table {:keys [hub day base-cap-g slip-days max-slip-days]}]
  (if-not (:enabled? table)
    {:action :normal :cap-g (long base-cap-g) :reason :normal :row-id :disabled}
    (if-let [row (some (fn [r]
                         (when (and (= (:day r) day)
                                    (field-match? (:hub r) hub))
                           r))
                       (:rows table))]
      (case (:kind row)
        (:holiday-closed :hub-closed)
        (if (>= (long slip-days) (long max-slip-days))
          {:action :closed-reject :cap-g 0 :reason :max-slip-exceeded :row-id (keyword (str (name (:id row)) "-reject"))}
          {:action :closed-slide  :cap-g 0 :reason (:reason row)      :row-id (:id row)})

        :typhoon-partial
        {:action :scaled-cap
         :cap-g (long (* (double base-cap-g) (double (:scale row))))
         :reason (:reason row)
         :row-id (:id row)})
      {:action :normal :cap-g (long base-cap-g) :reason :normal :row-id :cal-normal})))

(defn make-evaluators
  ([] (make-evaluators price-lock-table pickup-cutoff-table capacity-calendar-table))
  ([pl-tbl co-tbl cal-tbl]
   {:price-lock (partial eval-price-lock pl-tbl)
    :cutoff     (partial eval-pickup-cutoff co-tbl)
    :calendar   (partial eval-capacity-calendar cal-tbl)}))
