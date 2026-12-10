(ns threeway.live-change
  "Times a realistic 10-minute live rule change (date-effective fuel surcharge cap
   15% -> 9% from 2025-10-01) and tests an accidental 'VND added to grams' mistake
   under all three ADR 0002 options."
  (:require [malli.instrument :as mi]
            [threeway.common :as c]
            [threeway.malli-maps :as mm]
            [threeway.plain-maps :as pm]
            [threeway.unit-records :as ur])
  (:import [java.time LocalDate]))

(defn ms-since [t0] (/ (- (System/nanoTime) t0) 1e6))

(defn- try-catch-msg [f]
  (try
    {:result (f) :caught? false}
    (catch Throwable t
      {:caught? true :ex (.getSimpleName (class t)) :msg (.getMessage t)})))

(defn -main [& [data-dir]]
  (let [raw-rules (c/load-raw-rules data-dir)
        hi-board-raw {:effective_from (LocalDate/parse "2025-10-01") :petrol 26000 :diesel 25000}
        pm-rules (update-in raw-rules [:fuel-boards]
                            #(c/make-board-index (conj (:boards %) hi-board-raw)))
        mm-rules (mm/adapt-rules pm-rules)
        ur-rules (ur/adapt-rules pm-rules)
        cap-date (LocalDate/parse "2025-10-01")
        test-order {:order_id "live-cap-1" :created_at "2025-10-05" :weight_g 1000
                    :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
                    :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}
        pre-order {:order_id "live-cap-pre" :created_at "2025-09-15" :weight_g 1000
                   :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
                   :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}]

    (println "=== LIVE RULE CHANGE TRIAL: DATE-EFFECTIVE SURCHARGE CAP (15% -> 9% FROM 2025-10-01) ===")

    ;; 1. plain-maps: red -> edit cap fn -> green
    (let [t0 (System/nanoTime)
          q-red (pm/evaluate-order pm-rules test-order)
          red-surcharge (:surcharge q-red) ;; 15% of 15000 = 2250 (fails expecting 1350)
          _ (assert (= 2250 red-surcharge))
          t-red (ms-since t0)
          t1 (System/nanoTime)
          ;; Live edit: 1 function + 1 caller site (pass order date or cap override in rules)
          pm-rules' (assoc-in pm-rules [:fees :cap_percent] 9)
          q-green (pm/evaluate-order pm-rules' test-order)
          _ (assert (= 1350 (:surcharge q-green)))
          t-green (ms-since t1)]
      (printf "  plain-maps   : red-surcharge=%d (%.2f ms) -> green-surcharge=%d (%.2f ms)\n"
              red-surcharge t-red (:surcharge q-green) t-green))

    ;; 2. malli-namespaced-maps: red -> edit cap -> green (with Malli test instrumentation ON)
    (mi/instrument! {:filters [(mi/-filter-ns 'threeway.malli-maps)]})
    (let [t0 (System/nanoTime)
          q-red (mm/evaluate-order mm-rules test-order)
          red-surcharge (:quote/surcharge-vnd q-red)
          _ (assert (= 2250 red-surcharge))
          t-red (ms-since t0)
          t1 (System/nanoTime)
          mm-rules' (assoc-in mm-rules [:fees :cap_percent] 9)
          q-green (mm/evaluate-order mm-rules' test-order)
          _ (assert (= 1350 (:quote/surcharge-vnd q-green)))
          t-green (ms-since t1)]
      (printf "  malli-ns-maps: red-surcharge=%d (%.2f ms) -> green-surcharge=%d (%.2f ms) [instrumented]\n"
              red-surcharge t-red (:quote/surcharge-vnd q-green) t-green))
    (mi/unstrument!)

    ;; 3. unit-records: red -> edit cap -> green (with Malli test instrumentation ON)
    (mi/instrument! {:filters [(mi/-filter-ns 'threeway.unit-records)]})
    (let [t0 (System/nanoTime)
          q-red (ur/evaluate-order ur-rules test-order)
          red-surcharge (:vnd (:surcharge q-red))
          _ (assert (= 2250 red-surcharge))
          t-red (ms-since t0)
          t1 (System/nanoTime)
          ur-rules' (assoc-in ur-rules [:fees :cap_percent] 9)
          q-green (ur/evaluate-order ur-rules' test-order)
          _ (assert (= 1350 (:vnd (:surcharge q-green))))
          t-green (ms-since t1)]
      (printf "  unit-records : red-surcharge=%d (%.2f ms) -> green-surcharge=%d (%.2f ms) [instrumented]\n"
              red-surcharge t-red (:vnd (:surcharge q-green)) t-green))
    (mi/unstrument!)

    (println "\n=== ACCIDENTAL MISTAKE PROBE: 'VND ADDED TO GRAMS' (compute-total base-vnd weight-g) ===")
    ;; A. Uninstrumented (CLI / production mode)
    (println "  [CLI / uninstrumented mode]")
    (println "    plain-maps   :" (try-catch-msg #(pm/compute-total 35000 1500)))
    (println "    malli-ns-maps:" (try-catch-msg #(mm/compute-total {:quote/base-vnd 35000} {:parcel/chargeable-g 1500})))
    (println "    unit-records :" (try-catch-msg #(ur/compute-total (ur/money-vnd 35000) (ur/weight-grams 1500))))

    ;; B. Instrumented (test runner mode)
    (mi/instrument! {:filters [(mi/-filter-ns 'threeway.malli-maps 'threeway.unit-records)]})
    (println "  [Test runner / Malli instrumented mode]")
    (println "    plain-maps   :" (try-catch-msg #(pm/compute-total 35000 1500)))
    (println "    malli-ns-maps:" (try-catch-msg #(mm/compute-total {:quote/base-vnd 35000} {:parcel/chargeable-g 1500})))
    (println "    unit-records :" (try-catch-msg #(ur/compute-total (ur/money-vnd 35000) (ur/weight-grams 1500))))
    (mi/unstrument!)))
