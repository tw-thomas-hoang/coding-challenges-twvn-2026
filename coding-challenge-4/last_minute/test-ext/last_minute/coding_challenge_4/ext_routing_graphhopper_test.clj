(ns last-minute.coding-challenge-4.ext-routing-graphhopper-test
  "In-process GraphHopper integration and property tests for both Hà Nội and Hồ Chí Minh City
  using committed extension data in data/ext/ and pinned OSM extracts in .map-cache/.
  Run via `mise exec -- bb test:routing` (uses the isolated :ext-routing-test alias)."
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-demo :as rdemo]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]))

(def ^:private loaded-ext (ext-data/load-ext-data "data/ext"))
(def ^:private board-2026 (ext-data/vehicle-fit-board-on loaded-ext "2026-07-05"))
(def ^:private wards (:wards loaded-ext))
(def ^:private routers-atom (atom {}))

(defn- resolve-pbf [slug]
  (let [slice (str ".map-cache/" slug "-center.osm.pbf")
        full ".map-cache/vietnam-261209.osm.pbf"]
    (cond
      (.exists (io/file slice)) slice
      (.exists (io/file full)) full
      :else (throw (ex-info (str "Missing OSM extract for " slug "; run bb ext:fetch-osm") {:slug slug})))))

(defn- with-city-routers [f]
  (let [opened (into {}
                     (map (fn [city]
                            (let [ban-area (ext-data/truck-ban-area-on loaded-ext city "2026-07-05")
                                  slug (:city-slug ban-area)
                                  router (gh/open-router! {:osm-pbf (resolve-pbf slug)
                                                           :graph-cache-dir (str ".map-cache/gh-cache/" slug "-test")
                                                           :ban-area ban-area
                                                           :snap-threshold-m 50.0})]
                              [city router])))
                     (:cities loaded-ext))]
    (reset! routers-atom opened)
    (try
      (f)
      (finally
        (doseq [[_ r] opened]
          (gh/close-router! r))
        (reset! routers-atom {})))))

(use-fixtures :once with-city-routers)

(deftest in-process-graphhopper-routes-motorbike-and-truck-in-both-cities
  (doseq [[city from-w to-w] [["hà nội" "Kim Mã" "Bạch Mai"]
                              ["hồ chí minh" "Tân Định" "Cầu Ông Lãnh"]]]
    (let [r (get @routers-atom city)
          p1 (raddr/ward->point wards {:province city :ward from-w})
          p2 (raddr/ward->point wards {:province city :ward to-w})
          bike-res (gh/route r {:board board-2026 :city city :from p1 :to p2
                                :vehicle :vehicle/motorbike :departure-hour-min [7 30]})
          truck-open (gh/route r {:board board-2026 :city city :from p1 :to p2
                                  :vehicle :vehicle/truck :departure-hour-min [11 0]})]
      (testing (str city ": motorbike routes cleanly during peak hours")
        (is (= :ok (:status bike-res)))
        (is (= "vn_motorbike" (:profile bike-res)))
        (is (pos? (double (:distance-m bike-res))))
        (is (pos? (long (:duration-ms bike-res))))
        (is (<= (double (:snap-distance-m bike-res)) 50.0)))

      (testing (str city ": light truck routes cleanly outside peak hours (11:00)")
        (is (= :ok (:status truck-open)))
        (is (= "vn_truck" (:profile truck-open)))
        (is (pos? (double (:distance-m truck-open))))))))

