(ns proto.odoyle-engine
  "Representation 3: odoyle-rules (net.sekao/odoyle-rules 1.3.1).
   Rete forward-chaining rule engine over EAV facts."
  (:require [odoyle.rules :as o]))

;; --- Price-Lock Ruleset ---

(def price-lock-rules
  (o/ruleset
    {::pl-no-lock
     [:what
      [::req ::expires-at expires-at]
      :when
      (nil? expires-at)
      :then
      (o/insert! ::res ::decision {:decision :re-quote :reason :no-lock :row-id :pl-no-lock})]

     ::pl-active-unchanged
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::fuel-changed? fc]
      :when
      (and (some? ea) (<= (compare rt ea) 0) (false? fc))
      :then
      (o/insert! ::res ::decision {:decision :honour :reason :lock-active :row-id :pl-active-unchanged})]

     ::pl-active-fuel-changed
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::fuel-changed? fc]
      :when
      (and (some? ea) (<= (compare rt ea) 0) (true? fc))
      :then
      (o/insert! ::res ::decision {:decision :honour :reason :lock-protected :row-id :pl-active-fuel-changed})]

     ::pl-expired-unchanged
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::fuel-changed? fc]
      :when
      (and (some? ea) (> (compare rt ea) 0) (false? fc))
      :then
      (o/insert! ::res ::decision {:decision :honour :reason :price-unchanged :row-id :pl-expired-unchanged})]

     ::pl-expired-requote
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::fuel-changed? fc]
      [::req ::expired-policy ep]
      :when
      (and (some? ea) (> (compare rt ea) 0) (true? fc) (= ep :re-quote))
      :then
      (o/insert! ::res ::decision {:decision :re-quote :reason :expired-fuel-changed :row-id :pl-expired-requote})]

     ::pl-expired-reject
     [:what
      [::req ::request-time rt]
      [::req ::expires-at ea]
      [::req ::fuel-changed? fc]
      [::req ::expired-policy ep]
      :when
      (and (some? ea) (> (compare rt ea) 0) (true? fc) (= ep :reject))
      :then
      (o/insert! ::res ::decision {:decision :reject :reason :lock-expired :row-id :pl-expired-reject})]

     ::pl-result
     [:what
      [::res ::decision result]]}))

;; --- Pickup-Cutoff Ruleset ---

(def pickup-cutoff-rules
  (o/ruleset
    {::co-hcm-motorbike
     [:what
      [::req ::hub hub]
      [::req ::vehicle v]
      [::req ::request-time rt]
      :when
      (and (= hub "Hồ Chí Minh") (= v :motorbike))
      :then
      (o/insert! ::res ::cutoff-out
                 {:decision (if (<= (compare rt "17:00") 0) :same-day :next-day)
                  :cutoff "17:00"
                  :row-id :co-hcm-motorbike})]

     ::co-hcm-truck
     [:what
      [::req ::hub hub]
      [::req ::vehicle v]
      [::req ::request-time rt]
      :when
      (and (= hub "Hồ Chí Minh") (= v :truck))
      :then
      (o/insert! ::res ::cutoff-out
                 {:decision (if (<= (compare rt "15:00") 0) :same-day :next-day)
                  :cutoff "15:00"
                  :row-id :co-hcm-truck})]

     ::co-hn-motorbike
     [:what
      [::req ::hub hub]
      [::req ::vehicle v]
      [::req ::request-time rt]
      :when
      (and (= hub "Hà Nội") (= v :motorbike))
      :then
      (o/insert! ::res ::cutoff-out
                 {:decision (if (<= (compare rt "16:30") 0) :same-day :next-day)
                  :cutoff "16:30"
                  :row-id :co-hn-motorbike})]

     ::co-default-truck
     [:what
      [::req ::hub hub]
      [::req ::vehicle v]
      [::req ::request-time rt]
      :when
      (and (not= hub "Hồ Chí Minh") (= v :truck))
      :then
      (o/insert! ::res ::cutoff-out
                 {:decision (if (<= (compare rt "15:30") 0) :same-day :next-day)
                  :cutoff "15:30"
                  :row-id :co-default-truck})]

     ::co-default-moto
     [:what
      [::req ::hub hub]
      [::req ::vehicle v]
      [::req ::request-time rt]
      :when
      (and (not= hub "Hồ Chí Minh") (not= hub "Hà Nội") (= v :motorbike))
      :then
      (o/insert! ::res ::cutoff-out
                 {:decision (if (<= (compare rt "17:00") 0) :same-day :next-day)
                  :cutoff "17:00"
                  :row-id :co-default-moto})]

     ::co-result
     [:what
      [::res ::cutoff-out result]]}))

;; --- Capacity-Calendar Ruleset ---

