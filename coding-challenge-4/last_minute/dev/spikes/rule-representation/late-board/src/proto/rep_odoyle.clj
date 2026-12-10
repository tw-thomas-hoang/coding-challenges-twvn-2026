(ns proto.rep-odoyle
  "Representation 3: library candidate net.sekao/odoyle-rules 1.3.1.
   Forward-chaining Rete ruleset verified on Clojure 1.12.7."
  (:require [odoyle.rules :as o]))

(set! *warn-on-reflection* true)

(def base-ruleset
  (o/ruleset
    {::outside-window
     [:what
      [id ::in-window? false]
      [id ::delta-vnd delta]
      :then
      (o/insert! id ::decision {:rule-id :outside-window :action :no-change :delta-vnd delta})]

     ::honour-policy
     [:what
      [id ::in-window? true]
      [id ::policy :honour]
      [id ::delta-vnd delta]
      :then
      (o/insert! id ::decision {:rule-id :honour-policy :action :honour-as-quoted :delta-vnd delta})]

     ::re-quote-rounding
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (zero? (long delta))
      :then
      (o/insert! id ::decision {:rule-id :re-quote-rounding :action :absorb-rounding :delta-vnd delta})]

     ::re-quote-debit
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (pos? (long delta))
      :then
      (o/insert! id ::decision {:rule-id :re-quote-debit :action :debit-note :delta-vnd delta})]

     ::re-quote-credit
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (neg? (long delta))
      :then
      (o/insert! id ::decision {:rule-id :re-quote-credit :action :credit-note :delta-vnd delta})]

     ::decisions
     [:what
      [id ::decision decision]]}))

;; Rehearsed rule addition: small-delta-waiver (0 < |delta| <= 2000).
;; Note: because Rete rules are unordered (no implicit first-match priority),
;; adding small-delta-waiver ALSO requires narrowing :when on debit and credit
;; so two rules do not both fire and overwrite ::decision!
(def extended-ruleset
  (o/ruleset
    {::outside-window
     [:what
      [id ::in-window? false]
      [id ::delta-vnd delta]
      :then
      (o/insert! id ::decision {:rule-id :outside-window :action :no-change :delta-vnd delta})]

     ::honour-policy
     [:what
      [id ::in-window? true]
      [id ::policy :honour]
      [id ::delta-vnd delta]
      :then
      (o/insert! id ::decision {:rule-id :honour-policy :action :honour-as-quoted :delta-vnd delta})]

     ::re-quote-rounding
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (zero? (long delta))
      :then
      (o/insert! id ::decision {:rule-id :re-quote-rounding :action :absorb-rounding :delta-vnd delta})]

     ::small-delta-waiver
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (and (not (zero? (long delta))) (<= (Math/abs (long delta)) 2000))
      :then
      (o/insert! id ::decision {:rule-id :small-delta-waiver :action :waive-small-delta :delta-vnd delta})]

     ::re-quote-debit
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (> (long delta) 2000)
      :then
      (o/insert! id ::decision {:rule-id :re-quote-debit :action :debit-note :delta-vnd delta})]

     ::re-quote-credit
     [:what
      [id ::in-window? true]
      [id ::policy :re-quote]
      [id ::delta-vnd delta]
      :when (< (long delta) -2000)
      :then
      (o/insert! id ::decision {:rule-id :re-quote-credit :action :credit-note :delta-vnd delta})]

     ::decisions
     [:what
      [id ::decision decision]]}))

(defn make-session [ruleset]
  (reduce o/add-rule (o/->session) ruleset))

(def base-session (make-session base-ruleset))
(def extended-session (make-session extended-ruleset))

(defn decide
  "Evaluates a single fact by inserting into a clean compiled session and firing rules."
  ([fact] (decide base-session fact))
  ([session fact]
   (let [id (or (:order-id fact) :order)
         s (-> session
               (o/insert id {::in-window? (boolean (:in-window? fact))
                             ::policy (:policy fact)
                             ::delta-vnd (long (:delta-vnd fact))})
               o/fire-rules)
         res (o/query-all s ::decisions)]
     (if-let [entry (first res)]
       (:decision entry)
       (throw (ex-info "No O'Doyle rule fired for fact" {:fact fact}))))))

(defn decide-batch
  "Evaluates a batch of facts in a single session (amortizing session creation)
   to measure O'Doyle's best-case batch throughput."
  ([facts] (decide-batch base-session facts))
  ([session facts]
   (let [s (reduce (fn [acc fact]
                     (o/insert acc (:order-id fact)
                               {::in-window? (boolean (:in-window? fact))
                                ::policy (:policy fact)
                                ::delta-vnd (long (:delta-vnd fact))}))
                   session
                   facts)
         fired (o/fire-rules s)]
     (mapv :decision (o/query-all fired ::decisions)))))
