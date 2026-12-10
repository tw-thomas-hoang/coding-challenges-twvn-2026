(ns proto.rep-dsl-interp
  "Representation 2: data-dsl-interpreter.
   EDN condition/action rules evaluated by a small pure recursive interpreter.")

(set! *warn-on-reflection* true)

(def base-rules
  [{:id :outside-window
    :when [:= :in-window? false]
    :then {:action :no-change}}
   {:id :honour-policy
    :when [:and [:= :in-window? true] [:= :policy :honour]]
    :then {:action :honour-as-quoted}}
   {:id :re-quote-rounding
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:= :delta-vnd 0]]
    :then {:action :absorb-rounding}}
   {:id :re-quote-debit
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:> :delta-vnd 0]]
    :then {:action :debit-note}}
   {:id :re-quote-credit
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:< :delta-vnd 0]]
    :then {:action :credit-note}}])

;; Rehearsed rule addition (+4 lines, zero interpreter code changes):
(def extended-rules
  [{:id :outside-window
    :when [:= :in-window? false]
    :then {:action :no-change}}
   {:id :honour-policy
    :when [:and [:= :in-window? true] [:= :policy :honour]]
    :then {:action :honour-as-quoted}}
   {:id :re-quote-rounding
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:= :delta-vnd 0]]
    :then {:action :absorb-rounding}}
   {:id :small-delta-waiver
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:!= :delta-vnd 0] [:<= [:abs :delta-vnd] 2000]]
    :then {:action :waive-small-delta}}
   {:id :re-quote-debit
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:> :delta-vnd 0]]
    :then {:action :debit-note}}
   {:id :re-quote-credit
    :when [:and [:= :in-window? true] [:= :policy :re-quote] [:< :delta-vnd 0]]
    :then {:action :credit-note}}])

(defn- eval-val [expr fact]
  (cond
    (keyword? expr) (get fact expr expr)
    (vector? expr) (let [[op a] expr]
                     (case op
                       :abs (Math/abs (long (eval-val a fact)))
                       (throw (ex-info "Unknown value op" {:op op :expr expr}))))
    :else expr))

(defn eval-pred
  "Pure recursive interpreter over EDN boolean expressions."
  [expr fact]
  (let [[op & args] expr]
    (case op
      :and (every? #(eval-pred % fact) args)
      :or  (boolean (some #(eval-pred % fact) args))
      :not (not (eval-pred (first args) fact))
      :=   (= (eval-val (first args) fact) (eval-val (second args) fact))
      :!=  (not= (eval-val (first args) fact) (eval-val (second args) fact))
      :>   (> (long (eval-val (first args) fact)) (long (eval-val (second args) fact)))
      :<   (< (long (eval-val (first args) fact)) (long (eval-val (second args) fact)))
      :>=  (>= (long (eval-val (first args) fact)) (long (eval-val (second args) fact)))
      :<=  (<= (long (eval-val (first args) fact)) (long (eval-val (second args) fact)))
      (throw (ex-info "Unknown predicate op" {:op op :expr expr})))))

(defn decide
  "Evaluates fact against EDN condition/action rules. First match wins."
  ([fact] (decide base-rules fact))
  ([rules fact]
   (loop [i 0
          n (count rules)]
     (if (< i n)
       (let [rule (nth rules i)]
         (if (eval-pred (:when rule) fact)
           {:rule-id (:id rule)
            :action (get-in rule [:then :action])
            :delta-vnd (long (:delta-vnd fact))}
           (recur (inc i) n)))
       (throw (ex-info "No DSL rule matched fact" {:fact fact}))))))
