(ns scratchpads.polymorphism-and-value-objects
  "Evaluate comment forms in a Read Eval Print Loop (REPL), with dev on the classpath.
   Loading this namespace does not run the examples."
  (:require [delivery.core.domain :as domain]
            [delivery.core.pricing :as pricing]
            [delivery.core.stores :as stores]
            [delivery.core.temporal :as temporal]
            [malli.core :as m]))

(comment
  ;; The examples use synthetic values, not production rule defaults.
  ;; Value records distinguish units across function boundaries. Integer arithmetic
  ;; stays local to each calculation. The cost is wrapper objects; the 1M CLI check
  ;; decides whether the complete design stays within the challenge budget.
  (let [base (domain/money-vnd 35000)
        surcharge (domain/money-vnd 500)]
    (assert (= (domain/money-vnd 36000) (pricing/compute-total base surcharge)))
    (assert (not (m/validate domain/money-schema (domain/weight-grams 35000)))))

  ;; Go checks interface satisfaction statically, then dispatches interface calls at
  ;; runtime. A test can provide a fake struct without an explicit implementation
  ;; declaration. Clojure protocols declare a JVM-class seam; reify supplies a small
  ;; test implementation. Neither language needs an interface around pure fee math.
  ;; A production store owns mutation; the protocol does not supply synchronization,
  ;; atomic dedup-plus-allocation, persistence, or a distributed transaction.
  (let [values (atom {})
        store (reify stores/CapacityStore
                (used-weight [_ key] (get @values key domain/zero-weight))
                (record-weight! [_ key weight] (swap! values assoc key weight) weight))
        key [(domain/hub-key :vehicle/motorbike "synthetic-hub")
             (temporal/parse-date "2026-03-15")]]
    (assert (= domain/zero-weight (stores/used-weight store key)))
    (stores/record-weight! store key (domain/weight-grams 1500))
    (assert (= (domain/weight-grams 1500) (stores/used-weight store key))))

  ;; Multimethods dispatch on values, not just the first argument's JVM class.
  ;; choose-vehicle uses an effective-dated rule era. A new era needs an explicit
  ;; dispatch decision and method; it does not appear automatically from a defmethod.
  ;; Go usually expresses the same choice with a switch or a strategy selected by
  ;; date. Test Driven Development (TDD) can hold either language's date boundary.
  ;; Clojure adds REPL-time
  ;; replacement and extension, at the cost of runtime rather than static checking.
  (let [rules {:fees {:lanes {:lane/local {:vehicle :vehicle/truck}}}
               :roads {:motorbike_max_km (domain/distance-km 35)}}]
    (assert (= :vehicle/truck (pricing/choose-vehicle rules :lane/local nil false)))
    (assert (= :vehicle/motorbike
               (pricing/choose-vehicle rules :lane/local (domain/distance-km 35) true)))
    (assert (= :vehicle/truck
               (pricing/choose-vehicle rules :lane/local (domain/distance-km 36) true))))

  ;; Native :pre/:post assertions catch programmer mistakes at runtime. Malli `m/=>`
  ;; schemas describe function boundaries and become runtime checks when the test
  ;; runner instruments them. Production does not install those wrappers. Startup
  ;; data schemas are a separate boundary check; invalid order measurements remain
  ;; parsed failure values so BAD_WEIGHT cannot jump ahead of NO_PRICE_BOARD.
  ;;
  ;; For a ten-minute rule change, the pricing stage vector shows rejection order.
  ;; Its railway reducer stops on :result/rejected without throwing. Slingshot-style
  ;; throw+/try+ would move ordinary business decisions into exception handlers.
  ;; Returned values keep both the result and the next stage visible in the REPL.
  ;; Unexpected startup failures still throw ex-info; contracts catch broken code.
  ;; No exception library or generic success wrapper is needed.
  )
