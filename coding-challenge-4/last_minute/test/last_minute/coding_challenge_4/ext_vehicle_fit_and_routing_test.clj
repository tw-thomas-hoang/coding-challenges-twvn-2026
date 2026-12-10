(ns last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test
  "Tests for the pure Clojure routing extension slices: dated vehicle-fit gate,
  ward-to-point bridge, route cache, and percentile last-mile promise, all loaded from data/ext/."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-cache :as rcache]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf])
  (:import [java.io File]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private loaded-ext (ext-data/load-ext-data "data/ext"))
(def ^:private board-2026 (ext-data/vehicle-fit-board-on loaded-ext "2026-07-05"))
(def ^:private wards (:wards loaded-ext))
(def ^:private promise-policy (:promise-policy loaded-ext))

(deftest vehicle-fit-default-policy-assigns-motorbike-truck-and-flags
  (testing "light small parcel on main road or alley fits motorbike"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 5000
                :actual-weight-g 4000
                :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
                :road-access :alley
                :departure-hour-min [10 30]
                :in-ban-zone? true
                :linehaul-km 5})]
      (is (= :assign (:decision res)))
      (is (= :vehicle/motorbike (:vehicle res)))
      (is (= :fits-motorbike (:reason res)))))

  (testing "parcel over 20 kg on main road outside ban window assigns truck"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 35000
                :actual-weight-g 35000
                :dimensions {:length-cm 60 :width-cm 50 :height-cm 40}
                :road-access :main
                :departure-hour-min [11 0]
                :in-ban-zone? true
                :linehaul-km 12})]
      (is (= :assign (:decision res)))
      (is (= :vehicle/truck (:vehicle res)))
      (is (= :fits-truck (:reason res)))))

  (testing "parcel over motorbike dims upgrades to truck even if weight <= 20 kg"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 12000
                :actual-weight-g 8000
                :dimensions {:length-cm 80 :width-cm 40 :height-cm 30}
                :road-access :main
                :departure-hour-min [11 0]
                :in-ban-zone? false
                :linehaul-km 5})]
      (is (= :assign (:decision res)))
      (is (= :vehicle/truck (:vehicle res)))))

  (testing "long linehaul bike-sized parcel to an alley flags for ops review (no split in minimal gate)"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 8000
                :actual-weight-g 8000
                :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
                :road-access :alley
                :departure-hour-min [11 0]
                :in-ban-zone? false
                :linehaul-km 120})]
      (is (= :flag (:decision res)))
      (is (nil? (:vehicle res)))
      (is (= :alley-beyond-motorbike-range (:reason res)))))

  (testing "light parcel during peak truck ban inside ban zone flags when linehaul exceeds bike range"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 10000
                :actual-weight-g 10000
                :dimensions {:length-cm 35 :width-cm 30 :height-cm 25}
                :road-access :main
                :departure-hour-min [7 30]
                :in-ban-zone? true
                :linehaul-km 80})]
      (is (= :flag (:decision res)))
      (is (nil? (:vehicle res)))
      (is (= :truck-ban-active (:reason res)))))

  (testing "heavy parcel (> bike cap) inside peak truck ban flags"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hồ Chí Minh"
                :chargeable-weight-g 60000
                :actual-weight-g 60000
                :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
                :road-access :main
                :departure-hour-min [19 45]
                :in-ban-zone? true
                :linehaul-km 15})]
      (is (= :flag (:decision res)))
      (is (= :truck-ban-active (:reason res)))))

  (testing "dated board has only the two minimal vehicles: motorbike and truck"
    (is (= [:vehicle/motorbike :vehicle/truck] (:tier-order board-2026)))
    (is (= #{:vehicle/motorbike :vehicle/truck} (set (keys (:vehicles board-2026))))))

  (testing "heavy parcel (> bike cap) in a narrow alley flags because neither truck nor bike can finish"
    (let [res (vf/decide-vehicle
               board-2026
               {:city "Hà Nội"
                :chargeable-weight-g 120000
                :actual-weight-g 120000
                :dimensions {:length-cm 100 :width-cm 70 :height-cm 60}
                :road-access :alley
                :departure-hour-min [11 0]
                :in-ban-zone? false
                :linehaul-km 10})]
      (is (= :flag (:decision res)))
      (is (= :alley-exceeds-motorbike-cap (:reason res))))))

(deftest vehicle-fit-city-ban-windows-from-dated-boards
  (testing "Hanoi Decision 01/2026/QĐ-UBND: light truck (< 2t) banned 06:00-09:00 and 16:00-19:30"
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :light [5 59])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :light [6 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :light [8 59])))
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :light [9 0])))
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :light [11 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :light [16 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :light [19 29])))
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :light [19 30]))))

  (testing "Hanoi Decision 01/2026/QĐ-UBND: heavy truck (>= 2t) banned 06:00-21:00"
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :heavy [5 59])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :heavy [6 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :heavy [11 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hà Nội" :heavy [20 59])))
    (is (false? (vf/truck-banned? board-2026 "Hà Nội" :heavy [21 0]))))

  (testing "HCMC Decision 23/2018 & 23/2019/QĐ-UBND: light truck banned 06:00-09:00 and 16:00-20:00, heavy 06:00-22:00"
    (is (true?  (vf/truck-banned? board-2026 "Hồ Chí Minh" :light [19 45])))
    (is (false? (vf/truck-banned? board-2026 "Hồ Chí Minh" :light [20 0])))
    (is (true?  (vf/truck-banned? board-2026 "Hồ Chí Minh" :heavy [21 30])))
    (is (false? (vf/truck-banned? board-2026 "Hồ Chí Minh" :heavy [22 0])))))

