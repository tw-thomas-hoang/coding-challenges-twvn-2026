(ns last-minute.coding-challenge-4.ext-routing-graphhopper-test
  "In-process GraphHopper integration and property tests on central Hanoi OSM data.
  Run via `mise exec -- bb test:routing` (uses the isolated :ext-routing-test alias)."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]))

(def ^:private router-atom (atom nil))

(defn- with-hanoi-router [f]
  (let [pbf-path (or (System/getenv "CC4_OSM_PBF")
                     (if (.exists (io/file "data-ext/hanoi-center.osm.pbf"))
                       "data-ext/hanoi-center.osm.pbf"
                       "data-ext/vietnam-261209.osm.pbf"))
        cache-dir ".gh-cache/hanoi-test"
        router (gh/open-router! {:osm-pbf pbf-path
                                 :graph-cache-dir cache-dir
                                 :snap-threshold-m 50.0})]
    (reset! router-atom router)
    (try
      (f)
      (finally
        (gh/close-router! router)
        (reset! router-atom nil)))))

(use-fixtures :once with-hanoi-router)

(deftest in-process-graphhopper-routes-motorbike-and-truck-with-turn-costs
  (let [r @router-atom
        kim-ma (raddr/ward->point raddr/default-hanoi-wards {:province "Hà Nội" :ward "Kim Mã"})
        bach-mai (raddr/ward->point raddr/default-hanoi-wards {:province "Hà Nội" :ward "Bạch Mai"})
        bike-res (gh/route r {:from kim-ma :to bach-mai :vehicle :vehicle/motorbike :departure-hour-min [7 30]})
        truck-open (gh/route r {:from kim-ma :to bach-mai :vehicle :vehicle/truck :departure-hour-min [11 0]})]
    (testing "motorbike routes cleanly during peak hours"
      (is (= :ok (:status bike-res)))
      (is (= "vn_motorbike" (:profile bike-res)))
      (is (pos? (double (:distance-m bike-res))))
      (is (pos? (long (:duration-ms bike-res))))
      (is (<= (double (:snap-distance-m bike-res)) 50.0)))

    (testing "light truck routes cleanly outside peak hours (11:00)"
      (is (= :ok (:status truck-open)))
      (is (= "vn_truck" (:profile truck-open)))
      (is (pos? (double (:distance-m truck-open)))))))

(deftest silent-snap-guard-blocks-truck-inside-hanoi-ban-zone-during-peak
  (let [r @router-atom
        kim-ma (raddr/ward->point raddr/default-hanoi-wards {:province "Hà Nội" :ward "Kim Mã"})
        hoan-kiem (raddr/ward->point raddr/default-hanoi-wards {:province "Hà Nội" :ward "Hoàn Kiếm"})
        peak-res (gh/route r {:from kim-ma
                              :to hoan-kiem
                              :vehicle :vehicle/truck
                              :truck-class :light
                              :departure-hour-min [7 30]})
        midday-res (gh/route r {:from kim-ma
                                :to hoan-kiem
                                :vehicle :vehicle/truck
                                :truck-class :light
                                :departure-hour-min [11 0]})]
    (testing "peak-hour truck into Hoàn Kiếm ban polygon is rejected (snap-rejected or blocked), never silently snapped"
      (is (= "vn_truck_ban" (:profile peak-res)))
      (is (contains? #{:snap-rejected :no-route} (:status peak-res)))
      (when (= :snap-rejected (:status peak-res))
        (is (> (double (:snap-distance-m peak-res)) 50.0))))

    (testing "same pair at 11:00 (outside <2t ban window) succeeds"
      (is (= :ok (:status midday-res)))
      (is (= "vn_truck" (:profile midday-res))))))

(deftest property-tests-forbidden-roads-determinism-and-lower-bound
  (let [r @router-atom
        ward-names (vec (keys raddr/default-hanoi-wards))
        pairs (for [i (range (count ward-names))
                    j (range (count ward-names))
                    :when (not= i j)]
                [(raddr/ward->point raddr/default-hanoi-wards
                                    {:province (first (nth ward-names i))
                                     :ward (second (nth ward-names i))})
                 (raddr/ward->point raddr/default-hanoi-wards
                                    {:province (first (nth ward-names j))
                                     :ward (second (nth ward-names j))})])
        sample-pairs (take 30 pairs)]

    (testing "Property 1: no vn_truck route uses SERVICE or LIVING_STREET road classes"
      (let [truck-results (mapv (fn [[a b]]
                                  (gh/route r {:from a :to b :vehicle :vehicle/truck :departure-hour-min [11 0]}))
                                sample-pairs)
            ok-results (filter #(= :ok (:status %)) truck-results)]
        (is (pos? (count ok-results)))
        (doseq [res ok-results]
          (is (not (some #{"service" "living_street"} (:road-classes res)))
              (str "Forbidden road class in truck route: " (:road-classes res))))))

    (testing "Property 2: determinism — same input returns identical distance and duration"
      (doseq [[a b] (take 15 sample-pairs)]
        (let [r1 (gh/route r {:from a :to b :vehicle :vehicle/motorbike :departure-hour-min [8 0]})
              r2 (gh/route r {:from a :to b :vehicle :vehicle/motorbike :departure-hour-min [8 0]})]
          (is (= (:status r1) (:status r2)))
          (is (= (:distance-m r1) (:distance-m r2)))
          (is (= (:duration-ms r1) (:duration-ms r2))))))

    (testing "Property 3: route distance never beats the geometric lower bound (haversine minus snap tolerance)"
      (doseq [[a b] sample-pairs]
        (let [res (gh/route r {:from a :to b :vehicle :vehicle/motorbike :departure-hour-min [8 0]})]
          (when (= :ok (:status res))
            (let [hv (gh/haversine-m (:lat a) (:lon a) (:lat b) (:lon b))
                  snap-allowance (+ (double (:origin-snap-m res)) (double (:dest-snap-m res)) 5.0)]
              (is (>= (+ (double (:distance-m res)) snap-allowance) hv)
                  (str "Route beat geometric lower bound: dist=" (:distance-m res) " hv=" hv)))))))))
