(ns last-minute.coding-challenge-4.ext-routing-demo-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-demo :as rdemo]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [org.openstreetmap.osmosis.osmbinary Fileformat$BlobHeader Osmformat$HeaderBlock]))

;; Loading the spike must compile its fixtures without importing maps or running measurements.
(with-redefs [gh/open-router! (fn [_] (throw (ex-info "Benchmark load opened a router" {})))]
  (load-file "dev/spikes/routing-inprocess-and-cache/bench_routing.clj"))

(def ^:private fixture-inputs (ns-resolve 'bench-routing 'fixture-inputs))

(defn- with-temp-dir [f]
  (let [dir (.toFile (Files/createTempDirectory "routing-demo-test-" (make-array FileAttribute 0)))]
    (try
      (f dir)
      (finally
        (doseq [file (reverse (file-seq dir))]
          (io/delete-file file))))))

(deftest extract-selection-and-persisted-graph-identity
  (with-temp-dir
    (fn [dir]
      (let [full (io/file dir "vietnam-261209.osm.pbf")
            slice (io/file dir "hanoi-center.osm.pbf")
            custom (io/file dir "custom.osm.pbf")
            ban-area {:ban-zone-id "test_ban" :ring [[0.0 0.0] [1.0 0.0] [1.0 1.0] [0.0 0.0]]}
            options {:map-cache-dir (str dir) :osm-pbf nil}
            cache-for (fn [pbf area]
                        (rdemo/graph-cache-dir {:osm-pbf pbf :ban-area area
                                               :cache-root (str (io/file dir "graphs"))
                                               :cache-name "hanoi-demo"}))]
        (is (nil? (rdemo/resolve-pbf-for-slug "hanoi" options)))
        (spit full "same map bytes")
        (is (= (str full) (rdemo/resolve-pbf-for-slug "hanoi" options)))
        (let [full-cache (cache-for (rdemo/resolve-pbf-for-slug "hanoi" options) ban-area)]
          (spit slice "same map bytes")
          (is (= (str slice) (rdemo/resolve-pbf-for-slug "hanoi" options)))
          (let [slice-cache (cache-for (rdemo/resolve-pbf-for-slug "hanoi" options) ban-area)]
            (spit custom "same map bytes")
            (let [selected (rdemo/resolve-pbf-for-slug "hanoi" (assoc options :osm-pbf (str custom)))
                  custom-cache (cache-for selected ban-area)]
              (is (= (str custom) selected))
              (is (not= full-cache slice-cache))
              (is (not= slice-cache custom-cache))
              (is (not= full-cache custom-cache))
              (is (= custom-cache (cache-for selected ban-area)))
              (is (= custom-cache (cache-for (io/file dir "." "custom.osm.pbf") ban-area)))
              (is (= custom-cache (cache-for selected (into (array-map) (reverse (seq ban-area))))))
              (is (= custom-cache (cache-for selected (assoc ban-area :decision-number "new-decision"))))
              (is (not= custom-cache (cache-for selected (assoc ban-area :ban-zone-id "other_ban"))))
              (is (not= custom-cache (cache-for selected (assoc-in ban-area [:ring 1 0] 2.0))))
              (spit custom "changed map bytes with a new length")
              (let [resized-cache (cache-for selected ban-area)]
                (is (not= custom-cache resized-cache))
                (is (.setLastModified custom (+ 10000 (.lastModified custom))))
                (is (not= resized-cache (cache-for selected ban-area)))))))
        (testing "a directory is not a selected extract"
          (is (= (str slice) (rdemo/resolve-pbf-for-slug "hanoi" (assoc options :osm-pbf (str dir))))))))))

(deftest persisted-graph-identity-tracks-profile-source
  (with-temp-dir
    (fn [dir]
      (let [pbf (io/file dir "extract.osm.pbf")
            adapter (io/file dir "routing_graphhopper.clj")
            options {:osm-pbf (str pbf) :ban-area {:ring [[0 0] [1 0] [1 1] [0 0]]}
                     :cache-root (str dir)}]
        (spit pbf "extract")
        (spit adapter "profile configuration one")
        (with-redefs [io/resource (fn [_] (.toURL (.toURI adapter)))]
          (let [before (rdemo/graph-cache-dir options)]
            (is (= before (rdemo/graph-cache-dir options)))
            (spit adapter "profile configuration two")
            (is (not= before (rdemo/graph-cache-dir options)))))))))

