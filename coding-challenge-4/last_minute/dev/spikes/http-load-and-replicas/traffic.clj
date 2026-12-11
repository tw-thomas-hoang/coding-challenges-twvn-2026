;; Run from last_minute: clojure -J-Xmx2g -M dev/spikes/http-load-and-replicas/traffic.clj OUTPUT.json
(require '[clojure.java.io :as io] '[clojure.string :as str]
         '[jsonista.core :as json]
         '[last-minute.coding-challenge-4.shell.data :as data]
         '[last-minute.coding-challenge-4.shell.stream :as stream]
         '[last-minute.coding-challenge-4.core.normalize :as norm]
         '[last-minute.coding-challenge-4.core.pricing :as pricing]
         '[last-minute.coding-challenge-4.core.dispatch :as dispatch])
(import '[java.util.zip GZIPInputStream] '[java.security MessageDigest]
        '[java.time LocalDate] '[java.util HexFormat])

(defn sha256 [file]
  (let [d (MessageDigest/getInstance "SHA-256") b (byte-array 65536)]
    (with-open [in (io/input-stream file)]
      (loop [] (let [n (.read in b)] (when (pos? n) (.update d b 0 n) (recur)))))
    (.formatHex (HexFormat/of) (.digest d))))

(defn analyze [output]
  (let [start (System/nanoTime)
        rules (data/load-rules "../load/data")
        state (dispatch/make-stream-state rules)
        origins (java.util.HashMap.) dates (java.util.HashMap.) hubs (java.util.HashMap.)
        reasons (java.util.HashMap.) samples (java.util.ArrayList.)
        totals (long-array 5)
        bump! (fn [^java.util.HashMap m k] (.put m k (inc (long (or (.get m k) 0)))))
        http-rules (data/load-rules "../data")]
    (with-open [r (io/reader (GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz")))]
      (doseq [line (line-seq r)]
        (if (str/blank? line)
          (aset totals 4 (inc (aget totals 4)))
          (let [raw (stream/read-json-line line)
                order (norm/parse-order raw)
                _ (bump! origins (get-in raw [:from :province]))
                _ (bump! dates (:created_at raw))
                q (dispatch/dispatch-order! rules state order)]
            (aset totals 0 (inc (aget totals 0)))
            (cond
              (:duplicate q) (aset totals 1 (inc (aget totals 1)))
              (= "rejected" (:status q)) (do (aset totals 2 (inc (aget totals 2))) (bump! reasons (:reason q)))
              :else
              (let [e (pricing/evaluate-order rules order (:route-resolver state))
                    day (LocalDate/parse (:pickup_date q))
                    hub (pricing/hub-name-for-day rules (:vehicle e) (:origin-province e) (:post-merger? e) day)
                    key [(name (:vehicle e)) hub]]
                (aset totals 3 (inc (aget totals 3)))
                (bump! hubs key)
                (when (< (.size samples) 64)
                  (.add samples (select-keys raw [:order_id :created_at :weight_g :from :to :length_cm :width_cm :height_cm])))))))))
    (let [analysis-s (/ (- (System/nanoTime) start) 1e9)
          day (LocalDate/parse (first (sort (.keySet dates))))
          hub-rows (mapv (fn [[[vehicle hub] count]]
                           {:vehicle vehicle :hub hub :count count
                            :fixture_capacity_g (pricing/daily-capacity-g rules (keyword "vehicle" vehicle) hub day)
                            :capacity_g (pricing/daily-capacity-g http-rules (keyword "vehicle" vehicle) hub day)})
                         (sort-by (comp - val) hubs))
          pmax (/ (double (:count (first hub-rows))) (aget totals 3))
          bins [1 1 1 1 1 2 3 5 7 7 6 5 5 6 7 8 8 7 6 5 4 3 2 1]
          bin-sum (reduce + bins)
          hourly (mapv #(/ (double %) bin-sum) bins)
          ;; One minute receives 10x that hour's baseline; the other 59 preserve the hour's total.
          flash-hour 15 flash-factor 10.0
          avg (/ 1000000.0 86400)
          peak (* (/ 1000000.0 3600) (apply max hourly))
          rates (mapv (fn [r] {:reads_per_hold r :writes_per_hold 2
                               :average_hold_per_s avg :average_http_per_s (* avg (+ r 2))
                               :peak_hour_hold_per_s peak :peak_hour_http_per_s (* peak (+ r 2))
                               :flash_hold_per_s (* peak flash-factor)
                               :flash_http_per_s (* peak flash-factor (+ r 2))
                               :average_quote_per_s (* avg r 0.5)
                               :average_state_per_s (* avg r 0.5)}) [1 10 100])
          files (concat ["../load/orders-1m.jsonl.gz" "../data/capacity.json"]
                        (map #(str "../load/data/" %) ["capacity.json" "fees.json" "fuel-prices.json" "mapping.csv" "provinces.json" "regions.json" "roads.json"]))
          result {:schema_version 1 :input_sha256 (into (sorted-map) (map (fn [p] [p (sha256 p)]) files))
                  :versions {:clojure (clojure-version) :java (System/getProperty "java.version")
                             :vm (System/getProperty "java.vm.name") :jsonista "1.0.2" :malli "0.20.3"}
                  :analysis_seconds analysis-s
                  :counts {:raw_orders (aget totals 0) :duplicates (aget totals 1) :unique_rejected (aget totals 2)
                           :unique_dispatched (aget totals 3) :blank_lines (aget totals 4)}
                  :raw_origins (into (sorted-map) origins) :dates (into (sorted-map) dates)
                  :rejection_reasons (into (sorted-map) reasons)
                  :hubs hub-rows :quote_samples (vec samples)
                  :sampling {:holds "Independent categorical [vehicle,hub], probability=count/unique_dispatched; weight_g=1 for contention isolation, not fixture mass replay."
                             :quotes "Uniform cyclic first 64 unique valid fixture orders; not a frequency estimator."
                             :p_max pmax :inverse_p_max (/ 1.0 pmax)
                             :ceiling "If the busiest hub serves at most mu holds/s, total holds/s <= mu/p_max. No mu measured here; not a performance recommendation."}
                  :profile {:holds_per_day 1000000 :timezone "synthetic local day, no timestamp evidence"
                            :hourly_fractions hourly :hourly_integer_weights bins :hourly_weight_sum bin-sum
                            :flash {:hour flash-hour :minute 0 :multiplier flash-factor
                                    :other_minutes_multiplier (/ (- 60.0 flash-factor) 59.0)
                                    :normalization "Within hour 15 only: one minute x10, other 59 minutes x50/59; daily and hourly totals unchanged."}
                            :read_split "50:50 quote-preview/state. R=1 alternates quote then state on successive holds; even hold counts give exact 50:50."
                            :writes "Exactly POST hold then POST book for each successful hold; no retries/cancellations in rates."
                            :rates rates}}]
      (spit output (json/write-value-as-string result))
      (println (json/write-value-as-string (dissoc result :quote_samples :input_sha256))))))
(analyze (or (first *command-line-args*) (throw (ex-info "Pass a TMPDIR output JSON path" {}))))
