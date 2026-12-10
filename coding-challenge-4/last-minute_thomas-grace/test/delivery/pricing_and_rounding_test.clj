(ns delivery.pricing-and-rounding-test
  (:require [clojure.test :refer [deftest is testing]]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.pricing :as pricing]
            [delivery.core.routes :as routes]
            [delivery.core.temporal :as temporal])
  (:import [java.util HashMap]))

(deftest three-independent-roundings-test
  (testing "Step 1: volumetric weight rounds UP to whole grams"
    (is (= (domain/weight-grams 1) (pricing/volumetric-weight-g {:length 1 :width 1 :height 1})))
    (is (= (domain/weight-grams 1) (pricing/volumetric-weight-g {:length 5 :width 1 :height 1})))
    (is (= (domain/weight-grams 2) (pricing/volumetric-weight-g {:length 6 :width 1 :height 1})))
    (is (= (domain/weight-grams 2400) (pricing/volumetric-weight-g {:length 30 :width 20 :height 20}))))

  (testing "Step 2: fuel surcharge rounds DOWN to whole dong (caught with non-round synthetic base)"
    (let [fees {:fuel {:vehicle/motorbike {:type :fuel/petrol :ref (domain/money-vnd 20000)}}
                :surcharge_percent_per_step 3
                :cap_percent 15}
          ;; 1 step above 20,000 => 3%; 3% of 1001 = 30.03 -> must floor to 30
          ;; 3% of 1033 = 30.99 -> must floor to 30 (not round to 31)
          board-1 {:fuel/petrol (domain/money-vnd 21500)}
          ;; 10 steps above 20,000 => 30% uncapped, must cap at 15%
          board-cap {:fuel/petrol (domain/money-vnd 30000)}
          ;; Below ref => 0 surcharge
          board-low {:fuel/petrol (domain/money-vnd 19999)}]
      (is (= (domain/money-vnd 30)
             (:surcharge (pricing/compute-fuel-surcharge fees board-1 :vehicle/motorbike (domain/money-vnd 1001)))))
      (is (= (domain/money-vnd 30)
             (:surcharge (pricing/compute-fuel-surcharge fees board-1 :vehicle/motorbike (domain/money-vnd 1033)))))
      (is (= 15 (:surcharge_pct (pricing/compute-fuel-surcharge fees board-cap :vehicle/motorbike (domain/money-vnd 10000)))))
      (is (= (domain/money-vnd 1500)
             (:surcharge (pricing/compute-fuel-surcharge fees board-cap :vehicle/motorbike (domain/money-vnd 10000)))))
      (is (= (domain/money-vnd 0)
             (:surcharge (pricing/compute-fuel-surcharge fees board-low :vehicle/motorbike (domain/money-vnd 50000)))))))

  (testing "Step 3: total rounds to nearest 1,000 VND HALF UP (never half-even)"
    (is (= (domain/money-vnd 35000) (pricing/compute-total (domain/money-vnd 35000) (domain/money-vnd 499))))
    (is (= (domain/money-vnd 36000) (pricing/compute-total (domain/money-vnd 35000) (domain/money-vnd 500))))
    ;; Half-even would turn 36,500 into 36,000; contract demands half-up => 37,000
    (is (= (domain/money-vnd 37000) (pricing/compute-total (domain/money-vnd 36000) (domain/money-vnd 500))))
    (is (= (domain/money-vnd 36000) (pricing/compute-total (domain/money-vnd 35000) (domain/money-vnd 1050))))))

