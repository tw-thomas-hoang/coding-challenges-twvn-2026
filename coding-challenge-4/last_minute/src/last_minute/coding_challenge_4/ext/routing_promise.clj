(ns last-minute.coding-challenge-4.ext.routing-promise
  "Computes last-mile arrival-time promises at a configured percentile (p50, p90, p95),
  evaluates Service Level Indicators (SLIs), internal Service Level Objectives (SLOs) with
  hub-day error budgets, and customer-facing Service Level Agreements (SLAs) with breach
  credit exposure, and simulates regime sensitivity from data/ext/promise-policy.json.
  Always reports :last-mile-promise beside the brief's :promised-date, never replacing it."
  (:import [java.util Arrays Random]))

(set! *warn-on-reflection* true)

(defn- round-1dp ^double [^double x]
  (/ (double (Math/round (* x 10.0))) 10.0))

(defn- percentile-sorted ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(defn compute-last-mile-promise
  "Computes percentile ETA minutes from a routing result {:status :ok :duration-ms ...}
  using `policy` loaded from data/ext/promise-policy.json. Returns nil when not :ok."
  [route-res {:keys [percentile multipliers]}]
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

(defn attach-last-mile-promise
  "Attaches :last-mile-promise beside :promised-date on `quote-map`. Never modifies
  :promised-date or any existing baseline quote field."
  [quote-map route-res policy]
  (assoc quote-map :last-mile-promise (compute-last-mile-promise route-res policy)))

(defn evaluate-sli
  "Evaluates the last-mile Service Level Indicator (SLI: share of delivered parcels with
  actual arrival <= promised ETA) over `trips` (maps of {:promised-min :actual-min})."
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
  "Separates internal SLO error-budget tracking from customer-facing SLA breach credits."
  [trips {:keys [hub-day-orders slo-target sla-grace-min sla-credit-vnd]
          :or {hub-day-orders 1000 slo-target 0.90 sla-grace-min 10.0 sla-credit-vnd 15000}}]
  (let [sli (evaluate-sli trips)
        n (long (:total-trips sli))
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
        budget (Math/round (* (double hub-day-orders) (- 1.0 (double slo-target))))
        proj-late (Math/round (* (double hub-day-orders) (double (:late-rate sli))))
        proj-sla (Math/round (* (double hub-day-orders) sla-breach-rate))]
    (assoc sli
           :hub-day-orders (long hub-day-orders)
           :slo-target (double slo-target)
           :error-budget-parcels budget
           :projected-late-parcels proj-late
           :budget-burn-ratio (if (pos? budget)
                                (round-1dp (/ (double proj-late) (double budget)))
                                0.0)
           :slo-met? (>= (double (:sli-on-time-rate sli)) (double slo-target))
           :sla-grace-min grace
           :sla-credit-vnd (long sla-credit-vnd)
           :sla-breach-rate sla-breach-rate
           :projected-sla-breaches proj-sla
           :projected-sla-credit-vnd (* proj-sla (long sla-credit-vnd)))))

(defn- pick-mixed-regime [^Random rng weights]
  (let [u (.nextDouble rng)]
    (loop [rem weights acc 0.0]
      (let [[reg w] (first rem)
            next-acc (+ acc (double w))]
        (if (or (<= u next-acc) (nil? (next rem)))
          reg
          (recur (next rem) next-acc))))))

(defn- sample-actual-min ^double [^Random rng ^double base-min regimes regime-kw]
  (let [{:keys [median-mult sigma add-min]} (get regimes regime-kw)
        z (.nextGaussian rng)
        mult (* (double median-mult) (Math/exp (* (double sigma) z)))]
    (max base-min (+ (* base-min mult) (double add-min)))))

(defn simulate-regime-trips
  "Generates `n-trips` deterministic synthetic last-mile trips from `base-route-mins`
  using `policy` loaded from data/ext/promise-policy.json."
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
  "Calibrates a linear+buffer ETA promise model `promised = base * slope + buffer-min`
  for `target-percentile` on `train-trips` ({:base-min :actual-min}) using `slope` from
  data/ext/promise-policy.json."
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
  "Re-quotes each trip in `trips` using a calibrated `{:slope :buffer-min}` model."
  [trips {:keys [slope buffer-min]}]
  (let [s (double slope)
        b (double buffer-min)]
    (mapv (fn [t]
            (assoc t :promised-min (+ (* s (double (:base-min t))) b)))
          trips)))

(defn- summarize-samples
  "Computes mean, sample SD, standard error (SE = sd / sqrt(n)), and 95% confidence
  interval [mean - 2*SE, mean + 2*SE] over numeric `xs`."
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
  "Evaluates `model` ({:slope :buffer-min}) across multiple independent random `:seeds`
  and reports mean, SE, and 95% CI ([mean - 2*SE, mean + 2*SE]) for business and
  guardrail metrics."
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
  "Jointly tunes `(slope, buffer-min)` across a 2D response-surface grid on `:train-seeds`
  using satisficing guardrails (`min-sli` and `max-sla-breaches-per-1k`) while minimizing
  the primary business metric (`mean-promise-min`)."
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
                     feasible? (and (>= (double (:sli-on-time-rate ev)) (double min-sli))
                                    (<= (long (:projected-sla-breaches ev)) (long max-sla-breaches-per-1k)))]]
           {:model m
            :feasible? feasible?
            :train-sli (:sli-on-time-rate ev)
            :train-mean-promise-min (:mean-promise-min ev)
            :train-mean-slack-early-min (:mean-slack-early-min ev)
            :train-p90-late-min (:p90-late-min ev)
            :train-sla-breaches (:projected-sla-breaches ev)}))
        feasible (filter :feasible? candidates)
        best (first (sort-by (juxt :train-mean-promise-min :train-mean-slack-early-min :train-p90-late-min)
                             (if (seq feasible) feasible candidates)))]
    {:best-model (:model best)
     :best-train best
     :feasible-count (count feasible)
     :candidates candidates}))
