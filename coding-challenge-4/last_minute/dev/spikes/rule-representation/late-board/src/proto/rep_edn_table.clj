(ns proto.rep-edn-table
  "Representation 1: plain-edn-tables.
   Plain pure Clojure functions over a flat EDN decision table (first-match semantics).")

(set! *warn-on-reflection* true)

(def base-decision-table
  "Flat EDN decision table evaluated top-to-bottom; first matching row wins.
   :any matches any value; :delta supports :any, :zero, :pos, :neg, or [:abs-le N]."
  [{:id :outside-window
    :in-window? false
    :policy :any
    :delta :any
    :action :no-change}
   {:id :honour-policy
    :in-window? true
    :policy :honour
    :delta :any
    :action :honour-as-quoted}
   {:id :re-quote-rounding
    :in-window? true
    :policy :re-quote
    :delta :zero
    :action :absorb-rounding}
   {:id :re-quote-debit
    :in-window? true
    :policy :re-quote
    :delta :pos
    :action :debit-note}
   {:id :re-quote-credit
    :in-window? true
    :policy :re-quote
    :delta :neg
    :action :credit-note}])

;; Rehearsed rule addition (+5 lines): small-delta-waiver absorbing 0 < |delta| <= 2000 VND
(def extended-decision-table
  [{:id :outside-window
    :in-window? false
    :policy :any
    :delta :any
    :action :no-change}
   {:id :honour-policy
    :in-window? true
    :policy :honour
    :delta :any
    :action :honour-as-quoted}
   {:id :re-quote-rounding
    :in-window? true
    :policy :re-quote
    :delta :zero
    :action :absorb-rounding}
   {:id :small-delta-waiver
    :in-window? true
    :policy :re-quote
    :delta [:abs-le 2000]
    :action :waive-small-delta}
   {:id :re-quote-debit
    :in-window? true
    :policy :re-quote
    :delta :pos
    :action :debit-note}
   {:id :re-quote-credit
    :in-window? true
    :policy :re-quote
    :delta :neg
    :action :credit-note}])

(defn- match-delta? [spec ^long delta-vnd]
  (cond
    (= spec :any) true
    (= spec :zero) (zero? delta-vnd)
    (= spec :pos) (pos? delta-vnd)
    (= spec :neg) (neg? delta-vnd)
    (and (vector? spec) (= :abs-le (first spec)))
    (and (not (zero? delta-vnd)) (<= (Math/abs delta-vnd) (long (second spec))))
    :else false))

(defn- row-matches? [row fact]
  (and (or (= :any (:in-window? row)) (= (:in-window? row) (:in-window? fact)))
       (or (= :any (:policy row)) (= (:policy row) (:policy fact)))
       (match-delta? (:delta row) (long (:delta-vnd fact)))))

(defn decide
  "Evaluates fact against the EDN decision table. Returns {:rule-id :action :delta-vnd}."
  ([fact] (decide base-decision-table fact))
  ([table fact]
   (loop [i 0
          n (count table)]
     (if (< i n)
       (let [row (nth table i)]
         (if (row-matches? row fact)
           {:rule-id (:id row)
            :action (:action row)
            :delta-vnd (long (:delta-vnd fact))}
           (recur (inc i) n)))
       (throw (ex-info "No decision table row matched fact" {:fact fact}))))))
