(ns last-minute.coding-challenge-4.ext.routing-promise
  "Pure calculations for last-mile arrival-time promises, SLI/SLO/SLA evaluation,
  synthetic traffic-regime simulation, and linear+buffer promise calibration.

  Owns percentile and city-calibrated ETA calculation (`compute-last-mile-promise`,
  `attach-last-mile-promise`), hub-day error-budget and breach-credit evaluation
  (`evaluate-sli`, `evaluate-slo-and-sla`), deterministic synthetic trip generation
  (`simulate-regime-trips`), and model fitting/tuning (`fit-promise-model`,
  `apply-promise-model`, `evaluate-multi-seed`, `tune-promise-joint`). Leaves loading
  and validating `policy` from data/ext/promise-policy.json (via
  ext.data/load-promise-policy) and street routing to callers.

  Invariant: `attach-last-mile-promise` reports `:last-mile-promise` beside the
  brief's `:promised-date` and never alters `:promised-date` or baseline quote fields.

  Shared shapes:
  - Trip map: `{:base-min double :promised-min double :actual-min double}` (minutes;
    simulated trips also include `:regime` keyword)
  - Promise model: `{:slope double :buffer-min double}` where
    `promised-min = base-min * slope + buffer-min` (dimensionless slope, buffer in minutes)

  Units across this namespace: routing input `:duration-ms` in ms, all ETA/trip
  durations and buffers in minutes, rates in `[0.0, 1.0]`, SLA credits in VND."
  (:require [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.util Arrays Random]))

(set! *warn-on-reflection* true)

(defn- round-1dp ^double [^double x]
  (/ (double (Math/round (* x 10.0))) 10.0))