(deftest address-to-point-bridge-normalizes-ward-and-states-limits
  (testing "resolves prefixed Hanoi and HCMC wards via core.normalize/normalize-name to centroid with explicit limitations"
    (let [hn (raddr/ward->point wards {:province "TP. Hà Nội" :ward "Phường Hàng Bạc"})
          hcmc (raddr/ward->point wards {:province "TP. Hồ Chí Minh" :ward "Phường Bến Nghé"})]
      (is (= :ok (:status hn)))
      (is (= :ward-centroid (:precision hn)))
      (is (<= 21.000 (:lat hn) 21.045))
      (is (seq (:limitations hn)))
      (is (= :ok (:status hcmc)))
      (is (<= 10.755 (:lat hcmc) 10.805))
      (is (true? (:in-ban-zone? hcmc)))))

  (testing "seeded point inside ward is deterministic and stays inside ward bbox"
    (let [p1 (raddr/ward->seeded-point wards {:province "Hà Nội" :ward "Hoàn Kiếm"} "ORD-1001")
          p2 (raddr/ward->seeded-point wards {:province "Hà Nội" :ward "Hoàn Kiếm"} "ORD-1001")]
      (is (= :ok (:status p1)))
      (is (= :seeded-ward-point (:precision p1)))
      (is (= p1 p2))))

  (testing "unknown ward fails loudly with :unknown-ward"
    (let [res (raddr/ward->point wards {:province "Hà Nội" :ward "Phường Không Tồn Tại"})]
      (is (= :unknown-ward (:status res))))))

(deftest route-cache-prevents-repeat-router-calls-and-tracks-stats
  (let [calls (atom 0)
        fake-router (fn [req]
                      (swap! calls inc)
                      {:status :ok :distance-m 2400.0 :duration-ms 360000 :req req})
        cached (rcache/make-cached-router fake-router {:key-mode :cell-100m})
        req-a {:from {:lat 21.02881 :lon 105.85221}
               :to {:lat 21.01852 :lon 105.82801}
               :vehicle :vehicle/motorbike
               :time-bucket :open}
        req-b (assoc req-a :from {:lat 21.02884 :lon 105.85224})]
    (testing "first call misses, second call in same 100m cell hits without invoking router"
      (let [r1 (rcache/route! cached req-a)
            r2 (rcache/route! cached req-b)
            st (rcache/stats cached)]
        (is (= :ok (:status r1)))
        (is (= (:distance-m r1) (:distance-m r2)))
        (is (= 1 @calls))
        (is (= 1 (:misses st)))
        (is (= 1 (:hits st)))
        (is (= 0.5 (:hit-rate st)))))

    (testing "different time-bucket or vehicle is a distinct cache key"
      (rcache/route! cached (assoc req-a :time-bucket :peak-ban))
      (is (= 2 @calls)))))

