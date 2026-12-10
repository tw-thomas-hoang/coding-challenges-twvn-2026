(ns last-minute.coding-challenge-4.ext.routing-promise
  "Computes last-mile arrival-time promises at a configured percentile (p50, p90, p95),
  evaluates Service Level Indicators (SLIs), internal Service Level Objectives (SLOs) with
  hub-day error budgets, and customer-facing Service Level Agreements (SLAs) with breach
  credit exposure, and simulates regime sensitivity (normal, rush-hour, rain, ban-window).
  Always reports :last-mile-promise beside the brief's :promised-date, never replacing it."
  (:import [java.util Arrays Random]))

(set! *warn-on-reflection* true)

(def default-promise-policy
  "Delegated default ETA percentile multipliers from docs/extensions/geography.md
  Experiment 7 (10,000 held-out seeded Hanoi urban trips). Thomas and Grace to confirm
  the target percentile and any customer-facing SLA terms."
  {:percentile :p90
   :multipliers {:shortest-path 1.00
                 :p50 1.47
                 :p80 1.86
                 :p90 2.04
                 :p95 2.21}})

(def default-regime-assumptions
  "Explicit synthetic traffic, weather, and ban-window assumptions for Hanoi last-mile
  sensitivity analysis. Each regime multiplies free-flow GraphHopper route time by a
  log-normal congestion factor (median-mult, sigma) and adds fixed stop/detour overhead:
  - :normal      off-peak dry urban riding
  - :rush-hour   Hanoi peak congestion (07:00-09:00, 16:30-19:00)
  - :rain        monsoon rain + narrow alley slowdown
  - :ban-window  truck-ban detour (+3.4 km) or micro-hub handover delay"
  {:normal     {:median-mult 1.28 :sigma 0.18 :add-min 2.0}
   :rush-hour  {:median-mult 1.78 :sigma 0.26 :add-min 3.5}
   :rain       {:median-mult 1.58 :sigma 0.28 :add-min 5.0}
   :ban-window {:median-mult 1.65 :sigma 0.22 :add-min 11.5}})

(def default-mixed-hub-day-weights
  "Share of hub-day trips by operating regime (sums to 1.00)."
  [[:normal 0.50]
   [:rush-hour 0.25]
   [:rain 0.15]
   [:ban-window 0.10]])

(defn- round-1dp ^double [^double x]
  (/ (double (Math/round (* x 10.0))) 10.0))

(defn- percentile-sorted ^double [^doubles sorted-vals ^double p]
  (let [n (alength sorted-vals)]
    (if (zero? n)
      0.0
      (let [idx (min (dec n) (int (Math/floor (* p (double n)))))]
        (aget sorted-vals idx)))))

(defn compute-last-mile-promise
  "Computes percentile ETA minutes from a routing result {:status :ok :duration-ms ...}.
  Returns nil when `route-res` is not :ok."
  [route-res {:keys [percentile multipliers]
              :or {percentile (:percentile default-promise-policy)
                   multipliers (:multipliers default-promise-policy)}}]
  (when (= :ok (:status route-res))
    (let [base-min (/ (double (:duration-ms route-res)) 60000.0)
          mult (double (or (get multipliers percentile)
                           (throw (ex-info (str "Unknown ETA percentile: " percentile)
                                           {:percentile percentile}))))
          p50-mult (double (get multipliers :p50 1.47))
          p90-mult (double (get multipliers :p90 2.04))
          p95-mult (double (get multipliers :p95 2.21))]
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
  "Separates internal SLO error-budget tracking from customer-facing SLA breach credits.
  Options:
  - :hub-day-orders   daily hub volume (e.g. 1000)
  - :slo-target       internal on-time target (e.g. 0.90 or 0.95)
  - :sla-grace-min    extra grace minutes beyond internal promise before SLA credit triggers
  - :sla-credit-vnd   delegated illustrative credit per SLA breach (e.g. 15000 VND)"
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

(defn- pick-mixed-regime [^Random rng]
  (let [u (.nextDouble rng)]
    (loop [rem default-mixed-hub-day-weights acc 0.0]
      (let [[reg w] (first rem)
            next-acc (+ acc (double w))]
        (if (or (<= u next-acc) (nil? (next rem)))
          reg
          (recur (next rem) next-acc))))))

(defn- sample-actual-min ^double [^Random rng ^double base-min regime-kw]
  (let [{:keys [median-mult sigma add-min]} (get default-regime-assumptions regime-kw)
        z (.nextGaussian rng)
        mult (* (double median-mult) (Math/exp (* (double sigma) z)))]
    (max base-min (+ (* base-min mult) (double add-min)))))

(defn simulate-regime-trips
  "Generates `n-trips` deterministic synthetic last-mile trips from `base-route-mins`
  under `regime` (:normal, :rush-hour, :rain, :ban-window, or :mixed-hub-day) and quotes
  each trip using `percentile` (:p50, :p90, :p95) from `multipliers`."
  [base-route-mins {:keys [regime n-trips seed percentile multipliers]
                    :or {regime :mixed-hub-day
                         n-trips 2000
                         seed 42
                         percentile :p90
                         multipliers (:multipliers default-promise-policy)}}]
  (let [rng (Random. (long seed))
        bases (vec base-route-mins)
        nb (count bases)
        mult (double (get multipliers percentile))]
    (vec
     (for [_ (range (long n-trips))]
       (let [base-min (double (nth bases (.nextInt rng nb)))
             reg (if (= :mixed-hub-day regime) (pick-mixed-regime rng) regime)
             actual (sample-actual-min rng base-min reg)
             promised (* base-min mult)]
         {:base-min base-min
          :regime reg
          :promised-min promised
          :actual-min actual})))))

(defn fit-promise-model
  "Calibrates a linear+buffer ETA promise model `promised = base * slope + buffer-min`
  for `target-percentile` (e.g. 0.50, 0.90, 0.95) on `train-trips` ({:base-min :actual-min}).
  Default slope 1.45 tracks urban driving congestion while `buffer-min` absorbs fixed
  curb, alley, and handover delays that multiplicative-only promises miss on short legs."
  ([train-trips target-percentile]
   (fit-promise-model train-trips target-percentile 1.45))
  ([train-trips target-percentile slope]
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
      :buffer-min (round-1dp (max 0.0 (percentile-sorted residuals (double target-percentile))))})))

(defn apply-promise-model
  "Re-quotes each trip in `trips` using a calibrated `{:slope :buffer-min}` model."
  [trips {:keys [slope buffer-min]}]
  (let [s (double slope)
        b (double buffer-min)]
    (mapv (fn [t]
            (assoc t :promised-min (+ (* s (double (:base-min t))) b)))
          trips)))