;; 0-indexed floor(p * n) quantile clamped to n - 1; caller must pre-sort `sorted-vals` ascending.
(defn- percentile-sorted ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(defn city-promise-model
  "Returns `{:slope double :buffer-min double :source kw}` for `city` in `policy`
  after normalizing `city` via core.normalize/normalize-name, falling back to
  `:control` when `city` is nil, normalizes to empty, or is absent from `:city-models`.

  `:buffer-min` is in minutes and `:source` is `:city-model` or `:control`. Throws
  ex-info (`{:city :normalized-city}`) when neither a matching city model nor
  `:control` exists in `policy`."
  [policy city]
  (let [nc (when (some? city) (norm/normalize-name city))
        city-m (when (seq nc) (get-in policy [:city-models nc]))
        chosen (or city-m (:control policy))]
    (when-not chosen
      (throw (ex-info "Promise policy missing both matching city model and :control"
                      {:city city :normalized-city nc})))
    {:slope (double (:slope chosen))
     :buffer-min (double (:buffer-min chosen))
     :source (if city-m :city-model :control)}))

(defn compute-last-mile-promise
  "Computes last-mile ETA promises in minutes (rounded to 1 decimal place) from
  `route-res` (`{:status :ok :duration-ms ...}`) and `policy` (loaded from
  data/ext/promise-policy.json). Returns nil when `(:status route-res)` is not `:ok`.

  2-arity multiplies `base-min = duration-ms / 60000.0` by `(:percentile policy)` in
  `:multipliers` and returns `{:percentile :multiplier :base-route-min :eta-min
  :p50-eta-min :p90-eta-min :p95-eta-min}`. Throws ex-info when `:percentile` is
  missing from `:multipliers`; throws NullPointerException if `:p50`, `:p90`, or
  `:p95` is missing from `:multipliers`.

  3-arity applies `(city-promise-model policy city)` (`p90-raw = base-min * slope + buffer-min`)
  and scales `:p50-eta-min`, `:p90-eta-min`, `:p95-eta-min`, and `:eta-min` consistently
  from `p90-raw` via `(/ (get multipliers p) (get multipliers :p90))`, adding `:slope`,
  `:buffer-min`, and `:model-source` (`:city-model` or `:control`)."
  ([route-res {:keys [percentile multipliers]}]
   (when (= :ok (:status route-res))
     (let [base-min (/ (double (:duration-ms route-res)) 60000.0)
           mult (double (or (get multipliers percentile)
                            (throw (ex-info (str "Unknown ETA percentile: " percentile)
                                            {:percentile percentile}))))
           p50-mult (double (get multipliers :p50))
           p90-mult (double (get multipliers :p90))
           p95-mult (double (get multipliers :p95))]
       {:percentile percentile
        :multiplier mult
        :base-route-min (round-1dp base-min)
        :eta-min (round-1dp (* base-min mult))
        :p50-eta-min (round-1dp (* base-min p50-mult))
        :p90-eta-min (round-1dp (* base-min p90-mult))
        :p95-eta-min (round-1dp (* base-min p95-mult))})))
  ([route-res policy city]
   (when-let [base-prom (compute-last-mile-promise route-res policy)]
     (let [base-min (/ (double (:duration-ms route-res)) 60000.0)
           {:keys [slope buffer-min source]} (city-promise-model policy city)
           multipliers (:multipliers policy)
           p90-mult (double (get multipliers :p90))
           p90-raw (+ (* base-min (double slope)) (double buffer-min))
           scale (fn [p] (round-1dp (* p90-raw (/ (double (get multipliers p)) p90-mult))))]
       (assoc base-prom
              :slope slope
              :buffer-min buffer-min
              :model-source source
              :eta-min (scale (:percentile policy))
              :p50-eta-min (scale :p50)
              :p90-eta-min (scale :p90)
              :p95-eta-min (scale :p95))))))

(defn attach-last-mile-promise
  "Returns `quote-map` with `:last-mile-promise` set to `(compute-last-mile-promise
  route-res policy)` (or the 3-arity city-calibrated form when `city` is provided).

  Preserves `:promised-date` and every key in `quote-map` other than `:last-mile-promise`
  (which is overwritten with the computed map, or `nil` when `route-res` is not `:ok`)."
  ([quote-map route-res policy]
   (assoc quote-map :last-mile-promise (compute-last-mile-promise route-res policy)))
  ([quote-map route-res policy city]
   (assoc quote-map :last-mile-promise (compute-last-mile-promise route-res policy city))))

(defn evaluate-sli
  "Evaluates the last-mile Service Level Indicator (fraction of trips with
  `actual-min <= promised-min`) over `trips` (collection of maps with `:promised-min`
  and `:actual-min` in minutes).

  Returns `{:total-trips :on-time-count :late-count :sli-on-time-rate :late-rate
  :mean-promise-min :mean-actual-min :mean-slack-early-min :mean-late-min
  :p90-late-min}`. Rates are unrounded ratios in `[0.0, 1.0]`; minute averages and
  `:p90-late-min` are rounded to 1 decimal place. `:mean-slack-early-min` averages
  `(promised-min - actual-min)` across on-time trips only; `:mean-late-min` and
  `:p90-late-min` cover late trips only (`0.0` when none). Empty `trips` returns
  zeroed counts and `0.0` metrics."
  [trips]
  (let [n (count trips)]
    (if (zero? n)
      {:total-trips 0 :on-time-count 0 :late-count 0
       :sli-on-time-rate 0.0 :late-rate 0.0
       :mean-promise-min 0.0 :mean-actual-min 0.0
       :mean-slack-early-min 0.0 :mean-late-min 0.0 :p90-late-min 0.0}
      (let [earlies (java.util.ArrayList.)
            lates (java.util.ArrayList.)
            sum-p (volatile! 0.0)
            sum-a (volatile! 0.0)]
        (doseq [{:keys [promised-min actual-min]} trips]
          (let [p (double promised-min)
                a (double actual-min)]
            (vswap! sum-p + p)
            (vswap! sum-a + a)
            (if (<= a p)
              (.add earlies (- p a))
              (.add lates (- a p)))))
        (let [on-time (.size earlies)
              late (.size lates)
              mean-list (fn [^java.util.ArrayList xs]
                          (if (zero? (.size xs))
                            0.0
                            (loop [i 0 acc 0.0]
                              (if (< i (.size xs))
                                (recur (inc i) (+ acc (double (.get xs i))))
                                (/ acc (double (.size xs)))))))
              late-arr (double-array late)
              _ (dotimes [i late] (aset late-arr i (double (.get lates i))))
              _ (Arrays/sort late-arr)]
          {:total-trips n
           :on-time-count on-time
           :late-count late
           :sli-on-time-rate (/ (double on-time) (double n))
           :late-rate (/ (double late) (double n))
           :mean-promise-min (round-1dp (/ (double @sum-p) (double n)))
           :mean-actual-min (round-1dp (/ (double @sum-a) (double n)))
           :mean-slack-early-min (round-1dp (mean-list earlies))
           :mean-late-min (round-1dp (mean-list lates))
           :p90-late-min (round-1dp (percentile-sorted late-arr 0.90))})))))

(defn evaluate-slo-and-sla
  "Extends `(evaluate-sli trips)` with internal SLO error-budget metrics and
  customer-facing SLA breach-credit projections for a hub day.

  Option map keys:
  - `:hub-day-orders` long (default `1000`)
  - `:slo-target`     ratio in `[0.0, 1.0]` (default `0.90`)
  - `:sla-grace-min`  required double, minutes beyond `:promised-min` before an SLA
                      breach counts (`actual-min > promised-min + sla-grace-min`)
  - `:sla-credit-vnd` required long, VND credited per breached parcel

  Throws ex-info when `:sla-grace-min` or `:sla-credit-vnd` is nil. Adds
  `:hub-day-orders`, `:slo-target`, `:error-budget-parcels`, `:projected-late-parcels`,
  `:budget-burn-ratio` (1 dp; `nil` when error budget is `0` with late deliveries so
  JSON output stays finite without `NaN`/`Infinity`, or `0.0` when late count is `0`),
  `:budget-status` (`:within-budget`, `:exceeded`, or `:exhausted-zero-budget`),
  `:slo-met?`, `:sla-grace-min`, `:sla-credit-vnd`, `:sla-breach-rate`,
  `:sla-breaches-per-1k` (unrounded per-1,000 breach rate independent of `:hub-day-orders`),
  `:projected-sla-breaches`, and `:projected-sla-credit-vnd` (VND)."
  [trips {:keys [hub-day-orders slo-target sla-grace-min sla-credit-vnd]
          :or {hub-day-orders 1000 slo-target 0.90}}]
  (when (or (nil? sla-grace-min) (nil? sla-credit-vnd))
    (throw (ex-info "evaluate-slo-and-sla requires :sla-grace-min and :sla-credit-vnd from promise-policy"
                    {:sla-grace-min sla-grace-min :sla-credit-vnd sla-credit-vnd})))
  (let [sli (evaluate-sli trips)
        n (long (:total-trips sli))
        late-count (long (:late-count sli))
        grace (double sla-grace-min)
        breaches (if (zero? n)
                   0
                   (reduce (fn [^long acc {:keys [promised-min actual-min]}]
                             (if (> (double actual-min) (+ (double promised-min) grace))
                               (inc acc)
                               acc))
                           0
                           trips))
        sla-breach-rate (if (pos? n) (/ (double breaches) (double n)) 0.0)
        sla-breaches-per-1k (* 1000.0 sla-breach-rate)
        budget (Math/round (* (double hub-day-orders) (- 1.0 (double slo-target))))
        proj-late (Math/round (* (double hub-day-orders) (double (:late-rate sli))))
        proj-sla (Math/round (* (double hub-day-orders) sla-breach-rate))
        [burn-ratio budget-status]
        (cond
          (pos? budget)
          [(round-1dp (/ (double proj-late) (double budget)))
           (if (> proj-late budget) :exceeded :within-budget)]

          (pos? late-count)
          [nil :exhausted-zero-budget]

          :else
          [0.0 :within-budget])]
    (assoc sli
           :hub-day-orders (long hub-day-orders)
           :slo-target (double slo-target)
           :error-budget-parcels budget
           :projected-late-parcels proj-late
           :budget-burn-ratio burn-ratio
           :budget-status budget-status
           :slo-met? (>= (double (:sli-on-time-rate sli)) (double slo-target))
           :sla-grace-min grace
           :sla-credit-vnd (long sla-credit-vnd)
           :sla-breach-rate sla-breach-rate
           :sla-breaches-per-1k sla-breaches-per-1k
           :projected-sla-breaches proj-sla
           :projected-sla-credit-vnd (* proj-sla (long sla-credit-vnd)))))

;; Inverse-CDF draw over `weights`; assumes weights sum to 1.0 and returns the final regime on overflow.
(defn- pick-mixed-regime [^Random rng weights]
  (let [u (.nextDouble rng)]
    (loop [rem weights acc 0.0]
      (let [[reg w] (first rem)
            next-acc (+ acc (double w))]
        (if (or (<= u next-acc) (nil? (next rem)))
          reg
          (recur (next rem) next-acc))))))

;; Log-normal shock plus additive delay (minutes), floored at `base-min` so delivery cannot outpace base route time.
(defn- sample-actual-min ^double [^Random rng ^double base-min regimes regime-kw]
  (let [{:keys [median-mult sigma add-min]} (get regimes regime-kw)
        z (.nextGaussian rng)
        mult (* (double median-mult) (Math/exp (* (double sigma) z)))]
    (max base-min (+ (* base-min mult) (double add-min)))))

(defn simulate-regime-trips
  "Returns a vector of `n-trips` (default `2000`) synthetic last-mile trip maps
  (`{:base-min :regime :promised-min :actual-min}`, minutes) drawn deterministically
  from `base-route-mins` (non-empty collection of base durations in minutes) using
  `policy` and a local `java.util.Random` seeded with `seed` (default `42`).

  Option map keys:
  - `:regime`     `:mixed-hub-day` (default, draws from `:mixed-hub-day-weights`) or a
                  regime keyword present in `(:regimes policy)`
  - `:n-trips`    long count of trips to generate (default `2000`)
  - `:seed`       long PRNG seed (default `42`)
  - `:percentile` keyword in `(:multipliers policy)` (defaults to `(:percentile policy)`)

  Caller obligation: pass a non-empty `base-route-mins` collection (empty throws
  IllegalArgumentException from `Random/nextInt`), a valid `:regime`, and a
  `:percentile` present in `(:multipliers policy)`."
  [policy base-route-mins {:keys [regime n-trips seed percentile]
                           :or {regime :mixed-hub-day
                                n-trips 2000
                                seed 42}}]
  (let [rng (Random. (long seed))
        bases (vec base-route-mins)
        nb (count bases)
        pct (or percentile (:percentile policy))
        mult (double (get-in policy [:multipliers pct]))
        regimes (:regimes policy)
        weights (:mixed-hub-day-weights policy)]
    (vec
     (for [_ (range (long n-trips))]
       (let [base-min (double (nth bases (.nextInt rng nb)))
             reg (if (= :mixed-hub-day regime) (pick-mixed-regime rng weights) regime)
             actual (sample-actual-min rng base-min regimes reg)
             promised (* base-min mult)]
         {:base-min base-min
          :regime reg
          :promised-min promised
          :actual-min actual})))))

(defn fit-promise-model
  "Calibrates a linear+buffer promise model (`promised-min = base-min * slope + buffer-min`)
  for `target-percentile` (ratio in `[0.0, 1.0]`) and fixed `slope` over `train-trips`
  (maps with `:base-min` and `:actual-min` in minutes).

  Takes the `target-percentile` empirical quantile of residuals
  `actual-min - slope * base-min`, clamps at `0.0`, and rounds to 1 decimal place.
  Returns `{:target-percentile double :slope double :buffer-min double}`. Empty
  `train-trips` yields `:buffer-min 0.0`."
  [train-trips target-percentile slope]
  (let [s (double slope)
        n (count train-trips)
        residuals (double-array n)]
    (loop [i 0 xs train-trips]
      (when (seq xs)
        (let [{:keys [base-min actual-min]} (first xs)]
          (aset residuals i (- (double actual-min) (* s (double base-min)))))
        (recur (inc i) (rest xs))))
    (Arrays/sort residuals)
    {:target-percentile (double target-percentile)
     :slope s
     :buffer-min (round-1dp (max 0.0 (percentile-sorted residuals (double target-percentile))))}))

(defn apply-promise-model
  "Eagerly returns a vector of `trips` with each trip's `:promised-min` replaced by
  `(+ (* slope (:base-min trip)) buffer-min)` in unrounded minutes."
  [trips {:keys [slope buffer-min]}]
  (let [s (double slope)
        b (double buffer-min)]
    (mapv (fn [t]
            (assoc t :promised-min (+ (* s (double (:base-min t))) b)))
          trips)))

(defn- summarize-samples
  "Returns `{:mean :sd :se :ci95-low :ci95-high}` over numeric `xs` using Bessel-corrected
  sample SD (`n - 1` when `n > 1`, else `0.0`), `SE = sd / sqrt(n)`, and normal-approx
  95% CI `[mean - 2*SE, mean + 2*SE]`. Empty `xs` returns all `0.0`."
  [xs]
  (let [n (count xs)]
    (if (zero? n)
      {:mean 0.0 :sd 0.0 :se 0.0 :ci95-low 0.0 :ci95-high 0.0}
      (let [mean (/ (double (reduce + 0.0 (map double xs))) (double n))
            var-sum (double (reduce (fn [^double acc x]
                                      (let [d (- (double x) mean)]
                                        (+ acc (* d d))))
                                    0.0
                                    xs))
            sd (if (> n 1) (Math/sqrt (/ var-sum (double (dec n)))) 0.0)
            se (/ sd (Math/sqrt (double n)))]
        {:mean mean
         :sd sd
         :se se
         :ci95-low (- mean (* 2.0 se))
         :ci95-high (+ mean (* 2.0 se))}))))

(defn evaluate-multi-seed
  "Evaluates `model` (`{:slope :buffer-min}`) over independent synthetic runs for each
  seed in `:seeds` (default `[42..51]`, `:n-trips-per-seed 10000`, `:regime
  :mixed-hub-day`, `:hub-day-orders 1000`, `:slo-target 0.90`) against `policy` and
  non-empty `base-route-mins` (minutes).

  Reads `:sla {:grace-min :credit-vnd}` from `policy` and returns `{:seed-count
  :n-trips-per-seed :regime :model}` plus `{:mean :sd :se :ci95-low :ci95-high}`
  summaries (`mean +/- 2*SE`) for `:sli-on-time-rate`, `:late-rate`,
  `:mean-promise-min`, `:mean-slack-early-min`, `:p90-late-min`,
  `:projected-sla-breaches`, and `:projected-sla-credit-vnd`."
  [policy base-route-mins model {:keys [seeds n-trips-per-seed regime hub-day-orders slo-target]
                                 :or {seeds [42 43 44 45 46 47 48 49 50 51]
                                      n-trips-per-seed 10000
                                      regime :mixed-hub-day
                                      hub-day-orders 1000
                                      slo-target 0.90}}]
  (let [sla-grace (double (get-in policy [:sla :grace-min]))
        sla-credit (long (get-in policy [:sla :credit-vnd]))
        runs (mapv (fn [s]
                     (let [raw (simulate-regime-trips policy base-route-mins
                                                      {:regime regime :n-trips n-trips-per-seed :seed s})
                           quoted (apply-promise-model raw model)]
                       (evaluate-slo-and-sla quoted {:hub-day-orders hub-day-orders
                                                     :slo-target slo-target
                                                     :sla-grace-min sla-grace
                                                     :sla-credit-vnd sla-credit})))
                   seeds)]
    {:seed-count (count seeds)
     :n-trips-per-seed (long n-trips-per-seed)
     :regime regime
     :model model
     :sli-on-time-rate (summarize-samples (map :sli-on-time-rate runs))
     :late-rate (summarize-samples (map :late-rate runs))
     :mean-promise-min (summarize-samples (map :mean-promise-min runs))
     :mean-slack-early-min (summarize-samples (map :mean-slack-early-min runs))
     :p90-late-min (summarize-samples (map :p90-late-min runs))
     :projected-sla-breaches (summarize-samples (map :projected-sla-breaches runs))
     :projected-sla-credit-vnd (summarize-samples (map :projected-sla-credit-vnd runs))}))

(defn tune-promise-joint
  "Searches a 2D `(slope, buffer-min)` grid on pooled `:mixed-hub-day` training trips
  from `policy` and non-empty `base-route-mins` (minutes), minimizing
  `:train-mean-promise-min` (tie-breaking on `:train-mean-slack-early-min`, then
  `:train-p90-late-min`) subject to `:min-sli` (default `0.90`) and
  `:max-sla-breaches-per-1k` (default `1`, compared against the unrounded
  `:sla-breaches-per-1k` rate, so the limit does not depend on `:hub-day-orders`).

  For each slope in `:slopes` (default `[1.00 1.15 .. 2.20]`), fits a baseline buffer
  at `:target-percentile` (default `0.90`) across `:train-seeds` (default `[101..105]`,
  `4000` trips/seed) and tests buffer offsets `[-0.3 0.0 +0.3]` minutes (clamped >= `0.0`,
  rounded to 1 dp).

  Returns `{:best-model :best-train :feasible-count :candidates}`. When `:feasible-count`
  is `0`, falls back to ranking all candidates by the same objective, so callers must
  check `:feasible-count` to detect an infeasible search."
  [policy base-route-mins {:keys [slopes target-percentile min-sli max-sla-breaches-per-1k
                                  train-seeds n-trips-per-seed hub-day-orders]
                           :or {slopes [1.00 1.15 1.30 1.45 1.60 1.75 1.90 2.05 2.20]
                                target-percentile 0.90
                                min-sli 0.90
                                max-sla-breaches-per-1k 1
                                train-seeds [101 102 103 104 105]
                                n-trips-per-seed 4000
                                hub-day-orders 1000}}]
  (let [pooled-train (vec (mapcat (fn [s]
                                    (simulate-regime-trips policy base-route-mins
                                                           {:regime :mixed-hub-day
                                                            :n-trips n-trips-per-seed
                                                            :seed s}))
                                  train-seeds))
        sla-grace (double (get-in policy [:sla :grace-min]))
        sla-credit (long (get-in policy [:sla :credit-vnd]))
        candidates
        (vec
         (for [sl slopes
               :let [base-m (fit-promise-model pooled-train target-percentile sl)
                     b0 (double (:buffer-min base-m))]
               delta [-0.3 0.0 0.3]
               :let [b (round-1dp (max 0.0 (+ b0 (double delta))))
                     m {:target-percentile (double target-percentile) :slope (double sl) :buffer-min b}
                     ev (evaluate-slo-and-sla (apply-promise-model pooled-train m)
                                              {:hub-day-orders hub-day-orders
                                               :slo-target min-sli
                                               :sla-grace-min sla-grace
                                               :sla-credit-vnd sla-credit})
                     breaches-per-1k (double (:sla-breaches-per-1k ev))
                     feasible? (and (>= (double (:sli-on-time-rate ev)) (double min-sli))
                                    (<= breaches-per-1k (double max-sla-breaches-per-1k)))]]
           {:model m
            :feasible? feasible?
            :train-sli (:sli-on-time-rate ev)
            :train-mean-promise-min (:mean-promise-min ev)
            :train-mean-slack-early-min (:mean-slack-early-min ev)
            :train-p90-late-min (:p90-late-min ev)
            :train-sla-breaches (:projected-sla-breaches ev)
            :train-sla-breaches-per-1k breaches-per-1k}))
        feasible (filter :feasible? candidates)
        best (first (sort-by (juxt :train-mean-promise-min :train-mean-slack-early-min :train-p90-late-min)
                             (if (seq feasible) feasible candidates)))]
    {:best-model (:model best)
     :best-train best
     :feasible-count (count feasible)
     :candidates candidates}))