(deftest last-mile-promise-computes-percentile-beside-promised-date
  (let [base-quote {:order-id "ORD-9" :promised-date "2026-07-05" :total 25000}
        route-res {:status :ok :distance-m 3100.0 :duration-ms 600000}] ;; 10.0 min base
    (testing "p90 default multiplies base route time by 2.04 and preserves promised-date untouched"
      (let [out (rprom/attach-last-mile-promise base-quote route-res promise-policy)]
        (is (= "2026-07-05" (:promised-date out)))
        (is (= :p90 (get-in out [:last-mile-promise :percentile])))
        (is (= 10.0 (get-in out [:last-mile-promise :base-route-min])))
        (is (= 20.4 (get-in out [:last-mile-promise :eta-min])))
        (is (= 14.7 (get-in out [:last-mile-promise :p50-eta-min])))))

    (testing "p50 policy uses 1.47x multiplier"
      (let [out (rprom/attach-last-mile-promise base-quote route-res (assoc promise-policy :percentile :p50))]
        (is (= "2026-07-05" (:promised-date out)))
        (is (= :p50 (get-in out [:last-mile-promise :percentile])))
        (is (= 14.7 (get-in out [:last-mile-promise :eta-min])))))

    (testing "per-city tuned model lookup uses city_models and falls back to control"
      (is (= {:slope 2.2 :buffer-min 7.0 :source :city-model}
             (rprom/city-promise-model promise-policy "Hà Nội")))
      (is (= {:slope 2.2 :buffer-min 7.0 :source :city-model}
             (rprom/city-promise-model promise-policy "TP. Hà Nội")))
      (is (= {:slope 2.05 :buffer-min 8.1 :source :city-model}
             (rprom/city-promise-model promise-policy "Hồ Chí Minh")))
      (is (= {:slope 1.45 :buffer-min 11.2 :source :control}
             (rprom/city-promise-model promise-policy "Đà Nẵng")))
      (is (= {:slope 1.45 :buffer-min 11.2 :source :control}
             (rprom/city-promise-model promise-policy nil))))

    (testing "city-aware last-mile promise applies city slope+buffer or control fallback beside promised-date"
      (let [hn (rprom/attach-last-mile-promise base-quote route-res promise-policy "Hà Nội")
            hcmc (rprom/attach-last-mile-promise base-quote route-res promise-policy "Hồ Chí Minh")
            other (rprom/attach-last-mile-promise base-quote route-res promise-policy "Đà Nẵng")]
        (is (= "2026-07-05" (:promised-date hn)))
        (is (= 29.0 (get-in hn [:last-mile-promise :eta-min])))
        (is (= :city-model (get-in hn [:last-mile-promise :model-source])))
        (is (= 28.6 (get-in hcmc [:last-mile-promise :eta-min])))
        (is (= :city-model (get-in hcmc [:last-mile-promise :model-source])))
        (is (= 25.7 (get-in other [:last-mile-promise :eta-min])))
        (is (= :control (get-in other [:last-mile-promise :model-source])))))))