(deftest benchmark-fixtures-use-selected-city-and-dated-routing-policy
  (doseq [[slug city] [["hanoi" "hà nội"] ["hcmc" "hồ chí minh"]]]
    (let [{:keys [pairs orders board ban-area] :as fixtures} (fixture-inputs {:city-slug slug})
          truck-orders (filter #(= :vehicle/truck (:vehicle %)) orders)
          bike-orders (filter #(= :vehicle/motorbike (:vehicle %)) orders)
          peak-hours #{[7 30] [17 30]}
          peak-trucks (filter #(contains? peak-hours (:departure-hour-min %)) truck-orders)
          open-trucks (filter #(= [11 0] (:departure-hour-min %)) truck-orders)
          evening-trucks (filter #(= [19 45] (:departure-hour-min %)) truck-orders)]
      (is (= city (:city fixtures)))
      (is (= city (:city ban-area)))
      (is (= slug (:city-slug ban-area)))
      (is (= 50 (count pairs)))
      (is (= 1000 (count orders)))
      (is (= fixtures (fixture-inputs {:city-slug slug})))
      (is (every? #(= :ok (get-in % [:from :status]) (get-in % [:to :status])) (concat pairs orders)))
      (is (every? #(= city (first (:ward-key %))) (mapcat (juxt :from :to) (concat pairs orders))))
      (is (every? #(not= (get-in % [:from :ward-key]) (get-in % [:to :ward-key])) pairs))
      (is (every? #(and (= city (:city %)) (= board (:board %)) (= :light (:truck-class %))) orders))
      (is (seq peak-trucks))
      (is (every? #(and (= "vn_truck_ban" (:profile %)) (= :peak-ban (:time-bucket %))) peak-trucks))
      (is (seq open-trucks))
      (is (every? #(and (= "vn_truck" (:profile %)) (= :open (:time-bucket %))) open-trucks))
      (is (seq evening-trucks))
      (is (every? #(if (= slug "hcmc")
                     (and (= "vn_truck_ban" (:profile %)) (= :peak-ban (:time-bucket %)))
                     (and (= "vn_truck" (:profile %)) (= :open (:time-bucket %))))
                  evening-trucks))
      (is (seq bike-orders))
      (is (every? #(and (= "vn_motorbike" (:profile %)) (= :open (:time-bucket %))) bike-orders))))
  (testing "effective dates select the correct ban decision"
    (let [early (:ban-area (fixture-inputs {:city-slug "hcmc" :date "2018-08-01"}))
          late (:ban-area (fixture-inputs {:city-slug "hcmc" :date "2026-07-05"}))]
      (is (= "23/2018/QĐ-UBND" (:decision-number early)))
      (is (= "23/2019/QĐ-UBND" (:decision-number late)))))
  (testing "missing city/date policy is an input error"
    (is (thrown? clojure.lang.ExceptionInfo (fixture-inputs {:city-slug "unknown-city"})))
    (is (thrown? clojure.lang.ExceptionInfo (fixture-inputs {:date "2000-01-01"})))))

(deftest fixture-generation-rejects-one-ward-before-pair-sampling
  (let [loaded (ext-data/load-ext-data "data/ext")
        one-ward (into {} (take 1 (:wards loaded)))]
    (with-redefs [ext-data/load-ext-data (fn [_] (assoc loaded :wards one-ward))]
      (is (thrown? clojure.lang.ExceptionInfo
                   (fixture-inputs {:city-slug (:city-slug (ext-data/truck-ban-area-on
                                                         loaded (first (ffirst one-ward)) "2026-07-05"))}))))))

(deftest osmosis-protobuf-header-roundtrip-succeeds
  (testing "osmosis-osm-binary can serialize and parse an OSM HeaderBlock under the pinned protobuf-java runtime"
    (let [header (-> (Osmformat$HeaderBlock/newBuilder)
                     (.setWritingprogram "cc4-routing-compat-test")
                     (.build))
          payload (.toByteArray header)
          parsed (Osmformat$HeaderBlock/parseFrom payload)
          blob-header (-> (Fileformat$BlobHeader/newBuilder)
                          (.setType "OSMHeader")
                          (.setDatasize (alength payload))
                          (.build))]
      (is (= "cc4-routing-compat-test" (.getWritingprogram parsed)))
      (is (= "OSMHeader" (.getType blob-header)))
      (is (= (alength payload) (.getDatasize blob-header))))))
