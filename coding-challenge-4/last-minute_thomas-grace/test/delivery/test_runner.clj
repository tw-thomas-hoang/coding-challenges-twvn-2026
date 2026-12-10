(ns delivery.test-runner
  (:require [clojure.test :as t]
            [delivery.core-contracts-test]
            [delivery.date-library-test]
            [delivery.normalize-and-input-test]
            [delivery.pricing-and-rounding-test]
            [delivery.properties-test]
            [delivery.temporal-and-compat-test]
            [delivery.worked-examples-and-demo-test]
            [malli.instrument :as mi]))

(defn -main [& _]
  (let [summary (try
                  (mi/instrument!)
                  (t/run-tests
                   'delivery.core-contracts-test
                   'delivery.date-library-test
                   'delivery.normalize-and-input-test
                   'delivery.pricing-and-rounding-test
                   'delivery.temporal-and-compat-test
                   'delivery.properties-test
                   'delivery.worked-examples-and-demo-test)
                  (finally
                    (mi/unstrument!)
                    (shutdown-agents)))]
    (when (pos? (+ (:fail summary) (:error summary)))
      (System/exit 1))))