(deftest zero-hardcoded-data-values-test
  (testing "Engine uses synthetic merger date, roads date, fees, blocks, and provinces solely from rules"
    (let [old->new (doto (HashMap.)
                     (.put ["alpha" "d1" "w1"] {:province "beta" :ward "nw1" :depot "alpha"})
                     (.put ["beta" "d2" "w2"] {:province "beta" :ward "nw2" :depot "beta"}))
          new->info (doto (HashMap.)
                      (.put ["beta" "nw1"] {:province "beta" :ward "nw1" :depot "alpha"})
                      (.put ["beta" "nw2"] {:province "beta" :ward "nw2" :depot "beta"}))
          old->new-prov (doto (HashMap.) (.put "alpha" "beta") (.put "beta" "beta"))
          synth-rules {:fees {:first_block_g (domain/weight-grams 2000)
                              :extra_block_g (domain/weight-grams 1000)
                              :lanes {:lane/local {:first_block (domain/money-vnd 10000)
                                                  :per_extra_block (domain/money-vnd 2000)
                                                  :vehicle :vehicle/motorbike
                                                  :transit_days 1}
                                      :lane/same-province {:first_block (domain/money-vnd 12000)
                                                           :per_extra_block (domain/money-vnd 2500)
                                                           :vehicle :vehicle/motorbike
                                                           :transit_days 2}
                                      :lane/same-region {:first_block (domain/money-vnd 20000)
                                                          :per_extra_block (domain/money-vnd 3000)
                                                          :vehicle :vehicle/truck
                                                          :transit_days 3}
                                      :lane/cross-region {:first_block (domain/money-vnd 30000)
                                                          :per_extra_block (domain/money-vnd 4000)
                                                          :vehicle :vehicle/truck
                                                          :transit_days 4}}
                              :fuel {:vehicle/motorbike {:type :fuel/petrol :ref (domain/money-vnd 10000)}
                                     :vehicle/truck {:type :fuel/diesel :ref (domain/money-vnd 10000)}}
                              :surcharge_percent_per_step 5
                              :cap_percent 20}
                       :provinces #{"alpha" "beta"}
                       :regions {"alpha" "north" "beta" "north"}
                       :fuel-boards (temporal/make-board-index
                                     [{:effective_from (temporal/parse-date "2026-01-01")
                                       :fuel/petrol (domain/money-vnd 12000)
                                       :fuel/diesel (domain/money-vnd 13000)}])
                       :cap-boards (temporal/make-board-index
                                    [{:effective_from (temporal/parse-date "2026-01-01")
                                      :motorbike {"alpha" (domain/weight-grams 50000)
                                                  "beta" (domain/weight-grams 50000)}
                                      :truck {"north" (domain/weight-grams 100000)}}])
                       :merger-date (temporal/parse-date "2026-03-15")
                       :old->new old->new
                       :new->info new->info
                       :old-prov->new-prov old->new-prov
                       :roads (routes/build-road-graph
                               {:effective_from "2026-05-01"
                                :motorbike_max_km 50
                                :extra_day_km 100
                                :roads [{:from "Alpha" :to "Beta" :km 120}]})}
          ord-pre (norm/parse-order {:order_id "s-pre" :created_at "2026-03-14" :weight_g 2500
                                     :from {:province "Alpha" :district "D1" :ward "W1"}
                                     :to {:province "Beta" :district "D2" :ward "W2"}})
          ord-post-merger (norm/parse-order {:order_id "s-merg" :created_at "2026-03-15" :weight_g 2500
                                             :from {:province "Alpha" :district "D1" :ward "W1"}
                                             :to {:province "Beta" :district "D2" :ward "W2"}})
          ord-post-roads (norm/parse-order {:order_id "s-road" :created_at "2026-05-01" :weight_g 2500
                                            :from {:province "Beta" :ward "NW1"}
                                            :to {:province "Beta" :ward "NW2"}})
          [q1 q2 q3] (dispatch/quote-orders-pure synth-rules [ord-pre ord-post-merger ord-post-roads])]
      ;; Pre-merger (2026-03-14): Alpha != Beta, same region -> SAME_REGION, truck, diesel 13000 (3 steps = 15%)
      ;; base = 20000 + 1*3000 = 23000; surcharge = floor(23000*15/100) = 3450; total = round(26450) = 26000
      (is (= "SAME_REGION" (:lane q1)))
      (is (= 23000 (:base q1)))
      (is (= 3450 (:surcharge q1)))
      (is (= 26000 (:total q1)))
      (is (nil? (:distance_km q1)))
      ;; Post-merger (2026-03-15): mapped both to Beta, different wards -> SAME_PROVINCE, motorbike, petrol 12000 (2 steps = 10%)
      ;; base = 12000 + 2500 = 14500; surcharge = 1450; total = round(15950) = 16000
      (is (= "SAME_PROVINCE" (:lane q2)))
      (is (= 14500 (:base q2)))
      (is (= 1450 (:surcharge q2)))
      (is (= 16000 (:total q2)))
      ;; Post-roads (2026-05-01): 120 km > 50 km -> truck (diesel 15%), +1 extra day => transit 2 + 1 = 3 days
      (is (= 120 (:distance_km q3)))
      (is (= 2175 (:surcharge q3)))
      (is (= "2026-05-04" (:promised_date q3))))))