(deftest silent-snap-guard-blocks-truck-inside-ban-zone-for-both-cities
  (doseq [[city from-w to-w peak-hm open-hm]
          [["hà nội" "Kim Mã" "Hoàn Kiếm" [7 30] [11 0]]
           ["hồ chí minh" "Tân Định" "Bến Thành" [19 45] [11 0]]]]
    (let [r (get @routers-atom city)
          p1 (raddr/ward->point wards {:province city :ward from-w})
          p2 (raddr/ward->point wards {:province city :ward to-w})
          peak-res (gh/route r {:board board-2026 :city city :from p1 :to p2
                                :vehicle :vehicle/truck :truck-class :light :departure-hour-min peak-hm})
          midday-res (gh/route r {:board board-2026 :city city :from p1 :to p2
                                  :vehicle :vehicle/truck :truck-class :light :departure-hour-min open-hm})]
      (testing (str city ": peak-hour truck into ban polygon is rejected, never silently snapped")
        (is (= "vn_truck_ban" (:profile peak-res)))
        (is (contains? #{:snap-rejected :no-route} (:status peak-res)))
        (when (= :snap-rejected (:status peak-res))
          (is (> (double (:snap-distance-m peak-res)) 50.0))))

      (testing (str city ": same pair at 11:00 succeeds")
        (is (= :ok (:status midday-res)))
        (is (= "vn_truck" (:profile midday-res)))))))

(deftest property-tests-forbidden-roads-determinism-and-lower-bound-both-cities
  (doseq [city (:cities loaded-ext)]
    (let [r (get @routers-atom city)
          ward-names (raddr/wards-for-city wards city)
          pairs (for [i (range (count ward-names))
                      j (range (count ward-names))
                      :when (not= i j)]
                  [(raddr/ward->point wards {:province (first (nth ward-names i))
                                             :ward (second (nth ward-names i))})
                   (raddr/ward->point wards {:province (first (nth ward-names j))
                                             :ward (second (nth ward-names j))})])
          sample-pairs (take 30 pairs)]

      (testing (str city " Property 1: no vn_truck route uses SERVICE or LIVING_STREET road classes")
        (let [truck-results (mapv (fn [[a b]]
                                    (gh/route r {:board board-2026 :city city :from a :to b
                                                 :vehicle :vehicle/truck :departure-hour-min [11 0]}))
                                  sample-pairs)
              ok-results (filter #(= :ok (:status %)) truck-results)]
          (is (pos? (count ok-results)))
          (doseq [res ok-results]
            (is (not (some #{"service" "living_street"} (:road-classes res)))
                (str "Forbidden road class in truck route: " (:road-classes res))))))

      (testing (str city " Property 2: determinism — same input returns identical distance and duration")
        (doseq [[a b] (take 15 sample-pairs)]
          (let [r1 (gh/route r {:board board-2026 :city city :from a :to b
                                :vehicle :vehicle/motorbike :departure-hour-min [8 0]})
                r2 (gh/route r {:board board-2026 :city city :from a :to b
                                :vehicle :vehicle/motorbike :departure-hour-min [8 0]})]
            (is (= (:status r1) (:status r2)))
            (is (= (:distance-m r1) (:distance-m r2)))
            (is (= (:duration-ms r1) (:duration-ms r2))))))

      (testing (str city " Property 3: route distance never beats geometric lower bound")
        (doseq [[a b] sample-pairs]
          (let [res (gh/route r {:board board-2026 :city city :from a :to b
                                 :vehicle :vehicle/motorbike :departure-hour-min [8 0]})]
            (when (= :ok (:status res))
              (let [hv (gh/haversine-m (:lat a) (:lon a) (:lat b) (:lon b))
                    snap-allowance (+ (double (:origin-snap-m res)) (double (:dest-snap-m res)) 5.0)]
                (is (>= (+ (double (:distance-m res)) snap-allowance) hv)
                    (str "Route beat geometric lower bound: dist=" (:distance-m res) " hv=" hv))))))))))

(deftest routing-demo-honours-flagged-vehicle-decision-and-city-promise-model
  (let [policy (:promise-policy loaded-ext)]
    (doseq [city (:cities loaded-ext)]
      (let [r (get @routers-atom city)
            route-calls (atom 0)
            route-fn (fn [req]
                       (swap! route-calls inc)
                       (gh/route r req))
            city-wards (mapv #(get wards %) (raddr/wards-for-city wards city))
            outside (first (filter (complement :in-ban-zone?) city-wards))
            inside (first (filter :in-ban-zone? city-wards))
            c-name (:display-city outside)
            flagged-order {:order-id "TEST-FLAG-ALLEY"
                           :city city
                           :promised-date "2026-07-07"
                           :from {:province c-name :ward (:display-ward outside)}
                           :to {:province c-name :ward (:display-ward inside)}
                           :chargeable-weight-g 120000
                           :actual-weight-g 120000
                           :dimensions {:length-cm 100 :width-cm 70 :height-cm 60}
                           :road-access :alley
                           :departure-hour-min [11 0]
                           :linehaul-km 10}
            bike-order {:order-id "TEST-BIKE-OK"
                        :city city
                        :promised-date "2026-07-05"
                        :from {:province c-name :ward (:display-ward outside)}
                        :to {:province c-name :ward (:display-ward inside)}
                        :chargeable-weight-g 4500
                        :actual-weight-g 4500
                        :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
                        :road-access :alley
                        :departure-hour-min [7 30]
                        :linehaul-km 4}]
        (testing (str city ": flagged order skips routing and attaches no delivery promise")
          (reset! route-calls 0)
          (let [res (rdemo/evaluate-sample-order route-fn wards board-2026 policy city flagged-order)]
            (is (= :flag (get-in res [:fit :decision])))
            (is (zero? @route-calls))
            (is (nil? (:route-res res)))
            (is (nil? (get-in res [:enriched :last-mile-promise])))))

        (testing (str city ": assigned order uses city-calibrated promise model")
          (reset! route-calls 0)
          (let [res (rdemo/evaluate-sample-order route-fn wards board-2026 policy city bike-order)
                expected-model (rprom/city-promise-model policy city)
                prom (get-in res [:enriched :last-mile-promise])]
            (is (= :assign (get-in res [:fit :decision])))
            (is (= 1 @route-calls))
            (is (= :ok (get-in res [:route-res :status])))
            (is (= :city-model (:model-source prom)))
            (is (= (:slope expected-model) (:slope prom)))
            (is (= (:buffer-min expected-model) (:buffer-min prom)))))))))
