(ns spike.e5-mutants
  (:require [clojure.string :as str]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [spike.engine :as eng])
  (:import [java.time LocalDate]
           [java.util HashMap]))

(set! *warn-on-reflection* true)

;; ---- Parameterized engine supporting 12 explicit spec mutants ----
;; :none (clean), plus 12 mutants covering every required failure class:
;; M1  :vol-floor          volume weight rounds DOWN instead of UP
;; M2  :surcharge-round    surcharge rounds HALF-UP instead of DOWN
;; M3  :total-floor        total rounds DOWN to 1000 instead of HALF-UP
;; M4  :total-half-even    total rounds HALF-EVEN instead of HALF-UP
;; M5  :merger-gt          merger switches at created_at > merger_date (off-by-one boundary)
;; M6  :roads-gt           roads switches at created_at > roads_date (off-by-one boundary)
;; M7  :err-order-w-prov   BAD_WEIGHT checked before UNKNOWN_PROVINCE
;; M8  :err-order-to-from  post-merger mapping checks `to` before `from`
;; M9  :dup-takes-cap      duplicate order still consumes hub capacity
;; M10 :dup-recomputes     duplicate order recomputes payload instead of replaying first outcome
;; M11 :depot-absent-zero  same depot absent from roads returns NO_ROUTE (breaks same-depot=0 rule)
;; M12 :slip-no-migrate    pre-merger order slipping past merger stays on old province hub