(def capacity-calendar-rules
  (o/ruleset
    {::cal-tet-closed-reject
     [:what
      [::req ::day day]
      [::req ::slip-days slip]
      [::req ::max-slip-days max-slip]
      :when
      (and (= day "2026-02-17") (>= (long slip) (long max-slip)))
      :then
      (o/insert! ::res ::cal-out {:action :closed-reject :cap-g 0 :reason :max-slip-exceeded :row-id :cal-tet-closed-reject})]

     ::cal-tet-closed
     [:what
      [::req ::day day]
      [::req ::slip-days slip]
      [::req ::max-slip-days max-slip]
      :when
      (and (= day "2026-02-17") (< (long slip) (long max-slip)))
      :then
      (o/insert! ::res ::cal-out {:action :closed-slide :cap-g 0 :reason :tet-holiday :row-id :cal-tet-closed})]

     ::cal-typhoon-dn
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::base-cap-g base-cap]
      :when
      (and (= hub "Đà Nẵng") (= day "2025-11-11"))
      :then
      (o/insert! ::res ::cal-out {:action :scaled-cap :cap-g (long (* (double base-cap) 0.5)) :reason :typhoon-partial :row-id :cal-typhoon-dn})]

     ::cal-hn-closed-reject
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::slip-days slip]
      [::req ::max-slip-days max-slip]
      :when
      (and (= hub "Hà Nội") (= day "2025-11-12") (>= (long slip) (long max-slip)))
      :then
      (o/insert! ::res ::cal-out {:action :closed-reject :cap-g 0 :reason :max-slip-exceeded :row-id :cal-hn-closed-reject})]

     ::cal-hn-closed
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::slip-days slip]
      [::req ::max-slip-days max-slip]
      :when
      (and (= hub "Hà Nội") (= day "2025-11-12") (< (long slip) (long max-slip)))
      :then
      (o/insert! ::res ::cal-out {:action :closed-slide :cap-g 0 :reason :hub-closed :row-id :cal-hn-closed})]

     ::cal-normal
     [:what
      [::req ::hub hub]
      [::req ::day day]
      [::req ::base-cap-g base-cap]
      :when
      (and (not= day "2026-02-17")
           (not (and (= hub "Đà Nẵng") (= day "2025-11-11")))
           (not (and (= hub "Hà Nội") (= day "2025-11-12"))))
      :then
      (o/insert! ::res ::cal-out {:action :normal :cap-g (long base-cap) :reason :normal :row-id :cal-normal})]

     ::cal-result
     [:what
      [::res ::cal-out result]]}))

;; --- Pre-compiled Base Sessions ---

(defn build-session [rules]
  (reduce o/add-rule (o/->session) rules))

(def base-pl-session (build-session price-lock-rules))
(def base-co-session (build-session pickup-cutoff-rules))
(def base-cal-session (build-session capacity-calendar-rules))

;; --- Pure Evaluators ---

(defn eval-price-lock
  [session enabled? {:keys [request-time expires-at fuel-changed? expired-policy]}]
  (if-not enabled?
    {:decision :re-quote :reason :policy-disabled :row-id :disabled}
    (let [s (-> session
                (o/insert ::req {::request-time request-time
                                 ::expires-at expires-at
                                 ::fuel-changed? (boolean fuel-changed?)
                                 ::expired-policy expired-policy})
                o/fire-rules)]
      (or (:result (first (o/query-all s ::pl-result)))
          {:decision :reject :reason :no-matching-rule :row-id :none}))))

(defn eval-pickup-cutoff
  [session enabled? {:keys [hub vehicle request-time]}]
  (if-not enabled?
    {:decision :same-day :cutoff nil :row-id :disabled}
    (let [s (-> session
                (o/insert ::req {::hub hub
                                 ::vehicle vehicle
                                 ::request-time request-time})
                o/fire-rules)]
      (:result (first (o/query-all s ::co-result))))))

(defn eval-capacity-calendar
  [session enabled? {:keys [hub day base-cap-g slip-days max-slip-days]}]
  (if-not enabled?
    {:action :normal :cap-g (long base-cap-g) :reason :normal :row-id :disabled}
    (let [s (-> session
                (o/insert ::req {::hub hub
                                 ::day day
                                 ::base-cap-g (long base-cap-g)
                                 ::slip-days (long slip-days)
                                 ::max-slip-days (long max-slip-days)})
                o/fire-rules)]
      (:result (first (o/query-all s ::cal-result))))))

(defn make-evaluators
  ([] (make-evaluators true true true))
  ([pl-on? co-on? cal-on?]
   {:price-lock (partial eval-price-lock base-pl-session pl-on?)
    :cutoff     (partial eval-pickup-cutoff base-co-session co-on?)
    :calendar   (partial eval-capacity-calendar base-cal-session cal-on?)}))
