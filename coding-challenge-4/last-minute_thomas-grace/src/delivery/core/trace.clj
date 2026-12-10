(ns delivery.core.trace
  "Trace-fidelity verification and interactive REPL explain/tap> helpers.
   verify-trace-entry is a self-consistency check (it reuses the engine's own pricing
   and routing functions over the same rules data), not an independent differential oracle.
   Traces and quotes arrive as wire data (strings, longs, wire enum names); the
   wire->domain conversions for lanes, vehicles, reasons, statuses, dates, and weights
   happen here, at the parsing edge."
  (:require [delivery.core.dispatch :as dispatch]
            [delivery.core.domain :as domain]
            [delivery.core.pricing :as pricing]
            [delivery.core.routes :as routes]
            [delivery.core.temporal :as temporal])
  (:import [java.util HashMap]))

(set! *warn-on-reflection* true)

(def ^:private check->reason
  {"fuel_board_lookup" :reason/no-price-board
   "province_membership" :reason/unknown-province
   "pre_merger_district_required" :reason/missing-district
   "weight_pos_whole" :reason/bad-weight
   "dimensions_pos_whole" :reason/bad-dimensions
   "post_merger_old_ward_mapping" :reason/unknown-ward
   "post_merger_new_ward_mapping" :reason/unknown-new-address
   "depot_shortest_path" :reason/no-route
   "origin_hub_daily_capacity" :reason/too-heavy})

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

(defn- wire-hub->key
  "Converts one wire hub pair [\"motorbike\" \"hub name\"] from a trace into a HubKey."
  [[veh hname]]
  (domain/hub-key (domain/parse-vehicle veh) hname))

