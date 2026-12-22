;; Reduces one load step to one JSON line and checks the capacity invariant.
;; Usage: bb check.clj <label-json> <k6-summary.json> <hubs.json> <day> <replica-base-url>...
;; Reads <replica>/metrics (already drained before the step) and <replica>/hub-state for
;; every hub. Invariant: for each hub on <day>, bookings acknowledged to the client and the
;; sum of confirmed grams across replicas both stay at or below the hub's capacity.
(require '[babashka.http-client :as http]
         '[cheshire.core :as json])

(let [[label-json summary-path hubs-path day & replicas] *command-line-args*
      label (json/parse-string label-json true)
      m (:metrics (json/parse-string (slurp summary-path) true))
      v (fn [k stat] (get-in m [k :values (keyword (name stat))]))
      sub (fn [k tag stat] (get-in m [(keyword (str (name k) "{" tag "}")) :values (keyword (name stat))]))
      hubs (:hubs (json/parse-string (slurp hubs-path) true))
      get-json (fn [url] (let [r (http/get url {:throw false})]
                           {:status (:status r)
                            :body (try (json/parse-string (:body r) true)
                                       (catch Exception _ nil))}))
      metrics (mapv #(:body (get-json (str % "/metrics"))) replicas)
      per-hub (for [h hubs :when (:capacity_g h)]
                (let [states (map #(get-json (str % "/hub-state?vehicle=" (:vehicle h)
                                                  "&hub=" (java.net.URLEncoder/encode ^String (:hub h) "UTF-8")
                                                  "&day=" day))
                                  replicas)
                      successes (filter #(= 200 (:status %)) states)
                      state-ok? (and (seq replicas)
                                     (= (or (:n label) (count replicas)) (count replicas))
                                     (if (= "hub" (:policy label))
                                       (and (= 1 (count successes))
                                            (every? #(or (= 200 (:status %))
                                                         (and (= 421 (:status %))
                                                              (= "hub_not_owned" (get-in % [:body :error]))))
                                                    states))
                                       (= (count replicas) (count successes)))
                                     (every? #(and (number? (get-in % [:body :effective_capacity_g]))
                                                   (number? (get-in % [:body :confirmed_g])))
                                             successes)
                                     (= 1 (count (set (map #(get-in % [:body :effective_capacity_g]) successes)))))
                      cap (when state-ok? (get-in (first successes) [:body :effective_capacity_g]))
                      confirmed (when state-ok? (reduce + (map #(get-in % [:body :confirmed_g]) successes)))
                      acked (long (or (sub :bench_booked_g (str "hub:" (:route_key h)) :count) 0))]
                  {:hub (:route_key h) :capacity_g cap :acked_g acked :confirmed_g confirmed
                   :owners (count (filter #(= 200 (:status %)) states))
                   :violated (or (not state-ok?) (> acked cap) (> confirmed cap))}))
      route (fn [r] (let [k (str "route:" r)]
                      {:p50 (sub :http_req_duration k :med) :p99 (sub :http_req_duration k "p(99)")
                       :p999 (sub :http_req_duration k "p(99.9)") :max (sub :http_req_duration k :max)
                       :count (sub :http_req_duration k :count)}))
      server-routes (apply merge-with (fn [a b] {:count (+ (:count a) (:count b))
                                                :p999_ms (max (:p999_ms a) (:p999_ms b))
                                                :max_ms (max (:max_ms a) (:max_ms b))
                                                :mean_ms (max (:mean_ms a) (:mean_ms b))})
                           (map :routes metrics))
      hub-cas (apply merge-with #(merge-with + %1 %2) (map :hubs metrics))
      interval-s (/ (double (apply max (map :interval_ms metrics))) 1000.0)
      server-reqs (reduce + (map :count (vals server-routes)))
      x (v :http_reqs :rate)
      w-ms (v :http_req_duration :avg)]
  (println
   (json/generate-string
    (merge label
           {:offered_orders_per_s (:orders label)
            :http_reqs (v :http_reqs :count) :http_rps x
            :iterations (long (or (v :iterations :count) 0))
            :dropped (long (or (v :dropped_iterations :count) 0))
            :unexpected (long (or (v :bench_unexpected :count) 0))
            :holds_201 (v :bench_hold_201 :count) :holds_409 (v :bench_hold_409 :count)
            :books_200 (v :bench_book_200 :count)
            :latency_ms {:avg w-ms :p50 (v :http_req_duration :med) :p99 (v :http_req_duration "p(99)")
                         :p999 (v :http_req_duration "p(99.9)") :max (v :http_req_duration :max)}
            :routes {:holds (route "holds") :book (route "book") :state (route "state") :quote (route "quote")}
            :little_in_flight (when (and x w-ms) (* x (/ w-ms 1000.0)))
            :server {:requests server-reqs :interval_s interval-s
                     :holds_p999_ms (get-in server-routes [(keyword "POST /holds") :p999_ms])
                     :state_p999_ms (get-in server-routes [(keyword "GET /hub-state") :p999_ms])
                     :quote_p999_ms (get-in server-routes [(keyword "POST /quote-preview") :p999_ms])
                     :cas (into (sorted-map) (filter (fn [[_ c]] (pos? (:commands c)))) hub-cas)}
            :invariant {:ok (not-any? :violated per-hub) :hubs (vec per-hub)}}))))
