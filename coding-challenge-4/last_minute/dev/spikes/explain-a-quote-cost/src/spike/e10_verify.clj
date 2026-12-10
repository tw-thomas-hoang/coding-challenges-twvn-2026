(ns spike.e10-verify
  (:require [charred.api :as charred]
            [clojure.java.io :as io]
            [spike.engine-e10 :as eng])
  (:import [java.io BufferedReader FileInputStream InputStreamReader]
           [java.nio.charset StandardCharsets]
           [java.time LocalDate]
           [java.util HashMap]))

(set! *warn-on-reflection* true)

(def ^:private check->reason
  {"fuel_board_lookup" "NO_PRICE_BOARD"
   "province_membership" "UNKNOWN_PROVINCE"
   "pre_merger_district_required" "MISSING_DISTRICT"
   "weight_pos_whole" "BAD_WEIGHT"
   "dimensions_pos_whole" "BAD_DIMENSIONS"
   "post_merger_old_ward_mapping" "UNKNOWN_WARD"
   "post_merger_new_ward_mapping" "UNKNOWN_NEW_ADDRESS"
   "depot_shortest_path" "NO_ROUTE"
   "origin_hub_daily_capacity" "TOO_HEAVY"})

(defn- path-edge-sum [adj path]
  (when (seq path)
    (loop [i 0
           acc (long 0)]
      (if (>= (inc i) (count path))
        acc
        (let [u (nth path i)
              v (nth path (inc i))
              edge (some (fn [[nb w]] (when (= nb v) w)) (get adj u))]
          (when edge
            (recur (inc i) (+ acc (long edge)))))))))

(defn recompute-and-verify-one
  "Trace-fidelity check: recomputes expected quote from trace + engine pricing/routing/date functions
   and loaded rules. Returns nil on match, or a map describing the mismatch."
  [rules ^HashMap quote-by-line quote trace]
  (let [line-num (long (:line trace))
        oid (:order_id trace)]
    (cond
      ;; Duplicate order
      (:duplicate trace)
      (let [orig-line (long (:duplicate_of_line trace))
            orig-q (.get quote-by-line orig-line)]
        (cond
          (nil? orig-q)
          {:line line-num :err :missing-original-line :duplicate_of_line orig-line}

          (not= (:order_id orig-q) oid)
          {:line line-num :err :dup-order-id-mismatch :orig (:order_id orig-q) :got oid}

          :else
          (let [expected (assoc orig-q :duplicate true)]
            (when (not= expected quote)
              {:line line-num :err :dup-quote-mismatch :expected expected :actual quote}))))

      ;; Rejected order
      (= (:status trace) "rejected")
      (let [reason (:reason trace)
            chk (:fired_check trace)
            expected (eng/rejected-quote oid reason false)]
        (cond
          (not= (get check->reason chk) reason)
          {:line line-num :err :check-reason-mismatch :check chk :reason reason}

          (not= expected quote)
          {:line line-num :err :rejected-quote-mismatch :expected expected :actual quote}

          (= reason "TOO_HEAVY")
          (let [cb (eng/lookup-vec-bsearch (:cap-boards rules) (:created_at trace))
                [veh hname] (:hub trace)
                cap-g (long (if (= veh "motorbike")
                              (get (:motorbike cb) hname)
                              (get (:truck cb) hname)))]
            (when (or (not= (:effective_from cb) (:order_capacity_board_date trace))
                      (not= cap-g (long (get-in trace [:detail :cap_g])))
                      (<= (long (:chargeable_g trace)) cap-g))
              {:line line-num :err :too-heavy-board-mismatch :trace trace :cap-g cap-g}))

          :else nil))

      ;; Quoted order
      (= (:status trace) "quoted")
      (let [created-at ^String (:created_at trace)
            merger-date ^String (:merger-date rules)
            post-roads? (boolean (:post_roads trace))
            lane (:lane trace)
            chargeable-g (long (:chargeable_g trace))
            fuel-board (eng/lookup-vec-bsearch (:fuel-boards rules) created-at)
            order-cb (eng/lookup-vec-bsearch (:cap-boards rules) created-at)
            pickup-date ^String (:pickup_date trace)
            pickup-cb (eng/lookup-vec-bsearch (:cap-boards rules) pickup-date)
            ;; Verify route if post-roads
            route-err
            (when post-roads?
              (let [path (:shortest_path trace)
                    depots (:depots trace)
                    dist-km (long (:distance_km trace))
                    sum-km (path-edge-sum (:adj (:roads rules)) path)
                    opt (eng/shortest-route (:roads rules) (:from depots) (:to depots))]
                (when (or (not= (first path) (:from depots))
                          (not= (peek path) (:to depots))
                          (not= sum-km dist-km)
                          (not= (long (first opt)) dist-km))
                  {:line line-num :err :route-mismatch :path path :dist dist-km :sum sum-km :opt opt})))
            ;; Verify pricing using engine's own pure functions
            dist-km (:distance_km trace)
            vehicle (eng/compute-vehicle rules lane dist-km post-roads?)
            extra-days (eng/compute-extra-days rules dist-km post-roads?)
            base (eng/compute-base (:fees rules) lane chargeable-g)
            sbd (eng/compute-surcharge-breakdown (:fees rules) fuel-board vehicle base)
            lane-transit (long (:transit_days (get-in rules [:fees :lanes lane])))
            promised (.toString (.plusDays (LocalDate/parse pickup-date) (+ lane-transit extra-days)))
            recomputed {:order_id oid
                        :status "quoted"
                        :lane lane
                        :chargeable_g chargeable-g
                        :base base
                        :surcharge (:surcharge sbd)
                        :total (:total sbd)
                        :distance_km dist-km
                        :pickup_date pickup-date
                        :promised_date promised
                        :duplicate false
                        :reason nil}
            ;; Verify slipped days chain + capacity boards
            slipped (:slipped_days trace)
            slip-err
            (let [start-d (LocalDate/parse created-at)
                  n-slips (count slipped)
                  expected-pickup (.toString (.plusDays start-d n-slips))]
              (if (not= expected-pickup pickup-date)
                {:line line-num :err :slip-count-pickup-mismatch :expected expected-pickup :got pickup-date}
                (loop [i 0]
                  (if (>= i n-slips)
                    nil
                    (let [s (nth slipped i)
                          exp-d (.toString (.plusDays start-d i))
                          scb (eng/lookup-vec-bsearch (:cap-boards rules) exp-d)
                          [sveh shname] (:hub s)
                          scap (long (if (= sveh "motorbike")
                                       (get (:motorbike scb) shname)
                                       (get (:truck scb) shname)))]
                      (if (or (not= (:date s) exp-d)
                              (not= (:cap_board_date s) (:effective_from scb))
                              (not= (long (:cap_g s)) scap)
                              (<= (+ (long (:used_g s)) chargeable-g) scap))
                        {:line line-num :err :slipped-day-invalid :index i :slip s :scap scap}
                        (recur (inc i))))))))
            ;; Verify pickup hub capacity & arithmetic
            [pveh phname] (:hub trace)
            pcap (long (if (= pveh "motorbike")
                         (get (:motorbike pickup-cb) phname)
                         (get (:truck pickup-cb) phname)))
            hub-err
            (when (or (not= (:effective_from fuel-board) (:fuel_board_date trace))
                      (not= (:effective_from order-cb) (:order_capacity_board_date trace))
                      (not= (:effective_from pickup-cb) (:pickup_capacity_board_date trace))
                      (not= (long (:hub_cap_g trace)) pcap)
                      (not= (+ (long (:hub_used_before_g trace)) chargeable-g)
                            (long (:hub_used_after_g trace)))
                      (> (long (:hub_used_after_g trace)) pcap)
                      (not= vehicle (:vehicle trace)))
              {:line line-num :err :board-or-hub-mismatch :trace trace :pcap pcap})]
        (or route-err
            slip-err
            hub-err
            (when (not= recomputed quote)
              {:line line-num :err :quote-mismatch :recomputed recomputed :actual quote})))

      :else
      {:line line-num :err :unknown-status :status (:status trace)})))