(deftest sli-slo-and-sla-evaluation-and-regime-sensitivity
  (testing "SLI computes on-time rate, late rate, slack, and error budget burn accurately"
    (let [trips [{:promised-min 20.0 :actual-min 15.0}
                 {:promised-min 20.0 :actual-min 18.0}
                 {:promised-min 20.0 :actual-min 20.0}
                 {:promised-min 20.0 :actual-min 24.0}
                 {:promised-min 20.0 :actual-min 35.0}]
          sli (rprom/evaluate-sli trips)
          eval-res (rprom/evaluate-slo-and-sla
                    trips
                    {:hub-day-orders 1000
                     :slo-target 0.90
                     :sla-grace-min 10.0
                     :sla-credit-vnd 15000})]
      (is (= 5 (:total-trips sli)))
      (is (= 3 (:on-time-count sli)))
      (is (= 2 (:late-count sli)))
      (is (= 0.6 (:sli-on-time-rate sli)))
      (is (= 0.4 (:late-rate sli)))
      (is (= 100 (:error-budget-parcels eval-res)))
      (is (= 400 (:projected-late-parcels eval-res)))
      (is (false? (:slo-met? eval-res)))
      (is (= 200 (:projected-sla-breaches eval-res)))
      (is (= 3000000 (:projected-sla-credit-vnd eval-res)))))

  (testing "regime sensitivity: rush-hour, rain, and ban-window raise late rate over normal under fixed p90 promise"
    (let [base-mins [6.0 8.0 10.0 12.0 15.0]
          run-regime (fn [regime]
                       (let [trips (rprom/simulate-regime-trips promise-policy base-mins {:regime regime :n-trips 2000 :seed 42 :percentile :p90})]
                         (:late-rate (rprom/evaluate-sli trips))))
          normal-late (run-regime :normal)
          rush-late (run-regime :rush-hour)
          rain-late (run-regime :rain)
          ban-late (run-regime :ban-window)]
      (is (< normal-late rush-late))
      (is (< normal-late rain-late))
      (is (< normal-late ban-late))))

  (testing "higher promise percentile (p95 vs p90 vs p50) monotonically cuts late rate on mixed hub-day"
    (let [base-mins [6.0 8.0 10.0 12.0 15.0]
          p50-late (:late-rate (rprom/evaluate-sli (rprom/simulate-regime-trips promise-policy base-mins {:regime :mixed-hub-day :n-trips 2000 :seed 42 :percentile :p50})))
          p90-late (:late-rate (rprom/evaluate-sli (rprom/simulate-regime-trips promise-policy base-mins {:regime :mixed-hub-day :n-trips 2000 :seed 42 :percentile :p90})))
          p95-late (:late-rate (rprom/evaluate-sli (rprom/simulate-regime-trips promise-policy base-mins {:regime :mixed-hub-day :n-trips 2000 :seed 42 :percentile :p95})))]
      (is (> p50-late p90-late))
      (is (> p90-late p95-late))))

  (testing "calibrated linear+buffer promise model hits held-out p90 and p95 targets within 2%"
    (let [base-mins [4.0 5.0 6.5 8.0 10.0]
          slope (:calibration-slope promise-policy)
          train (rprom/simulate-regime-trips promise-policy base-mins {:regime :mixed-hub-day :n-trips 4000 :seed 101 :percentile :p90})
          model-p90 (rprom/fit-promise-model train 0.90 slope)
          model-p95 (rprom/fit-promise-model train 0.95 slope)
          held-out (rprom/simulate-regime-trips promise-policy base-mins {:regime :mixed-hub-day :n-trips 4000 :seed 42 :percentile :p90})
          sli-90 (:sli-on-time-rate (rprom/evaluate-sli (rprom/apply-promise-model held-out model-p90)))
          sli-95 (:sli-on-time-rate (rprom/evaluate-sli (rprom/apply-promise-model held-out model-p95)))]
      (is (<= 0.88 sli-90 0.92))
      (is (<= 0.93 sli-95 0.97))))

  (testing "joint 2D (slope, buffer) tuning with satisficing guardrails and multi-seed 95% CI"
    (let [base-mins [3.0 4.5 6.0 9.0 14.0]
          tuned (rprom/tune-promise-joint
                 promise-policy base-mins
                 {:slopes [1.0 1.25 1.45 1.65 1.90]
                  :target-percentile 0.90
                  :min-sli 0.90
                  :max-sla-breaches-per-1k 2
                  :train-seeds [101 102 103]
                  :n-trips-per-seed 2000})
          ci (rprom/evaluate-multi-seed
              promise-policy base-mins (:best-model tuned)
              {:seeds [42 43 44 45 46]
               :n-trips-per-seed 2000
               :slo-target 0.90})]
      (is (some? (:best-model tuned)))
      (is (pos? (count (:candidates tuned))))
      (is (>= (get-in ci [:sli-on-time-rate :mean]) 0.88))
      (is (>= (get-in ci [:sli-on-time-rate :ci95-high]) (get-in ci [:sli-on-time-rate :ci95-low])))
      (is (>= (get-in ci [:mean-promise-min :se]) 0.0))
      (is (= 5 (:seed-count ci)))))

  (testing "evaluate-slo-and-sla fails loudly when SLA policy fields are omitted"
    (let [incomplete-opts (into {} [[:hub-day-orders 1000] [:slo-target 0.90]])]
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"requires :sla-grace-min and :sla-credit-vnd"
                            (rprom/evaluate-slo-and-sla [{:promised-min 20.0 :actual-min 15.0}]
                                                        incomplete-opts))))))

