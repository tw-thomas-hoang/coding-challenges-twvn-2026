(ns proto.rehearse-rule-add
  "Rehearses adding two new rules across all three representations:
   1. vip-extended-lock (price-lock-window): introduces two new input fields (:tier, :grace-until)
   2. typhoon-50pct-cap (capacity-calendar): adds a new hub/date exception row"
  (:require [odoyle.rules :as o]
            [proto.plain-edn :as plain]
            [proto.data-dsl :as dsl]
            [proto.odoyle-engine :as odoyle]))

;; --- 1. Rehearsed plain-edn-tables ---
;; vip-extended-lock: 3 data lines + 4 evaluator lines = 7 lines
(def plain-pl-v2
  (update plain/price-lock-table :rows
          (fn [rows]
            (vec (concat (take 4 rows)
                         [{:id :pl-vip-grace
                           :has-lock? true :within-window? false :in-grace? true
                           :fuel-changed? true :tier :vip :expired-policy :any
                           :decision :honour :reason :vip-grace-lock}]
                         (drop 4 rows))))))

(defn plain-eval-pl-v2 [table {:keys [request-time expires-at grace-until fuel-changed? expired-policy tier]}]
  (let [has-lock? (some? expires-at)
        within-window? (and has-lock? (<= (compare request-time expires-at) 0))
        in-grace? (and has-lock? (some? grace-until) (<= (compare request-time grace-until) 0))
        m? (fn [exp act] (or (nil? exp) (= exp :any) (= exp act)))]
    (if-let [row (some (fn [r]
                         (when (and (m? (:has-lock? r) has-lock?)
                                    (m? (:within-window? r) within-window?)
                                    (m? (:in-grace? r) in-grace?)
                                    (m? (:fuel-changed? r) (boolean fuel-changed?))
                                    (m? (:tier r) tier)
                                    (m? (:expired-policy r) expired-policy))
                           r))
                       (:rows table))]
      {:decision (:decision row) :reason (:reason row) :row-id (:id row)}
      {:decision :reject :reason :no-matching-rule :row-id :none})))

;; typhoon-50pct-cap: 2 data lines + 0 evaluator lines = 2 lines
(def plain-cal-v2
  (update plain/capacity-calendar-table :rows conj
          {:id :cal-typhoon-hcm :hub "Hồ Chí Minh" :day "2025-11-13"
           :kind :typhoon-partial :scale 0.5 :reason :typhoon-50pct}))

;; --- 2. Rehearsed data-dsl-interpreter ---
;; vip-extended-lock: 7 EDN rule lines + 0 interpreter lines = 7 lines
(def dsl-pl-v2
  (update dsl/price-lock-rules :rules
          (fn [rules]
            (vec (concat (take 4 rules)
                         [{:id :pl-vip-grace
                           :when [[:not-nil? :expires-at]
                                  [:> :request-time [:ref :expires-at]]
                                  [:<= :request-time [:ref :grace-until]]
                                  [:= :fuel-changed? true]
                                  [:= :tier :vip]]
                           :then {:decision :honour :reason :vip-grace-lock}}]
                         (drop 4 rules))))))

;; typhoon-50pct-cap: 3 EDN rule lines + 0 interpreter lines = 3 lines
(def dsl-cal-v2
  (update dsl/capacity-calendar-rules :rules
          (fn [rules]
            (vec (concat (butlast rules)
                         [{:id :cal-typhoon-hcm
                           :when [[:= :hub "Hồ Chí Minh"] [:= :day "2025-11-13"]]
                           :then {:action :scaled-cap :scale-cap 0.5 :reason :typhoon-50pct}}]
                         [(last rules)])))))

;; --- 3. Rehearsed odoyle-rules ---
;; vip-extended-lock: 11 new rule lines + 6 guard-edit lines + 2 insert lines = 19 lines
(def odoyle-pl-v2-rules
  (o/ruleset
    {::pl-vip-grace
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::grace-until gu]
      [::req ::fuel-changed? fc]
      [::req ::tier tier]
      :when
      (and (some? ea) (> (compare rt ea) 0) (some? gu) (<= (compare rt gu) 0) (true? fc) (= tier :vip))
      :then
      (o/insert! ::res ::decision {:decision :honour :reason :vip-grace-lock :row-id :pl-vip-grace})]

     ::pl-expired-requote
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::grace-until gu]
      [::req ::fuel-changed? fc]
      [::req ::tier tier]
      [::req ::expired-policy ep]
      :when
      (and (some? ea) (> (compare rt ea) 0) (true? fc) (= ep :re-quote)
           (not (and (= tier :vip) (some? gu) (<= (compare rt gu) 0))))
      :then
      (o/insert! ::res ::decision {:decision :re-quote :reason :expired-fuel-changed :row-id :pl-expired-requote})]

     ::pl-expired-reject
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::grace-until gu]
      [::req ::fuel-changed? fc]
      [::req ::tier tier]
      [::req ::expired-policy ep]
      :when
      (and (some? ea) (> (compare rt ea) 0) (true? fc) (= ep :reject)
           (not (and (= tier :vip) (some? gu) (<= (compare rt gu) 0))))
      :then
      (o/insert! ::res ::decision {:decision :reject :reason :lock-expired :row-id :pl-expired-reject})]

     ::pl-result
     [:what
      [::res ::decision result]]}))