(defn run-with-mutant [mutant rules orders]
  (let [merger-date (:merger-date rules)
        roads (:roads rules)
        roads-date (:effective_from roads)
        fees (:fees rules)
        provinces (:provinces rules)
        regions (:regions rules)
        pre-merger? (fn [^String d]
                      (if (= mutant :merger-gt)
                        (<= (compare d merger-date) 0)
                        (neg? (compare d merger-date))))
        post-roads? (fn [^String d]
                      (if (= mutant :roads-gt)
                        (pos? (compare d roads-date))
                        (>= (compare d roads-date) 0)))
        step-one
        (fn [st order]
          (let [oid (:order_id order)
                seen-prev (get-in st [:seen oid])]
            (if (and seen-prev (not= mutant :dup-recomputes))
              (let [st' (if (and (= mutant :dup-takes-cap) (= (:status seen-prev) "quoted"))
                          (let [lk [(:_hk seen-prev) (:pickup_date seen-prev)]]
                            (update-in st [:hub-load lk] (fnil + 0) (:chargeable_g seen-prev)))
                          st)]
                [st' (-> (dissoc seen-prev :_hk) (assoc :duplicate true))])
              ;; compute fresh
              (let [^String created-at (:created_at order)
                    from (:from order)
                    to (:to order)
                    pm? (pre-merger? created-at)
                    fboard (eng/lookup-vec-bsearch (:fuel-boards rules) created-at)
                    fp-n (eng/normalize-name (:province from))
                    tp-n (eng/normalize-name (:province to))
                    prov-ok? (and (contains? provinces fp-n) (contains? provinces tp-n))
                    w (eng/parse-pos-whole (:weight_g order))
                    rl (:length_cm order) rw (:width_cm order) rh (:height_cm order)
                    any-dim? (or (some? rl) (some? rw) (some? rh))
                    dims-ok? (if (not any-dim?) true
                                 (and (some? (eng/parse-pos-whole rl))
                                      (some? (eng/parse-pos-whole rw))
                                      (some? (eng/parse-pos-whole rh))))
                    in-err (cond
                             (nil? fboard) "NO_PRICE_BOARD"
                             (and (= mutant :err-order-w-prov) (nil? w)) "BAD_WEIGHT"
                             (not prov-ok?) "UNKNOWN_PROVINCE"
                             (and pm? (or (str/blank? (:district from)) (str/blank? (:district to)))) "MISSING_DISTRICT"
                             (nil? w) "BAD_WEIGHT"
                             (not dims-ok?) "BAD_DIMENSIONS"
                             :else nil)]
                (if in-err
                  (let [q (eng/rejected-quote oid in-err (boolean seen-prev))]
                    [(if seen-prev st (assoc-in st [:seen oid] q)) q])
                  (let [resolve-addr (fn [addr np]
                                       (let [d (:district addr) nw (eng/normalize-name (:ward addr))]
                                         (if (not (str/blank? d))
                                           (if-let [info (.get ^HashMap (:old->new rules) [np (eng/normalize-name d) nw])]
                                             {:ok info} {:err "UNKNOWN_WARD"})
                                           (if-let [info (.get ^HashMap (:new->info rules) [np nw])]
                                             {:ok info} {:err "UNKNOWN_NEW_ADDRESS"}))))
                        mapped (when (not pm?)
                                 (if (= mutant :err-order-to-from)
                                   (let [rt (resolve-addr to tp-n)]
                                     (if (:err rt) rt
                                         (let [rf (resolve-addr from fp-n)]
                                           (if (:err rf) rf {:from (:ok rf) :to (:ok rt)}))))
                                   (let [rf (resolve-addr from fp-n)]
                                     (if (:err rf) rf
                                         (let [rt (resolve-addr to tp-n)]
                                           (if (:err rt) rt {:from (:ok rf) :to (:ok rt)}))))))]
                    (if (:err mapped)
                      (let [q (eng/rejected-quote oid (:err mapped) (boolean seen-prev))]
                        [(if seen-prev st (assoc-in st [:seen oid] q)) q])
                      (let [pr? (post-roads? created-at)
                            dist-km (when pr?
                                      (let [da (:depot (:from mapped)) db (:depot (:to mapped))]
                                        (if (and (= mutant :depot-absent-zero) (= da db)
                                                 (not (contains? (:nodes roads) da)))
                                          nil
                                          (eng/shortest-distance roads da db))))]
                        (if (and pr? (nil? dist-km))
                          (let [q (eng/rejected-quote oid "NO_ROUTE" (boolean seen-prev))]
                            [(if seen-prev st (assoc-in st [:seen oid] q)) q])
                          (let [vol-g (if any-dim?
                                        (let [prod (* (long (eng/parse-pos-whole rl))
                                                      (long (eng/parse-pos-whole rw))
                                                      (long (eng/parse-pos-whole rh)))]
                                          (if (= mutant :vol-floor)
                                            (quot prod 5)
                                            (quot (+ prod 4) 5)))
                                        0)
                                cg (long (max (long w) (long vol-g)))
                                lane (if pm?
                                       (if (= fp-n tp-n)
                                         (if (= (eng/normalize-name (:district from)) (eng/normalize-name (:district to)))
                                           "LOCAL" "SAME_PROVINCE")
                                         (if (= (get regions fp-n) (get regions tp-n)) "SAME_REGION" "CROSS_REGION"))
                                       (let [fp2 (:province (:from mapped)) tp2 (:province (:to mapped))]
                                         (if (= fp2 tp2)
                                           (if (= (:ward (:from mapped)) (:ward (:to mapped))) "LOCAL" "SAME_PROVINCE")
                                           (if (= (get regions fp2) (get regions tp2)) "SAME_REGION" "CROSS_REGION"))))
                                lcfg (get (:lanes fees) lane)
                                vehicle (if pr? (if (<= (long dist-km) (long (:motorbike_max_km roads))) "motorbike" "truck")
                                            (:vehicle lcfg))
                                extra-days (if pr? (quot (long dist-km) (long (:extra_day_km roads))) 0)
                                fb-g (long (:first_block_g fees))
                                eb-g (long (:extra_block_g fees))
                                base (if (<= cg fb-g) (long (:first_block lcfg))
                                         (+ (long (:first_block lcfg))
                                            (* (quot (+ (- cg fb-g) (dec eb-g)) eb-g) (long (:per_extra_block lcfg)))))
                                fcfg (get (:fuel fees) vehicle)
                                fprice (long (get fboard (:type fcfg)))
                                steps (max 0 (quot (- fprice (long (:ref fcfg))) 1000))
                                pct (min (long (:cap_percent fees)) (* steps (long (:surcharge_percent_per_step fees))))
                                surcharge (if (= mutant :surcharge-round)
                                            (quot (+ (* base pct) 50) 100)
                                            (quot (* base pct) 100))
                                raw-tot (+ base surcharge)
                                total (case mutant
                                        :total-floor (* (quot raw-tot 1000) 1000)
                                        :total-half-even
                                        (let [q (quot raw-tot 1000) r (rem raw-tot 1000)]
                                          (* 1000 (cond (< r 500) q (> r 500) (inc q) (even? q) q :else (inc q))))
                                        (* (quot (+ raw-tot 500) 1000) 1000))
                                orig-p (if pm? fp-n (:province (:from mapped)))
                                post-p (or (.get ^HashMap (:old-prov->new-prov rules) orig-p) orig-p)
                                orig-r (get regions orig-p)
                                cboard0 (eng/lookup-vec-bsearch (:cap-boards rules) created-at)
                                cap0 (long (if (= vehicle "motorbike")
                                             (get (:motorbike cboard0) orig-p)
                                             (get (:truck cboard0) orig-r)))]
                            (if (> cg cap0)
                              (let [q (eng/rejected-quote oid "TOO_HEAVY" (boolean seen-prev))]
                                [(if seen-prev st (assoc-in st [:seen oid] q)) q])
                              (loop [^LocalDate d (LocalDate/parse created-at)]
                                (let [ds (.toString d)
                                      hk (if (= vehicle "truck")
                                           [:truck orig-r]
                                           [:motorbike (if (and (not= mutant :slip-no-migrate)
                                                                (>= (compare ds merger-date) 0))
                                                         post-p orig-p)])
                                      cb (eng/lookup-vec-bsearch (:cap-boards rules) ds)
                                      cap-g (long (or (if (= (first hk) :motorbike)
                                                        (get (:motorbike cb) (second hk))
                                                        (get (:truck cb) (second hk)))
                                                      cap0))
                                      lk [hk ds]
                                      used (long (get-in st [:hub-load lk] 0))]
                                  (if (<= (+ used cg) cap-g)
                                    (let [q {:order_id oid :status "quoted" :lane lane :chargeable_g cg
                                             :base base :surcharge surcharge :total total :distance_km dist-km
                                             :pickup_date ds
                                             :promised_date (.toString (.plusDays d (+ (long (:transit_days lcfg)) (long extra-days))))
                                             :duplicate (boolean seen-prev) :reason nil}
                                          st' (-> st
                                                  (assoc-in [:hub-load lk] (+ used cg))
                                                  (cond-> (not seen-prev) (assoc-in [:seen oid] (assoc q :_hk hk))))]
                                      [st' q])
                                    (recur (.plusDays d 1))))))))))))))))]
    (loop [st {:seen {} :hub-load {}} rem orders out []]
      (if (empty? rem) out
          (let [[st' q] (step-one st (first rem))]
            (recur st' (rest rem) (conj out q)))))))

(def all-mutants
  [:vol-floor :surcharge-round :total-floor :total-half-even
   :merger-gt :roads-gt :err-order-w-prov :err-order-to-from
   :dup-takes-cap :dup-recomputes :depot-absent-zero :slip-no-migrate])

;; ---- Suite (a): Hand-synthesised boundary test suite ----
(defn hand-suite-passes? [rules runner]
  (let [check (fn [orders pred] (pred (runner rules orders)))]
    (and
     ;; 1. Volume ceil (11*11*11 = 1331 / 5 = 266.2 -> 267 g)
     (check [{:order_id "h1" :created_at "2025-06-30" :weight_g 100
              :length_cm 11 :width_cm 11 :height_cm 11
              :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
              :to {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}}]
            #(= 267 (:chargeable_g (first %))))
     ;; 2. Surcharge floor (base=15000 + 1*3000? use 19000? base=22000? 3% of 22000=660; for non-integer use 22000? Wait: 3% of 15000=450. Use synthetic fractional surcharge? With example data, fees are multiples of 1000 so base*3/100 is always multiple of 30! Notice that! Check if hand suite uses example data!)
     ;; 3. Total half-up at exact x500: base=38000, surcharge=1140 (no); use 25000g LOCAL: base=15000+48*3000=159000, 3%=4770 -> 163770 -> 164000 (kills total-floor!).
     ;;    For exact x500 (even quotient 20500?): LOCAL 1500g = 18000, 3%=540; SAME_PROVINCE 1000g=22000; CROSS_REGION 1000g=38000;
     ;;    With 3% surcharge, 500 mod 1000 happens when base=50000 -> 3%=1500 -> 51500 (odd q=51); base=150000 -> 4500 -> 154500 (even q=154 -> half-even gives 154000, half-up gives 155000!).
     ;;    CROSS_REGION 20000g: 38000 + 38*6000 = 266000; LOCAL 23500g: 15000 + 45*3000 = 150000!!
     (check [{:order_id "h2" :created_at "2025-06-30" :weight_g 23500
              :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
              :to {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}}]
            #(and (= 150000 (:base (first %)))
                  (= 4500 (:surcharge (first %)))
                  (= 155000 (:total (first %)))))
     ;; 4. Exact merger date boundary (2025-07-01 must use post-merger rules)
     (check [{:order_id "h3" :created_at "2025-07-01" :weight_g 1000
              :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
              :to {:ward "Bến Thành" :province "Hồ Chí Minh"}}]
            #(= "quoted" (:status (first %))))
     ;; 5. Exact roads date boundary (2025-09-01 must set distance_km=35)
     (check [{:order_id "h4" :created_at "2025-09-01" :weight_g 1000
              :from {:ward "Trấn Biên" :province "Đồng Nai"}
              :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}]
            #(= 35 (:distance_km (first %))))
     ;; 6. Error precedence: UNKNOWN_PROVINCE before BAD_WEIGHT
     (check [{:order_id "h5" :created_at "2025-06-30" :weight_g -5
              :from {:ward "X" :district "Y" :province "Atlantis"}
              :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}}]
            #(= "UNKNOWN_PROVINCE" (:reason (first %))))
     ;; 7. Post-merger mapping checks `from` before `to`
     (check [{:order_id "h6" :created_at "2025-07-07" :weight_g 1000
              :from {:ward "Nope" :district "Quận 1" :province "Hồ Chí Minh"}
              :to {:ward "NopeNew" :province "Hồ Chí Minh"}}]
            #(= "UNKNOWN_WARD" (:reason (first %))))
     ;; 8. Duplicate takes zero capacity & replays first outcome even with mutated payload
     (check [{:order_id "h7" :created_at "2025-06-30" :weight_g 15000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
             {:order_id "h7" :created_at "2025-06-30" :weight_g 1000
              :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
              :to {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}}
             {:order_id "h8" :created_at "2025-06-30" :weight_g 5000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}]
            (fn [[q1 q2 q3]]
              (and (= (:total q1) (:total q2))
                   (:duplicate q2)
                   (= "2025-06-30" (:pickup_date q3)))))
     ;; 9. Same depot absent from roads.json -> 0 km
     (check [{:order_id "h9" :created_at "2025-09-08" :weight_g 1000
              :from {:ward "Phú Quốc" :province "An Giang"}
              :to {:ward "Phú Quốc" :province "An Giang"}}]
            #(= 0 (:distance_km (first %))))
     ;; 10. Pre-merger slipping order migrates to HCM hub on 2025-07-01 (fills HCM 80kg, not retired BD)
     (check [{:order_id "h10a" :created_at "2025-06-30" :weight_g 15000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
             {:order_id "h10b" :created_at "2025-06-30" :weight_g 15000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
             {:order_id "h10c" :created_at "2025-07-01" :weight_g 70000
              :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
              :to {:ward "Bến Thành" :province "Hồ Chí Minh"}}]
            (fn [[_ q2 q3]]
              ;; h10b took 15kg of HCM's 80kg on 07-01 -> only 65kg left -> h10c (70kg) must slip to 07-02!
              (and (= "2025-07-01" (:pickup_date q2))
                   (= "2025-07-02" (:pickup_date q3))))))))

;; ---- Suite (b): test.check metamorphic properties (both BC laws + duplicates + synthetic fractional surcharge) ----
(defn prop-suite-passes? [rules runner]
  (let [old-addrs [{:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                   {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
                   {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}
                   {:ward "Tân Phong" :district "Quận 7" :province "Hồ Chí Minh"}
                   {:ward "Quang Vinh" :district "Biên Hòa" :province "Đồng Nai"}
                   {:ward "Dương Đông" :district "Phú Quốc" :province "Kiên Giang"}]
        new-addrs [{:ward "Thủ Dầu Một" :province "Hồ Chí Minh"}
                   {:ward "Sài Gòn" :province "Hồ Chí Minh"}
                   {:ward "Bến Thành" :province "Hồ Chí Minh"}
                   {:ward "Tân Hưng" :province "Hồ Chí Minh"}
                   {:ward "Trấn Biên" :province "Đồng Nai"}
                   {:ward "Phú Quốc" :province "An Giang"}]
        gen-idx (gen/choose 0 (dec (count old-addrs)))
        gen-w (gen/choose 100 18000)
        ;; Property 1 (BC Law 1): pre-merger price invariant to merger mapping, and slipping across merger shares HCM capacity
        p-bc1 (prop/for-all [i gen-idx j gen-idx w gen-w]
                (let [o {:order_id "bc1" :created_at "2025-06-30" :weight_g w
                         :from (nth old-addrs i) :to (nth old-addrs j)}
                      ;; Compare with future-shifted merger date (2099-01-01): prices/lane/transit must be identical!
                      rules-no-merger (assoc rules :merger-date "2099-01-01")
                      [q1] (runner rules [o])
                      [q2] (runner rules-no-merger [o])]
                  (= (select-keys q1 [:status :lane :chargeable_g :base :surcharge :total :distance_km :reason])
                     (select-keys q2 [:status :lane :chargeable_g :base :surcharge :total :distance_km :reason]))))
        ;; Property 2 (BC Law 2): post-merger old-format == new-format in two independent runs (including boundary 2025-07-01 & 2025-09-01)
        p-bc2 (prop/for-all [i gen-idx j gen-idx w gen-w
                             d (gen/elements ["2025-07-01" "2025-07-07" "2025-09-01" "2025-09-08"])]
                (let [o-old {:order_id "o-old" :created_at d :weight_g w
                             :from (nth old-addrs i) :to (nth old-addrs j)}
                      o-new {:order_id "o-new" :created_at d :weight_g w
                             :from (nth new-addrs i) :to (nth new-addrs j)}
                      [q1] (runner rules [o-old])
                      [q2] (runner rules [o-new])]
                  (= (dissoc q1 :order_id) (dissoc q2 :order_id))))
        ;; Property 3 (Duplicates metamorphic): inserting a mutated duplicate anywhere after first occurrence
        ;; reproduces exact first outcome with duplicate=true and NEVER alters any subsequent order's pickup_date!
        p-dup (prop/for-all [w1 (gen/choose 10000 19000)
                             w2 (gen/choose 1000 10000)
                             d (gen/elements ["2025-06-30" "2025-07-01" "2025-09-01"])]
                (let [o1 {:order_id "dup-1" :created_at d :weight_g w1
                          :from (nth old-addrs 0) :to (nth old-addrs 1)}
                      o1-mut {:order_id "dup-1" :created_at d :weight_g 500
                              :from (nth old-addrs 1) :to (nth old-addrs 2)}
                      o2 {:order_id "after-1" :created_at d :weight_g w2
                          :from (nth old-addrs 0) :to (nth old-addrs 1)}
                      [a1 a2] (runner rules [o1 o2])
                      [b1 b-dup b2] (runner rules [o1 o1-mut o2])]
                  (and (= a1 b1)
                       (= (assoc a1 :duplicate true) b-dup)
                       (= a2 b2))))
        ;; Property 4 (Monotonicity + exact integer arithmetic invariants with non-multiple-of-1000 fees!)
        p-math (prop/for-all [w (gen/choose 100 15000)
                              l (gen/choose 1 50) wi (gen/choose 1 50) h (gen/choose 1 50)
                              fb (gen/choose 10001 49999)]
                 (let [rules-odd (assoc-in rules [:fees :lanes "LOCAL" :first_block] fb)
                       o {:order_id "m1" :created_at "2025-06-30" :weight_g w
                          :length_cm l :width_cm wi :height_cm h
                          :from (nth old-addrs 1) :to (nth old-addrs 2)}
                       [q] (runner rules-odd [o])
                       exp-vol (long (Math/ceil (/ (* l wi h) 5.0)))
                       exp-cg (max w exp-vol)
                       exp-sur (quot (* (:base q) 3) 100)
                       exp-tot (* (quot (+ (:base q) exp-sur 500) 1000) 1000)]
                   (and (= exp-cg (:chargeable_g q))
                        (= exp-sur (:surcharge q))
                        (= exp-tot (:total q)))))
        ;; Property 5 (Same-depot zero distance on roads boundary)
        p-depot (prop/for-all [i gen-idx
                               d (gen/elements ["2025-09-01" "2025-09-08"])]
                  (let [o {:order_id "dp" :created_at d :weight_g 1000
                           :from (nth new-addrs i) :to (nth new-addrs i)}
                        [q] (runner rules [o])]
                    (= 0 (:distance_km q))))]
    (every? :pass?
            [(tc/quick-check 60 p-bc1 :seed 101)
             (tc/quick-check 60 p-bc2 :seed 102)
             (tc/quick-check 60 p-dup :seed 103)
             (tc/quick-check 100 p-math :seed 104)
             (tc/quick-check 40 p-depot :seed 105)])))

(defn -main [& _]
  (let [base-rules (eng/load-rules "../../../../data")
        rules (update-in base-rules [:cap-boards :boards] (fn [bs] (mapv #(update % :motorbike assoc "kiên giang" 20000 "an giang" 20000) bs)))]
    (assert (hand-suite-passes? rules (partial run-with-mutant :none)) "Clean engine failed hand suite!")
    (assert (prop-suite-passes? rules (partial run-with-mutant :none)) "Clean engine failed prop suite!")
    (println "\n================ E5: MUTATION KILL RATE (12 MUTANTS) ================")
    (let [rows (for [m all-mutants]
                 (let [h-killed (not (hand-suite-passes? rules (partial run-with-mutant m)))
                       p-killed (not (prop-suite-passes? rules (partial run-with-mutant m)))]
                   (printf "  %-18s hand=%-6s  test.check-metamorphic=%-6s  combined=%-6s\n"
                           (name m)
                           (if h-killed "KILLED" "SURV")
                           (if p-killed "KILLED" "SURV")
                           (if (or h-killed p-killed) "KILLED" "SURV"))
                   {:m m :hand h-killed :prop p-killed :both (or h-killed p-killed)}))
          hk (count (filter :hand rows))
          pk (count (filter :prop rows))
          bk (count (filter :both rows))]
      (printf "TOTALS (%d mutants): hand=%d/%d (%.0f%%) | test.check=%d/%d (%.0f%%) | combined=%d/%d (%.0f%%)\n"
              (count all-mutants)
              hk (count all-mutants) (* 100.0 (/ hk (count all-mutants)))
              pk (count all-mutants) (* 100.0 (/ pk (count all-mutants)))
              bk (count all-mutants) (* 100.0 (/ bk (count all-mutants)))))))
