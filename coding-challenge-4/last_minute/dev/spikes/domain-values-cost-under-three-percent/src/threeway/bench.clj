(ns threeway.bench
  (:require [clojure.java.io :as io]
            [criterium.core :as crit]
            [malli.instrument :as mi]
            [threeway.common :as c]
            [threeway.malli-maps :as mm]
            [threeway.plain-maps :as pm]
            [threeway.unit-records :as ur]))

(set! *warn-on-reflection* true)

(defn- bench-ns [label f]
  (let [res (crit/quick-benchmark (f) {})
        mean-ns (* 1e9 (first (:mean res)))
        lo-ns (* 1e9 (first (:lower-q res)))
        hi-ns (* 1e9 (first (:upper-q res)))]
    (printf "  %-42s mean=%7.1f ns  (IQR %6.1f - %6.1f ns)\n" label mean-ns lo-ns hi-ns)
    (flush)
    {:label label :mean-ns mean-ns :lo-ns lo-ns :hi-ns hi-ns}))

(defn- time-ms [f]
  (let [t0 (System/nanoTime)
        res (f)
        ms (/ (- (System/nanoTime) t0) 1e6)]
    (assoc res :ms ms)))

(defn -main [& [data-dir file-100k file-1m]]
  (let [raw-rules (c/load-raw-rules data-dir)
        pm-rules raw-rules
        mm-rules (mm/adapt-rules raw-rules)
        ur-rules (ur/adapt-rules raw-rules)
        lines-100k (with-open [r (io/reader file-100k :encoding "UTF-8")] (vec (line-seq r)))
        lines-1m (with-open [r (io/reader file-1m :encoding "UTF-8")] (vec (line-seq r)))
        sample-raw (c/read-json-line (first lines-100k))
        pm-fees (:fees pm-rules)
        mm-fees (:fees mm-rules)
        ur-fees (:fees ur-rules)
        pm-fb (first (:boards (:fuel-boards pm-rules)))
        mm-fb (first (:boards (:fuel-boards mm-rules)))
        ur-fb (first (:boards (:fuel-boards ur-rules)))]

    (println "=== 1. VERIFY BYTE-IDENTICAL SHA-256 ON 100K ===")
    (let [r-pm (pm/run-stream! pm-rules lines-100k)
          r-mm (mm/run-stream! mm-rules lines-100k)
          r-ur (ur/run-stream! ur-rules lines-100k false)
          r-urv (ur/run-stream! ur-rules lines-100k true)]
      (printf "  plain-maps          : bytes=%d sha=%s\n" (:bytes r-pm) (:sha r-pm))
      (printf "  malli-ns-maps       : bytes=%d sha=%s\n" (:bytes r-mm) (:sha r-mm))
      (printf "  unit-records        : bytes=%d sha=%s\n" (:bytes r-ur) (:sha r-ur))
      (printf "  unit-records-vec-key: bytes=%d sha=%s\n" (:bytes r-urv) (:sha r-urv))
      (assert (= (:sha r-pm) (:sha r-mm) (:sha r-ur) (:sha r-urv)) "100K SHA MISMATCH!"))

    (println "\n=== 2. CRITERIUM HOT FUNCTIONS (UNINSTRUMENTED CLI MODE) ===")
    (bench-ns "plain-maps / volumetric-weight-g" #(pm/volumetric-weight-g 30 20 20))
    (bench-ns "malli-maps / volumetric-weight-g" #(mm/volumetric-weight-g {:parcel/length-cm 30 :parcel/width-cm 20 :parcel/height-cm 20}))
    (bench-ns "unit-records / volumetric-weight-g" #(ur/volumetric-weight-g {:length 30 :width 20 :height 20}))

    (let [ur-w (ur/weight-grams 1500) ur-v (ur/weight-grams 2400)]
      (bench-ns "plain-maps / chargeable-weight-g" #(pm/chargeable-weight-g 1500 2400))
      (bench-ns "malli-maps / chargeable-weight-g" #(mm/chargeable-weight-g {:parcel/weight-g 1500} {:parcel/volumetric-g 2400}))
      (bench-ns "unit-records / chargeable-weight-g" #(ur/chargeable-weight-g ur-w ur-v)))

    (let [ur-cg (ur/weight-grams 2200)]
      (bench-ns "plain-maps / compute-base-fee" #(pm/compute-base-fee pm-fees "SAME_REGION" 2200))
      (bench-ns "malli-maps / compute-base-fee" #(mm/compute-base-fee mm-fees :lane/same-region {:parcel/chargeable-g 2200}))
      (bench-ns "unit-records / compute-base-fee" #(ur/compute-base-fee ur-fees :lane/same-region ur-cg)))

    (let [ur-base (ur/money-vnd 35000)]
      (bench-ns "plain-maps / compute-fuel-surcharge" #(pm/compute-fuel-surcharge pm-fees pm-fb "truck" 35000))
      (bench-ns "malli-maps / compute-fuel-surcharge" #(mm/compute-fuel-surcharge mm-fees mm-fb :vehicle/truck {:quote/base-vnd 35000}))
      (bench-ns "unit-records / compute-fuel-surcharge" #(ur/compute-fuel-surcharge ur-fees ur-fb :vehicle/truck ur-base)))

    (let [ur-base (ur/money-vnd 35000) ur-sur (ur/money-vnd 1050)]
      (bench-ns "plain-maps / compute-total" #(pm/compute-total 35000 1050))
      (bench-ns "malli-maps / compute-total" #(mm/compute-total {:quote/base-vnd 35000} {:quote/surcharge-vnd 1050}))
      (bench-ns "unit-records / compute-total" #(ur/compute-total ur-base ur-sur)))

    (bench-ns "plain-maps / evaluate-order (1 order)" #(pm/evaluate-order pm-rules sample-raw))
    (bench-ns "malli-maps / evaluate-order (1 order)" #(mm/evaluate-order mm-rules sample-raw))
    (bench-ns "unit-records / evaluate-order (1 order)" #(ur/evaluate-order ur-rules sample-raw))

    (println "\n=== 3. MALLI RUNTIME INSTRUMENTATION COST ON 100K ===")
    (let [off-ms (:ms (time-ms #(mm/run-stream! mm-rules lines-100k)))]
      (mi/instrument! {:filters [(mi/-filter-ns 'threeway.malli-maps)]})
      (let [on-ms (:ms (time-ms #(mm/run-stream! mm-rules lines-100k)))
            tot-on (bench-ns "malli-maps (INSTRUMENTED) / compute-total"
                             #(mm/compute-total {:quote/base-vnd 35000} {:quote/surcharge-vnd 1050}))]
        (mi/unstrument!)
        (printf "  100k malli-maps uninstrumented=%.1f ms | instrumented=%.1f ms (%.2fx slower)\n"
                off-ms on-ms (/ on-ms off-ms))
        (flush)))

    (println "\n=== 4. 3 INTERLEAVED 1M RUNS (IN-MEMORY LINES, SAME JVM WARMED) ===")
    ;; Warmup 100k once more
    (pm/run-stream! pm-rules lines-100k)
    (mm/run-stream! mm-rules lines-100k)
    (ur/run-stream! ur-rules lines-100k false)
    (ur/run-stream! ur-rules lines-100k true)
    (let [expected-sha "9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012"
          trials (vec
                  (for [i (range 3)]
                    (let [t-pm (time-ms #(pm/run-stream! pm-rules lines-1m))
                          t-mm (time-ms #(mm/run-stream! mm-rules lines-1m))
                          t-ur (time-ms #(ur/run-stream! ur-rules lines-1m false))
                          t-urv (time-ms #(ur/run-stream! ur-rules lines-1m true))]
                      (assert (= expected-sha (:sha t-pm) (:sha t-mm) (:sha t-ur) (:sha t-urv)) "1M SHA MISMATCH!")
                      (printf "  round %d: plain=%.1f ms | malli-maps=%.1f ms | unit-records=%.1f ms | unit-records-vec-key=%.1f ms [SHA OK]\n"
                              (inc i) (:ms t-pm) (:ms t-mm) (:ms t-ur) (:ms t-urv))
                      (flush)
                      {:pm (:ms t-pm) :mm (:ms t-mm) :ur (:ms t-ur) :urv (:ms t-urv)})))]
      (doseq [[lbl k] [["plain-maps" :pm]
                       ["malli-namespaced-maps" :mm]
                       ["unit-records (HubKey record key)" :ur]
                       ["unit-records (vector HashMap key)" :urv]]]
        (let [xs (sort (map k trials))]
          (printf "  %-36s median=%7.1f ms  range=[%6.1f, %6.1f] ms\n"
                  lbl (nth xs 1) (first xs) (last xs)))))))