(def odoyle-pl-v2-session (odoyle/build-session odoyle-pl-v2-rules))

(defn odoyle-eval-pl-v2 [{:keys [request-time expires-at grace-until fuel-changed? expired-policy tier]}]
  (let [s (-> odoyle-pl-v2-session
              (o/insert ::req {::request-time request-time
                               ::expires-at expires-at
                               ::grace-until grace-until
                               ::fuel-changed? (boolean fuel-changed?)
                               ::expired-policy expired-policy
                               ::tier tier})
              o/fire-rules)]
    (:result (first (o/query-all s ::pl-result)))))

;; typhoon-50pct-cap: 8 new rule lines + 1 negative-guard edit in cal-normal = 9 lines
(def odoyle-cal-v2-rules
  (o/ruleset
    {::cal-typhoon-hcm
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::base-cap-g base-cap]
      :when
      (and (= hub "Hồ Chí Minh") (= day "2025-11-13"))
      :then
      (o/insert! ::res ::cal-out {:action :scaled-cap :cap-g (long (* (double base-cap) 0.5)) :reason :typhoon-50pct :row-id :cal-typhoon-hcm})]

     ::cal-normal
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::base-cap-g base-cap]
      :when
      (and (not= day "2026-02-17")
           (not (and (= hub "Đà Nẵng") (= day "2025-11-11")))
           (not (and (= hub "Hà Nội") (= day "2025-11-12")))
           (not (and (= hub "Hồ Chí Minh") (= day "2025-11-13"))))
      :then
      (o/insert! ::res ::cal-out {:action :normal :cap-g (long base-cap) :reason :normal :row-id :cal-normal})]

     ::cal-result
     [:what
      [::res ::cal-out result]]}))

(def odoyle-cal-v2-session (odoyle/build-session odoyle-cal-v2-rules))

(defn odoyle-eval-cal-v2 [{:keys [hub day base-cap-g]}]
  (let [s (-> odoyle-cal-v2-session
              (o/insert ::req {::hub hub ::day day ::base-cap-g (long base-cap-g)})
              o/fire-rules)]
    (:result (first (o/query-all s ::cal-result)))))

(defn -main [& _]
  (let [vip-in  {:request-time "2025-11-11T12:30:00" :expires-at "2025-11-11T12:00:00" :grace-until "2025-11-11T14:00:00"
                 :fuel-changed? true :expired-policy :reject :tier :vip}
        std-in  (assoc vip-in :tier :standard)
        hcm-in  {:hub "Hồ Chí Minh" :day "2025-11-13" :base-cap-g 87000000 :slip-days 0 :max-slip-days 10}
        norm-in (assoc hcm-in :day "2025-11-14")

        checks
        [["plain-edn vip-grace"       (= :vip-grace-lock (:reason (plain-eval-pl-v2 plain-pl-v2 vip-in)))]
         ["plain-edn std-reject"      (= :lock-expired   (:reason (plain-eval-pl-v2 plain-pl-v2 std-in)))]
         ["plain-edn typhoon-hcm"     (= 43500000        (:cap-g  (plain/eval-capacity-calendar plain-cal-v2 hcm-in)))]
         ["plain-edn normal-day"      (= 87000000        (:cap-g  (plain/eval-capacity-calendar plain-cal-v2 norm-in)))]

         ["data-dsl vip-grace"        (= :vip-grace-lock (:reason (dsl/eval-ruleset dsl-pl-v2 vip-in nil)))]
         ["data-dsl std-reject"       (= :lock-expired   (:reason (dsl/eval-ruleset dsl-pl-v2 std-in nil)))]
         ["data-dsl typhoon-hcm"      (= 43500000        (:cap-g  (dsl/eval-ruleset dsl-cal-v2 hcm-in nil)))]
         ["data-dsl normal-day"       (= 87000000        (:cap-g  (dsl/eval-ruleset dsl-cal-v2 norm-in nil)))]

         ["odoyle vip-grace"          (= :vip-grace-lock (:reason (odoyle-eval-pl-v2 vip-in)))]
         ["odoyle std-reject"         (= :lock-expired   (:reason (odoyle-eval-pl-v2 std-in)))]
         ["odoyle typhoon-hcm"        (= 43500000        (:cap-g  (odoyle-eval-cal-v2 hcm-in)))]
         ["odoyle normal-day"         (= 87000000        (:cap-g  (odoyle-eval-cal-v2 norm-in)))]]]
    (doseq [[label ok?] checks]
      (println (format "%-24s -> %s" label (if ok? "PASS" "FAIL"))))
    (when-not (every? second checks)
      (System/exit 1))))