(deftest data-driven-invariant-modifying-json-changes-decisions-without-code-edits
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-data-driven-test" (make-array FileAttribute 0)))
        mapper (json/object-mapper {:decode-key-fn false})]
    (try
      (testing "modifying promise-policy.json in a temp dir changes computed city promise with zero code edits"
        (let [orig-raw (json/read-value (slurp (io/file "data/ext/promise-policy.json") :encoding "UTF-8") mapper)
              edited-raw (assoc-in orig-raw ["city_models" "Hà Nội"] {"slope" 3.0 "buffer_min" 2.0})
              _ (spit (io/file tmp-dir "promise-policy.json") (json/write-value-as-string edited-raw))
              reloaded (ext-data/load-promise-policy tmp-dir)
              route-res {:status :ok :distance-m 3100.0 :duration-ms 600000}
              before-eta (:eta-min (rprom/compute-last-mile-promise route-res promise-policy "Hà Nội"))
              after-eta (:eta-min (rprom/compute-last-mile-promise route-res reloaded "Hà Nội"))]
          (is (= 29.0 before-eta))
          (is (= 32.0 after-eta))
          (is (not= before-eta after-eta))))

      (testing "modifying vehicle-fit-boards.json in a temp dir changes vehicle assignment with zero code edits"
        (let [orig-boards (json/read-value (slurp (io/file "data/ext/vehicle-fit-boards.json") :encoding "UTF-8") mapper)
              edited-boards (mapv #(assoc-in % ["vehicles" "motorbike" "max_chargeable_g"] 3000) orig-boards)
              _ (spit (io/file tmp-dir "vehicle-fit-boards.json") (json/write-value-as-string edited-boards))
              reloaded-boards (ext-data/load-vehicle-fit-boards tmp-dir)
              edited-board-2026 (temporal/board-on-or-before reloaded-boards (temporal/parse-date "2026-07-05"))
              parcel {:city "Hà Nội"
                      :chargeable-weight-g 5000
                      :actual-weight-g 4000
                      :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
                      :road-access :main
                      :departure-hour-min [11 0]
                      :in-ban-zone? false
                      :linehaul-km 5}
              before-dec (vf/decide-vehicle board-2026 parcel)
              after-dec (vf/decide-vehicle edited-board-2026 parcel)]
          (is (= :vehicle/motorbike (:vehicle before-dec)))
          (is (= :vehicle/truck (:vehicle after-dec)))))
      (finally
        (doseq [^File f (reverse (file-seq tmp-dir))]
          (.delete f))))))

(deftest promise-consumer-defects-regression
  (testing "tune-promise-joint feasibility uses per-1,000 breach rate independent of :hub-day-orders"
    (let [base-mins [4.0 6.0 8.0]
          common {:slopes [1.45 2.05]
                  :target-percentile 0.90
                  :min-sli 0.90
                  :max-sla-breaches-per-1k 1
                  :train-seeds [101]
                  :n-trips-per-seed 200}
          r-small (rprom/tune-promise-joint promise-policy base-mins (assoc common :hub-day-orders 100))
          r-large (rprom/tune-promise-joint promise-policy base-mins (assoc common :hub-day-orders 10000))]
      (is (= (:feasible-count r-small) (:feasible-count r-large)))
      (is (= (mapv :feasible? (:candidates r-small))
             (mapv :feasible? (:candidates r-large))))
      (is (= (:best-model r-small) (:best-model r-large)))
      (is (every? #(number? (:train-sla-breaches-per-1k %)) (:candidates r-small)))))

  (testing "evaluate-slo-and-sla reports zero-budget breach honestly with JSON-safe nil ratio and explicit status"
    (let [late-trips [{:promised-min 10.0 :actual-min 9.0}
                      {:promised-min 10.0 :actual-min 15.0}]
          on-time-trips [{:promised-min 10.0 :actual-min 9.0}
                         {:promised-min 10.0 :actual-min 10.0}]
          opts {:hub-day-orders 1000 :slo-target 1.0 :sla-grace-min 10.0 :sla-credit-vnd 15000}
          res-breach (rprom/evaluate-slo-and-sla late-trips opts)
          res-clean (rprom/evaluate-slo-and-sla on-time-trips opts)]
      (is (= 0 (:error-budget-parcels res-breach)))
      (is (nil? (:budget-burn-ratio res-breach)))
      (is (= :exhausted-zero-budget (:budget-status res-breach)))
      (is (false? (:slo-met? res-breach)))
      (is (string? (json/write-value-as-string res-breach)))
      (is (= 0.0 (:budget-burn-ratio res-clean)))
      (is (= :within-budget (:budget-status res-clean)))
      (is (true? (:slo-met? res-clean)))))

  (testing "compute-last-mile-promise 3-arity aligns :p50-eta-min, :p90-eta-min, :p95-eta-min, and :eta-min under city calibration"
    (let [route-res {:status :ok :duration-ms 360000}
          p-p90 (rprom/compute-last-mile-promise route-res promise-policy "Hà Nội")
          p-p50 (rprom/compute-last-mile-promise route-res (assoc promise-policy :percentile :p50) "Hà Nội")
          p-p95 (rprom/compute-last-mile-promise route-res (assoc promise-policy :percentile :p95) "Hà Nội")]
      (is (= 20.2 (:eta-min p-p90)))
      (is (= (:eta-min p-p90) (:p90-eta-min p-p90)))
      (is (< (:p50-eta-min p-p90) (:p90-eta-min p-p90) (:p95-eta-min p-p90)))
      (is (= (:eta-min p-p50) (:p50-eta-min p-p50)))
      (is (= (:eta-min p-p95) (:p95-eta-min p-p95))))))