(defn verify-trace-stream! [data-dir quotes-path traces-path]
  (let [rules (eng/load-rules data-dir)
        quote-by-line (HashMap. 65536)
        counts (atom {:total 0 :mismatches 0 :quoted 0 :rejected 0 :duplicates 0
                      :dup-payload-changed 0 :slipped 0 :crossed-merger 0
                      :indirect-routes 0 :rejections-by-reason {}})
        samples (atom {:merger-slip nil :full-hub nil :dup-changed nil
                       :indirect-route nil :rejection nil})
        first-mismatches (atom [])]
    (with-open [qr (BufferedReader. (InputStreamReader. (FileInputStream. ^String quotes-path) StandardCharsets/UTF_8) 65536)
                tr (BufferedReader. (InputStreamReader. (FileInputStream. ^String traces-path) StandardCharsets/UTF_8) 65536)]
      (loop []
        (let [ql (.readLine qr)
              tl (.readLine tr)]
          (cond
            (and (nil? ql) (nil? tl)) :done
            (or (nil? ql) (nil? tl))
            (throw (ex-info "Quote and trace line counts differ" {:ql? (some? ql) :tl? (some? tl)}))
            :else
            (let [q (eng/jsonista-read ql)
                  t (eng/jsonista-read tl)
                  lnum (long (:line t))]
              (when (not (:duplicate t))
                (.put quote-by-line lnum q))
              (let [err (recompute-and-verify-one rules quote-by-line q t)]
                (when err
                  (swap! counts update :mismatches inc)
                  (when (< (count @first-mismatches) 5)
                    (swap! first-mismatches conj err))))
              (swap! counts update :total inc)
              (cond
                (:duplicate t)
                (do
                  (swap! counts update :duplicates inc)
                  (when (:payload_changed t)
                    (swap! counts update :dup-payload-changed inc)
                    (when (nil? (:dup-changed @samples))
                      (swap! samples assoc :dup-changed {:quote q :trace t}))))

                (= (:status t) "rejected")
                (do
                  (swap! counts update :rejected inc)
                  (swap! counts update-in [:rejections-by-reason (:reason t)] (fnil inc 0))
                  (when (and (nil? (:rejection @samples))
                             (= (:reason t) "TOO_HEAVY"))
                    (swap! samples assoc :rejection {:quote q :trace t}))
                  (when (nil? (:rejection-any @samples))
                    (swap! samples assoc :rejection-any {:quote q :trace t})))

                (= (:status t) "quoted")
                (do
                  (swap! counts update :quoted inc)
                  (when (seq (:slipped_days t))
                    (swap! counts update :slipped inc)
                    (if (:crossed_merger t)
                      (do
                        (swap! counts update :crossed-merger inc)
                        (when (nil? (:merger-slip @samples))
                          (swap! samples assoc :merger-slip {:quote q :trace t})))
                      (when (and (nil? (:full-hub @samples))
                                 (>= (count (:slipped_days t)) 1))
                        (swap! samples assoc :full-hub {:quote q :trace t}))))
                  (when (and (:shortest_path t) (>= (count (:shortest_path t)) 4))
                    (swap! counts update :indirect-routes inc)
                    (when (nil? (:indirect-route @samples))
                      (swap! samples assoc :indirect-route {:quote q :trace t})))))
              (recur))))))
    {:counts @counts
     :mismatches @first-mismatches
     :samples @samples}))

