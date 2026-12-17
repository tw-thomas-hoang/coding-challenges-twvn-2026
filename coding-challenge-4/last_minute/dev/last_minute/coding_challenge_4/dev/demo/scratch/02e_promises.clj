;; Scene 2e: last-mile arrival-time promises, city calibration, and SLA rules.
;; Aliases:      -A:test (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02e-promises), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 1 second (calculations over data/ext/promise-policy.json)
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.02e-promises
  "Scene 2e arrival-promise scratchpad illustrating ADR 0004 (pure extension calculations beside baseline promises)."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-promise :as rprom]))

(comment
  ;; 1. RECALL: baseline promised-date rule and last-mile promise contract.
  ;; Baseline rule (../README.md:92):
  ;;   "The promised date is the pickup day plus the transit_days of the lane."
  ;; Extension invariant (src/last_minute/coding_challenge_4/ext/routing_promise.clj:13-14):
  ;;   "attach-last-mile-promise reports :last-mile-promise beside the brief's
  ;;    :promised-date and never alters :promised-date or baseline quote fields."
  {:fn       'rprom/compute-last-mile-promise
   :args     '[route-res policy city]
   :input    '{:status ":ok | :snap-rejected | :no-route" :duration-ms int}
   :output   '{:eta-min double :p50-eta-min double :p90-eta-min double :p95-eta-min double
               :slope double :buffer-min double :model-source ":city-model | :control"}
   :glossary {:eta    "estimated arrival time in minutes"
              :p90    "90th-percentile target (the policy aims for 9 in 10 trips on time; synthetic policy alone does not prove real-world coverage)"
              :slope  "multiplier on free-flow street minutes (base_min * slope + buffer_min)"
              :buffer "fixed handover and parking minutes added to every short urban leg"
              :sla    "Service Level Agreement: late-delivery grace window in minutes and credit in VND"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:fn rprom/compute-last-mile-promise, :args [route-res policy city], :input {...}, :output {...}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: inspect raw data/ext/promise-policy.json with clojure.core.
  (let [raw    (json/read-value (slurp "data/ext/promise-policy.json")
                                (json/object-mapper {:decode-key-fn true}))
        models (vals (:city_models raw))
        mults  (mapv (:multipliers raw) [:shortest_path :p50 :p80 :p90 :p95])]
    {:city-keys          (vec (sort (keys (:city_models raw))))
     :control            (:control raw)
     :slopes-positive?   (every? #(pos? (:slope %)) models)
     :buffers-nonneg?    (every? #(>= (:buffer_min %) 0) models)
     :mults-nondec?      (= mults (vec (sort mults)))
     :mixed-weight-sum   (reduce + 0.0 (map second (:mixed_hub_day_weights raw)))
     :sla                (:sla raw)})
  ;; => (baseline a283444, committed in bf8b2bd) {:city-keys [:Hà Nội :Hồ Chí Minh], :control {:slope 1.45, :buffer_min 11.2}, :slopes-positive? true, :buffers-nonneg? true, :mults-nondec? true, :mixed-weight-sum 1.0, :sla {:grace_min 10.0, :credit_vnd 15000}}

  ;; Display the raw city models and the four synthetic traffic regimes.
  (let [raw (json/read-value (slurp "data/ext/promise-policy.json")
                             (json/object-mapper {:decode-key-fn true}))]
    {:city-models (:city_models raw)
     ;; sorted-map = immutable red-black tree map kept in key order (unlike hash-map's unspecified order).
     ;;   C#: ImmutableSortedDictionary<K,V> / SortedDictionary<K,V>.  Go: no built-in sorted map; sort slices.Collect(maps.Keys(m)).
     :regimes     (into (sorted-map) (:regimes raw))})
  ;; => (baseline a283444, committed in bf8b2bd) {:city-models {:Hà Nội {:slope 2.2, :buffer_min 7.0}, :Hồ Chí Minh {:slope 2.05, :buffer_min 8.1}}, :regimes {:ban_window {:median_mult 1.65, :sigma 0.22, :add_min 11.5}, :normal {:median_mult 1.28, :sigma 0.18, :add_min 2.0}, :rain {:median_mult 1.58, :sigma 0.28, :add_min 5.0}, :rush_hour {:median_mult 1.78, :sigma 0.26, :add_min 3.5}}}

  ;; 3. PICK ONE ROW: apply the displayed Hà Nội model to a synthetic 6-minute (360,000 ms) urban leg.
  ;; same data, same REPL, now the production function
  ;; Why: synthetic 6-minute input (not sampled GPS telemetry) highlights how fixed handover buffer dominates short legs.
  ;; Prediction: 6.0 * 2.20 + 7.0 = 20.2 min target (:city-model); pure multiplier without buffer gives 12.2 min.
  (let [ppol (ext-data/load-promise-policy "data/ext")
        leg6 {:status :ok :duration-ms 360000}]
    {:hanoi-model     (select-keys (rprom/compute-last-mile-promise leg6 ppol "Hà Nội")
                                   [:base-route-min :eta-min :p50-eta-min :p90-eta-min :model-source])
     :pure-multiplier (select-keys (rprom/compute-last-mile-promise leg6 ppol)
                                   [:base-route-min :eta-min :multiplier])})
  ;; => (baseline a283444, committed in bf8b2bd) {:hanoi-model {:base-route-min 6.0, :eta-min 20.2, :p50-eta-min 14.6, :p90-eta-min 20.2, :model-source :city-model}, :pure-multiplier {:base-route-min 6.0, :eta-min 12.2, :multiplier 2.04}}

  ;; 4. CHANGE ONE THING: pass an uncalibrated city ("Đà Nẵng") and a rejected street route.
  ;; Prediction: Đà Nẵng falls back to :control (6.0 * 1.45 + 11.2 = 19.9 min); rejected route returns nil.
  (let [ppol (ext-data/load-promise-policy "data/ext")
        leg6 {:status :ok :duration-ms 360000}]
    {:danang-control (select-keys (rprom/compute-last-mile-promise leg6 ppol "Đà Nẵng")
                                  [:eta-min :slope :buffer-min :model-source])
     :rejected-route (rprom/compute-last-mile-promise {:status :snap-rejected} ppol "Hà Nội")})
  ;; => (baseline a283444, committed in bf8b2bd) {:danang-control {:eta-min 19.9, :slope 1.45, :buffer-min 11.2, :model-source :control}, :rejected-route nil}

  ;; 5. NOT SHOWN: live courier GPS telemetry or nightly delivery-outcome learning (regimes here are synthetic simulations).
  )