(defn verify-trace-entry
  "Recomputes the expected quote from a single wire trace entry using the engine's own
   functions and loaded rules. Returns nil on match, or an error map describing the
   discrepancy."
  [rules ^HashMap quote-by-line quote trace]
  (let [line-num (long (:line trace))
        oid (:order_id trace)]
    (cond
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

      (= (domain/parse-status (:status trace)) :status/rejected)
      (let [reason (domain/parse-reason (:reason trace))
            chk (:fired_check trace)
            expected (pricing/rejected-quote oid reason false)]
        (cond
          (not= (get check->reason chk) reason)
          {:line line-num :err :check-reason-mismatch :check chk :reason reason}

          (not= expected quote)
          {:line line-num :err :rejected-quote-mismatch :expected expected :actual quote}

          (= reason :reason/too-heavy)
          (let [cb (temporal/board-on-or-before (:cap-boards rules) (temporal/parse-date (:created_at trace)))
                cap-g (dispatch/daily-capacity-g cb (wire-hub->key (:hub trace)))]
            (when (or (not= (str (:effective_from cb)) (:order_capacity_board_date trace))
                      (not= (long (:grams cap-g)) (long (get-in trace [:detail :cap_g])))
                      (<= (long (:chargeable_g trace)) (long (:grams cap-g))))
              {:line line-num :err :too-heavy-board-mismatch :trace trace :cap-g cap-g}))

          :else nil))

      (= (domain/parse-status (:status trace)) :status/quoted)
      (let [created-at (temporal/parse-date (:created_at trace))
            post-roads? (boolean (:post_roads trace))
            lane (domain/parse-lane (:lane trace))
            chargeable-g (domain/weight-grams (long (:chargeable_g trace)))
            fuel-board (temporal/board-on-or-before (:fuel-boards rules) created-at)
            order-cb (temporal/board-on-or-before (:cap-boards rules) created-at)
            pickup-date (temporal/parse-date (:pickup_date trace))
            pickup-cb (temporal/board-on-or-before (:cap-boards rules) pickup-date)
            route-err
            (when post-roads?
              (let [path (:shortest_path trace)
                    depots (:depots trace)
                    dist-km (long (:distance_km trace))
                    sum-km (path-edge-sum (get-in rules [:roads :adj]) path)
                    opt (routes/shortest-route (:roads rules) (:from depots) (:to depots))
                    opt-km (some-> (first opt) :km)]
                (when (or (not= (first path) (:from depots))
                          (not= (peek path) (:to depots))
                          (not= sum-km dist-km)
                          (not= opt-km dist-km))
                  {:line line-num :err :route-mismatch :path path :dist dist-km :sum sum-km :opt opt})))
            dist (when post-roads? (domain/distance-km (long (:distance_km trace))))
            vehicle (pricing/choose-vehicle rules lane dist post-roads?)
            extra-days (pricing/extra-transit-days rules dist post-roads?)
            base (pricing/compute-base-fee (:fees rules) lane chargeable-g)
            sbd (pricing/compute-fuel-surcharge (:fees rules) fuel-board vehicle base)
            total (pricing/compute-total base (:surcharge sbd))
            lane-transit (long (:transit_days (get-in rules [:fees :lanes lane])))
            promised (str (temporal/plus-days pickup-date (+ lane-transit extra-days)))
            recomputed {:order_id oid
                        :status (domain/status-name :status/quoted)
                        :lane (domain/lane-name lane)
                        :chargeable_g (long (:grams chargeable-g))
                        :base (long (:vnd base))
                        :surcharge (long (:vnd (:surcharge sbd)))
                        :total (long (:vnd total))
                        :distance_km (:distance_km trace)
                        :pickup_date (:pickup_date trace)
                        :promised_date promised
                        :duplicate false
                        :reason nil}
            slipped (:slipped_days trace)
            slip-err
            (let [n-slips (count slipped)
                  expected-pickup (str (temporal/plus-days created-at n-slips))]
              (if (not= expected-pickup (:pickup_date trace))
                {:line line-num :err :slip-count-pickup-mismatch :expected expected-pickup :got (:pickup_date trace)}
                (loop [i 0]
                  (if (>= i n-slips)
                    nil
                    (let [s (nth slipped i)
                          exp-d (temporal/plus-days created-at i)
                          scb (temporal/board-on-or-before (:cap-boards rules) exp-d)
                          scap (long (:grams (dispatch/daily-capacity-g scb (wire-hub->key (:hub s)))))]
                      (if (or (not= (:date s) (str exp-d))
                              (not= (:cap_board_date s) (str (:effective_from scb)))
                              (not= (long (:cap_g s)) scap)
                              (<= (+ (long (:used_g s)) (long (:grams chargeable-g))) scap))
                        {:line line-num :err :slipped-day-invalid :index i :slip s :scap scap}
                        (recur (inc i))))))))
            pcap (long (:grams (dispatch/daily-capacity-g pickup-cb (wire-hub->key (:hub trace)))))
            hub-err
            (when (or (not= (str (:effective_from fuel-board)) (:fuel_board_date trace))
                      (not= (str (:effective_from order-cb)) (:order_capacity_board_date trace))
                      (not= (str (:effective_from pickup-cb)) (:pickup_capacity_board_date trace))
                      (not= (long (:hub_cap_g trace)) pcap)
                      (not= (+ (long (:hub_used_before_g trace)) (long (:grams chargeable-g)))
                            (long (:hub_used_after_g trace)))
                      (> (long (:hub_used_after_g trace)) pcap)
                      (not= vehicle (domain/parse-vehicle (:vehicle trace))))
              {:line line-num :err :board-or-hub-mismatch :trace trace :pcap pcap})]
        (or route-err
            slip-err
            hub-err
            (when (not= recomputed quote)
              {:line line-num :err :quote-mismatch :recomputed recomputed :actual quote})))

      :else
      {:line line-num :err :unknown-status :status (:status trace)})))

(defn explain-orders
  "Runs a small batch of parsed orders (delivery.core.normalize/parse-order) in memory
   and returns [{:quote q :trace tr} ...]."
  [rules orders]
  (let [state (dispatch/make-stream-state)]
    (loop [rem orders
           line-num (long 1)
           acc (transient [])]
      (if (empty? rem)
        (persistent! acc)
        (let [o (first rem)
              [q tr] (dispatch/dispatch-stream-traced! rules state line-num o identity)]
          (recur (rest rem) (inc line-num) (conj! acc {:quote q :trace tr})))))))

(defn tap-traces!
  "Sends traces to Clojure's built-in tap> with Portal viewer metadata (also works with Clerk).
   Intended for small interactive slices (tap>'s bounded queue drops silently beyond 1024 items)."
  [explained]
  (let [traces (mapv :trace explained)]
    (tap> (with-meta traces {:portal.viewer/default :portal.viewer/table}))
    (doseq [tr traces]
      (tap> (with-meta tr {:portal.viewer/default :portal.viewer/inspector})))
    (count traces)))