(defn check-worked-examples! [data-dir examples-path]
  (let [rules (eng/load-rules data-dir)
        blocks (charred/read-json (io/file examples-path) :key-fn keyword :bigdec true)
        mismatches (atom 0)
        demo-hits (atom {})]
    (doseq [{:keys [name orders expected]} blocks]
      (let [explained (eng/explain-orders rules orders)
            actual (mapv :quote explained)
            quote-by-line (HashMap.)]
        (when (not= actual expected)
          (throw (ex-info (str "Worked example mismatch: " name) {:expected expected :actual actual})))
        (doseq [{:keys [quote trace]} explained]
          (when (not (:duplicate trace))
            (.put quote-by-line (long (:line trace)) quote))
          (when-let [err (recompute-and-verify-one rules quote-by-line quote trace)]
            (swap! mismatches inc)
            (println "Worked example trace fidelity err:" name err))
          ;; Collect demo candidates from worked examples too
          (when (and (:crossed_merger trace) (seq (:slipped_days trace)) (nil? (:merger-slip @demo-hits)))
            (swap! demo-hits assoc :merger-slip {:source name :quote quote :trace trace}))
          (when (and (not (:crossed_merger trace)) (seq (:slipped_days trace)) (nil? (:full-hub @demo-hits)))
            (swap! demo-hits assoc :full-hub {:source name :quote quote :trace trace}))
          (when (and (:duplicate trace) (:payload_changed trace) (nil? (:dup-changed @demo-hits)))
            (swap! demo-hits assoc :dup-changed {:source name :quote quote :trace trace}))
          (when (and (:shortest_path trace) (>= (count (:shortest_path trace)) 3) (nil? (:indirect-route @demo-hits)))
            (swap! demo-hits assoc :indirect-route {:source name :quote quote :trace trace}))
          (when (and (= (:status trace) "rejected") (nil? (:rejection @demo-hits)))
            (swap! demo-hits assoc :rejection {:source name :quote quote :trace trace})))))
    {:blocks (count blocks) :trace-mismatches @mismatches :demo-hits @demo-hits}))

(defn -main [& [mode & args]]
  (case mode
    "worked"
    (let [[data-dir examples-path] args
          res (check-worked-examples! data-dir examples-path)]
      (println "=== WORKED EXAMPLES CHECK ===")
      (println "Blocks passed:" (:blocks res) "| trace-fidelity mismatches:" (:trace-mismatches res))
      (doseq [[k v] (:demo-hits res)]
        (println "\n-- Worked example candidate:" k "from" (:source v) "--")
        (println "TRACE:" (eng/jsonista-write (:trace v)))))

    "verify-stream"
    (let [[data-dir quotes-path traces-path] args
          t0 (System/nanoTime)
          res (verify-trace-stream! data-dir quotes-path traces-path)
          ms (/ (- (System/nanoTime) t0) 1e6)]
      (println "=== TRACE-FIDELITY STREAM VERIFICATION ===")
      (printf "Verified %d lines in %.1f ms | mismatches: %d\n"
              (:total (:counts res)) ms (:mismatches (:counts res)))
      (println "Counts:" (pr-str (:counts res)))
      (when (seq (:mismatches res))
        (println "First mismatches:" (pr-str (:mismatches res))))
      (doseq [[k v] (:samples res)]
        (when v
          (println "\n-- 1M sample:" k "--")
          (println "QUOTE:" (eng/jsonista-write (:quote v)))
          (println "TRACE:" (eng/jsonista-write (:trace v))))))))
