(ns last-minute.coding-challenge-4.ext.story-demo
  "End-to-end CLI demonstration of the five post-baseline extension capabilities:
  1. Messy Vietnamese address normalization (`ext.address-nlp`, deterministic + PII redaction)
  2. Real wards, vehicle-fit limits, dated truck bans, and optional GraphHopper OSM routing
  3. Calibrated per-city p90 delivery-promise model vs control (`ext.routing-promise`)
  4. Capacity holds over loopback Jetty 12 (16-shop last-room race + adversarial checks)
  5. Live rule-change rehearsal (temp JSON edit with zero code changes)

  Boundaries: orchestration and stdout reporting only (all actions); delegates domain logic
  to the respective `ext.*` and `core.*` namespaces. Loads cities, wards, sample addresses,
  ban polygons, and baseline policies from `data/ext/` with no hardcoded city names."
  (:require [clojure.java.io :as io]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [last-minute.coding-challenge-4.ext.routing-graphhopper :as gh]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net URI URLEncoder]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.time Duration]
           [java.util.concurrent CountDownLatch Executors Future]
           [java.util.concurrent.atomic AtomicLong]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (json/object-mapper {:decode-key-fn true}))

(defn- act-1-messy-addresses [data-dir ext-dir]
  (println "\n=== Act 1: Messy Vietnamese addresses -> structured order (free gazetteer + PII redaction) ===")
  (let [gaz (anlp/load-gazetteer data-dir ext-dir)
        eval-cases (json/read-value (slurp (io/file ext-dir "address-eval-set.json") :encoding "UTF-8") read-mapper)
        samples (take 2 eval-cases)]
    (doseq [s samples]
      (let [res (anlp/parse-deterministic gaz (:raw s))]
        (println (format "  redacted: %s" (:redacted-preview res)))
        (println (format "    -> province=%s | ward=%s | road=%s | confidence=%.2f | route=%s"
                         (:province (:address res)) (:ward (:address res))
                         (name (:road-access res)) (double (:confidence res)) (name (:route res))))))))

