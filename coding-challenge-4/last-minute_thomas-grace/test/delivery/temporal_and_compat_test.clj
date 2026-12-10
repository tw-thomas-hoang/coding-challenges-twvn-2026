(ns delivery.temporal-and-compat-test
  (:require [clojure.test :refer [deftest is testing]]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.domain :as domain]
            [delivery.core.normalize :as norm]
            [delivery.core.routes :as routes]
            [delivery.shell.data :as data]))

(def ^:private rules (data/load-rules "../data"))

(deftest ac07-rule-1-old-orders-keep-their-price-and-slip-across-merger-test
  (testing "Pre-merger order keeps pre-merger lane/price even when capacity slips across 2025-07-01"
    (let [o1 {:order_id "m-1" :created_at "2025-06-30" :weight_g 15000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
          o2 (assoc o1 :order_id "m-2")
          [q1 q2] (dispatch/quote-orders-pure rules (mapv norm/parse-order [o1 o2]))]
      ;; Bình Dương motorbike hub is 20 kg on 2025-06-30, so o2 (15+15=30 > 20) slips to 2025-07-01
      ;; On 2025-07-01 it draws from merged Hồ Chí Minh hub (80 kg), but keeps its pre-merger price!
      (is (= "2025-06-30" (:pickup_date q1)))
      (is (= "2025-07-01" (:pickup_date q2)))
      (is (= "2025-07-02" (:promised_date q2)))
      (is (= (select-keys q1 [:lane :chargeable_g :base :surcharge :total :distance_km])
             (select-keys q2 [:lane :chargeable_g :base :surcharge :total :distance_km]))))))

(deftest ac07-rule-2-old-and-new-addresses-give-same-quote-post-merger-test
  (testing "Old format, new format, and mixed format produce identical quotes in equal-state runs"
    (let [ord-old {:order_id "compat-old" :created_at "2025-07-07" :weight_g 1500
                   :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                   :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}}
          ord-new {:order_id "compat-new" :created_at "2025-07-07" :weight_g 1500
                   :from {:ward "Thủ Dầu Một" :province "Hồ Chí Minh"}
                   :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}
          ord-mix {:order_id "compat-mix" :created_at "2025-07-07" :weight_g 1500
                   :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                   :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}
          [q-old] (dispatch/quote-orders-pure rules [(norm/parse-order ord-old)])
          [q-new] (dispatch/quote-orders-pure rules [(norm/parse-order ord-new)])
          [q-mix] (dispatch/quote-orders-pure rules [(norm/parse-order ord-mix)])]
      (is (= (dissoc q-old :order_id) (dissoc q-new :order_id)))
      (is (= (dissoc q-old :order_id) (dissoc q-mix :order_id))))))

(deftest ac05-hub-fills-up-exact-fit-and-rejected-takes-no-room-test
  (testing "Day fills exactly to capacity, +1 g slips, and rejected order consumes 0 g"
    (let [mk (fn [id w]
               {:order_id id :created_at "2025-06-28" :weight_g w
                :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
                :to {:ward "Tân Phong" :district "Quận 7" :province "Hồ Chí Minh"}})
          ;; Hồ Chí Minh motorbike hub is 60,000 g on 2025-06-28
          [q1 q2 q-rej q3 q4]
          (dispatch/quote-orders-pure
           rules
           (mapv norm/parse-order
                [(mk "c-1" 30000)
                 (mk "c-2" 30000) ;; fills 60,000 exactly
                 (mk "c-rej" 70000) ;; TOO_HEAVY -> takes no capacity
                 (mk "c-3" 1) ;; must slip to 2025-06-29
                 (mk "c-4" 60000)]))] ;; 2025-06-29 has 1 g used, so 60,000 g slips to 2025-06-30
      (is (= "2025-06-28" (:pickup_date q1)))
      (is (= "2025-06-28" (:pickup_date q2)))
      (is (= "TOO_HEAVY" (:reason q-rej)))
      (is (= "2025-06-29" (:pickup_date q3)))
      (is (= "2025-06-30" (:pickup_date q4))))))

(deftest ac08-duplicate-order-replays-first-quote-and-takes-no-capacity-test
  (testing "Duplicate quoted and rejected orders replay first output even if payload changes"
    (let [o1 {:order_id "dup-1" :created_at "2025-06-30" :weight_g 15000
              :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
              :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
          o1-dup-changed {:order_id "dup-1" :created_at "2025-09-08" :weight_g 999999
                          :from {:province "Atlantis"} :to {:province "Narnia"}}
          ;; If dup took capacity, o2 (5,000 g) would slip from 20 kg Bình Dương hub; it must fit on 06-30!
          o2 (assoc o1 :order_id "after-dup" :weight_g 5000)
          bad-1 {:order_id "dup-bad" :created_at "2025-06-20" :weight_g 1000
                 :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
                 :to {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}}
          bad-1-dup-valid {:order_id "dup-bad" :created_at "2025-06-30" :weight_g 1000
                           :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
                           :to {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}}
          [q1 q1-dup q2 qr1 qr1-dup]
          (dispatch/quote-orders-pure rules (mapv norm/parse-order [o1 o1-dup-changed o2 bad-1 bad-1-dup-valid]))]
      (is (false? (:duplicate q1)))
      (is (= (assoc q1 :duplicate true) q1-dup))
      (is (= "2025-06-30" (:pickup_date q2)))
      (is (= "NO_PRICE_BOARD" (:reason qr1)))
      (is (= (assoc qr1 :duplicate true) qr1-dup)))))

(deftest ac10-indirect-route-beats-direct-and-distance-boundaries-test
  (testing "Bình Phước -> Bình Dương -> Đồng Nai (110 km) beats direct 120 km road"
    (let [[dist path] (routes/shortest-route (:roads rules) "bình phước" "đồng nai")]
      (is (= (domain/distance-km 110) dist))
      (is (= ["bình phước" "bình dương" "đồng nai"] path))))

  (testing "Same depot is 0 km even if absent from roads.json; different missing depot is nil"
    (is (= [(domain/distance-km 0) ["an giang"]] (routes/shortest-route (:roads rules) "an giang" "an giang")))
    (is (nil? (routes/shortest-route (:roads rules) "an giang" "hồ chí minh"))))

  (testing "Distance rule boundaries: 35 km motorbike vs 70 km truck, extra_day_km, pre-roads null"
    (let [o-35 {:order_id "r-35" :created_at "2025-09-08" :weight_g 1500
                :from {:ward "Trấn Biên" :province "Đồng Nai"}
                :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}
          o-pre-roads (assoc o-35 :order_id "r-pre" :created_at "2025-08-31")
          o-long {:order_id "r-long" :created_at "2025-09-08" :weight_g 1000
                  :from {:ward "Hoàn Kiếm" :province "Hà Nội"}
                  :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}
          [q35 qpre qlong] (dispatch/quote-orders-pure rules (mapv norm/parse-order [o-35 o-pre-roads o-long]))]
      ;; 35 km <= motorbike_max_km (35): petrol 21,150 (1 step = 3%), total 36,000
      (is (= 35 (:distance_km q35)))
      (is (= 36000 (:total q35)))
      ;; Pre-roads (2025-08-31): lane SAME_REGION -> truck (diesel 20,480, 2 steps = 6%), total 37,000, distance_km null
      (is (nil? (:distance_km qpre)))
      (is (= 37000 (:total qpre)))
      ;; 1,630 km => floor(1630/500) = +3 extra days + 3 CROSS_REGION transit days = +6 days -> 2025-09-14
      (is (= 1630 (:distance_km qlong)))
      (is (= "2025-09-14" (:promised_date qlong))))))