(defn- act-2-geography-and-vehicle-fit [ext-dir]
  (println "\n=== Act 2: Real Vietnamese wards, motorbike limits (20 kg, 50x40x50 cm), and dated truck bans ===")
  (let [loaded (ext-data/load-ext-data ext-dir)
        ward-table (:wards loaded)
        board (ext-data/vehicle-fit-board-on loaded "2026-07-05")
        cities (sort (distinct (map first (keys ward-table))))]
    (doseq [city cities]
      (let [wards (mapv #(get ward-table %) (raddr/wards-for-city ward-table city))
            outside (first (filter (complement :in-ban-zone?) wards))
            inside (first (filter :in-ban-zone? wards))
            ban-cfg (vf/city-ban-config board city)
            bike-dec (vf/decide-vehicle board {:city city :chargeable-weight-g 4500 :actual-weight-g 4500
                                               :dimensions {:length-cm 30 :width-cm 25 :height-cm 20}
                                               :road-access :alley :departure-hour-min [7 30]
                                               :in-ban-zone? true :linehaul-km 4})
            peak-dec (vf/decide-vehicle board {:city city :chargeable-weight-g 60000 :actual-weight-g 60000
                                               :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
                                               :road-access :main :departure-hour-min [7 30]
                                               :in-ban-zone? true :linehaul-km 6})
            mid-dec (vf/decide-vehicle board {:city city :chargeable-weight-g 60000 :actual-weight-g 60000
                                              :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
                                              :road-access :main :departure-hour-min [11 0]
                                              :in-ban-zone? true :linehaul-km 6})]
        (println (format "  City: %s (ban decision %s)" (:display-city outside) (:decision-number ban-cfg)))
        (println (format "    4.5 kg alley @ 07:30 -> %s (%s)" (name (:decision bike-dec)) (name (or (:vehicle bike-dec) (:reason bike-dec)))))
        (println (format "    60 kg ban-zone @ 07:30 -> %s (%s)" (name (:decision peak-dec)) (name (or (:vehicle peak-dec) (:reason peak-dec)))))
        (println (format "    60 kg ban-zone @ 11:00 -> %s (%s)" (name (:decision mid-dec)) (name (or (:vehicle mid-dec) (:reason mid-dec)))))
        (let [ban-area (ext-data/truck-ban-area-on loaded city "2026-07-05")
              slug (:city-slug ban-area)
              pbf-file (io/file ".map-cache" (str slug "-center.osm.pbf"))]
          (if (.isFile pbf-file)
            (let [router (gh/open-router! {:osm-pbf (.getPath pbf-file)
                                           :graph-cache-dir (str ".map-cache/gh-cache/" slug "-demo")
                                           :ban-area ban-area
                                           :snap-threshold-m 50.0})]
              (try
                (let [p-from {:lat (:lat outside) :lon (:lon outside)}
                      p-to {:lat (:lat inside) :lon (:lon inside)}
                      r-bike (gh/route router {:board board :city city :from p-from :to p-to
                                               :vehicle :vehicle/motorbike :departure-hour-min [7 30]})
                      r-peak (gh/route router {:board board :city city :from p-from :to p-to
                                               :vehicle :vehicle/truck :truck-class :light :departure-hour-min [7 30]})]
                  (println (format "    GraphHopper 11.1 OSM street route (%s -> %s): bike=%.2f km (%.1f min) | truck@07:30=%s (expected: peak ban blocks >50 m snap)"
                                   (:display-ward outside) (:display-ward inside)
                                   (/ (double (or (:distance-m r-bike) 0.0)) 1000.0)
                                   (/ (double (or (:duration-ms r-bike) 0.0)) 60000.0)
                                   (name (:status r-peak)))))
                (finally
                  (gh/close-router! router))))
            (println (format "    [OSM slice %s not cached; run `mise exec -- bb ext:fetch-osm` and slice with `dev/spikes/osm-city-extraction/rerun.sh` (see docs/reproduce.md) for live GraphHopper routing]"
                             (.getPath pbf-file)))))))))

(defn- act-3-delivery-promise [ext-dir]
  (println "\n=== Act 3: Delivery-promise target (p90 internal SLO, 10-min grace / 15,000 VND SLA) ===")
  (let [policy (ext-data/load-promise-policy ext-dir)
        ward-table (ext-data/load-wards-csv ext-dir)
        base-min 6.0
        ctrl (:control policy)]
    (println (format "  Control model (1-factor): %.2fx + %.1f min -> %.1f min promise on %.1f min base street leg"
                     (double (:slope ctrl)) (double (:buffer-min ctrl))
                     (+ (* (double (:slope ctrl)) base-min) (double (:buffer-min ctrl))) base-min))
    (doseq [city (sort (distinct (map first (keys ward-table))))]
      (let [m (rprom/city-promise-model policy city)
            p (rprom/compute-last-mile-promise {:status :ok :duration-ms (long (* base-min 60000.0))} policy city)]
        (println (format "  City %s joint-tuned p90: %.2fx + %.1f min -> %.1f min promise (SLA grace=%.0f min, credit=%d VND)"
                         city (double (:slope m)) (double (:buffer-min m))
                         (double (:eta-min p))
                         (double (get-in policy [:sla :grace-min]))
                         (long (get-in policy [:sla :credit-vnd]))))))))

(defn- act-4-capacity-holds-jetty [data-dir]
  (println "\n=== Act 4: Hardened capacity holds over Jetty 12 (last-room race + adversarial invariants) ===")
  (let [rules (data/load-rules data-dir)
        first-board (first (:boards (:capacity-index rules)))
        demo-day (str (:effective-from first-board))
        [demo-hub demo-cap] (first (:motorbike-g first-board))
        clock-s (AtomicLong. 1751241600)
        srv (http/start-server! rules {:port 0 :clock-fn #(.get clock-s)})
        base (str "http://127.0.0.1:" (:port srv))
        c (-> (HttpClient/newBuilder)
              (.version HttpClient$Version/HTTP_1_1)
              (.connectTimeout (Duration/ofSeconds 5))
              (.build))
        post! (fn [path m]
                (let [req (-> (HttpRequest/newBuilder (URI/create (str base path)))
                              (.timeout (Duration/ofSeconds 5))
                              (.header "Content-Type" "application/json")
                              (.POST (HttpRequest$BodyPublishers/ofString (json/write-value-as-string m)))
                              (.build))
                      ^HttpResponse resp (.send c req (HttpResponse$BodyHandlers/ofString))]
                  {:status (.statusCode resp)
                   :durability (.orElse (.firstValue (.headers resp) "X-Hold-Durability") "")
                   :body (json/read-value (.body resp) read-mapper)}))]
    (try
      ;; 16-shop last-room race
      (let [latch (CountDownLatch. 1)
            pool (Executors/newVirtualThreadPerTaskExecutor)
            futs (mapv (fn [i]
                         (.submit pool ^Callable
                                  (fn []
                                    (.await latch)
                                    (post! "/holds"
                                           {:hold_id (str "story-race-" i) :account_id (str "shop-" i)
                                            :vehicle "motorbike" :hub demo-hub :day demo-day :weight_g demo-cap}))))
                       (range 16))
            _ (.countDown latch)
            results (mapv #(.get ^Future %) futs)
            _ (.shutdown pool)
            winners (filter #(= 201 (:status %)) results)
            conflicts (filter #(= 409 (:status %)) results)
            st-req (-> (HttpRequest/newBuilder
                        (URI/create (str base "/hub-state?vehicle=motorbike&hub="
                                         (URLEncoder/encode ^String demo-hub "UTF-8") "&day=" demo-day)))
                       (.GET) (.build))
            st-body (json/read-value (.body (.send c st-req (HttpResponse$BodyHandlers/ofString))) read-mapper)
            ;; Adversarial checks
            r-clock (post! "/holds" {:hold_id "adv-clock" :account_id "shop-x" :vehicle "motorbike"
                                     :hub demo-hub :day demo-day :weight_g demo-cap :now_epoch_s 1759999999})
            r-date (post! "/holds" {:hold_id "adv-date" :account_id "shop-x" :vehicle "motorbike"
                                    :hub demo-hub :day (str "+0" demo-day) :weight_g 1000})
            r-dup (post! "/holds" {:hold_id (:hold_id (:body (first winners))) :account_id "shop-evil"
                                   :vehicle "motorbike" :hub demo-hub :day demo-day :weight_g 1000})
            r-rel (post! "/holds/release" {:hold_id "ghost-id" :vehicle "motorbike" :hub demo-hub :day demo-day})]
        (println (format "  16-shop last-room race (%d g on %s %s): winners=%d conflicts=%d remaining_g=%d durability=%s"
                         demo-cap demo-hub demo-day (count winners) (count conflicts)
                         (:remaining_g st-body) (:durability st-body)))
        (println (format "  Adversarial invariants: future-clock=%d (%s) | alias-date=%d | id-mismatch=%d (%s) | ghost-release=%d (%s)"
                         (:status r-clock) (:status (:body r-clock))
                         (:status r-date)
                         (:status r-dup) (:status (:body r-dup))
                         (:status r-rel) (:status (:body r-rel)))))
      (finally
        (http/stop-server! srv)))))

(defn- act-5-live-rule-change [ext-dir]
  (println "\n=== Act 5: Live 10-minute rule-change rehearsal (data edit, zero code edits) ===")
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-rule-change-" (make-array FileAttribute 0)))
        src-file (io/file ext-dir "vehicle-fit-boards.json")
        dst-file (io/file tmp-dir "vehicle-fit-boards.json")
        raw (json/read-value (slurp src-file :encoding "UTF-8") read-mapper)
        city (-> raw first :city_truck_bans keys first name)
        parcel {:city city :chargeable-weight-g 25000 :actual-weight-g 25000
                :dimensions {:length-cm 45 :width-cm 35 :height-cm 35}
                :road-access :main :departure-hour-min [11 0] :in-ban-zone? false :linehaul-km 5}
        before-board (temporal/board-on-or-before (ext-data/load-vehicle-fit-boards ext-dir)
                                                  (temporal/parse-date "2026-07-05"))
        before-dec (vf/decide-vehicle before-board parcel)
        ;; Raise motorbike cap from 20 kg to 30 kg in temp data file only
        updated (mapv (fn [b]
                        (-> b
                            (assoc-in [:vehicles :motorbike :max_chargeable_g] 30000)
                            (assoc-in [:vehicles :motorbike :max_actual_g] 30000)))
                      raw)]
    (try
      (spit dst-file (json/write-value-as-string updated))
      (let [after-board (temporal/board-on-or-before (ext-data/load-vehicle-fit-boards (.getPath tmp-dir))
                                                     (temporal/parse-date "2026-07-05"))
            after-dec (vf/decide-vehicle after-board parcel)]
        (println (format "  25 kg parcel before data edit (20 kg bike cap): %s" (name (:vehicle before-dec))))
        (println (format "  25 kg parcel after JSON edit  (30 kg bike cap): %s (zero code edits)" (name (:vehicle after-dec)))))
      (finally
        (.delete dst-file)
        (.delete tmp-dir)))))

(defn -main
  "Runs all five demonstration acts in sequence against `data-dir` (default `\"../data\"`)
  and `ext-dir` (default `\"data/ext\"`), prints results to stdout, and calls
  `shutdown-agents`. Side effects: reads optional OSM `.pbf` files from `.map-cache/` in
  Act 2, starts and stops a loopback Jetty 12 server in Act 4, and creates and deletes a
  temporary directory in Act 5."
  [& [data-dir ext-dir]]
  (let [d (or data-dir "../data")
        e (or ext-dir "data/ext")]
    (println "Coding Challenge 4 — Post-Baseline Extension Story (free data only, judged ./run.sh untouched)")
    (act-1-messy-addresses d e)
    (act-2-geography-and-vehicle-fit e)
    (act-3-delivery-promise e)
    (act-4-capacity-holds-jetty d)
    (act-5-live-rule-change e)
    (println "\nStory demo complete. Run `bb test:http`, `bb test:routing`, `bb test:address`, and `bb bench:load` to verify automated invariants and 1M SHA-256 parity.")
    (shutdown-agents)))
