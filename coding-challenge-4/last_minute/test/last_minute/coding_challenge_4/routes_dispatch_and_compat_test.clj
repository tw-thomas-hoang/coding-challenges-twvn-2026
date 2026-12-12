(ns last-minute.coding-challenge-4.routes-dispatch-and-compat-test
  "Descriptive tests for AC-10 shortest routes, AC-05 hub slip and TOO_HEAVY date pinning,
  AC-07 backward compatibility rules 1 and 2, AC-08 quoted and rejected duplicate replay,
  and property-based equivalence between streaming and pure dispatch."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.core.routes :as routes]
            [last-minute.coding-challenge-4.core.temporal :as temporal]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.time LocalDate]))

(def ^:private sample-rules (data/load-rules "../data"))

(deftest shortest-route-finds-indirect-path-handles-ties-and-same-depot-absent-from-roads
  (testing "two-hop route through Binh Duong beats direct 120 km road between Binh Phuoc and Dong Nai"
    (is (= 110 (routes/shortest-route-km (:adjacency sample-rules) "bình phước" "đồng nai"))))

  (testing "equal-length shortest routes return the deterministic shared distance"
    (let [diamond {"a" [["b" 50] ["c" 40]]
                   "b" [["a" 50] ["d" 50]]
                   "c" [["a" 40] ["d" 60]]
                   "d" [["b" 50] ["c" 60]]}]
      (is (= 100 (routes/shortest-route-km diamond "a" "d")))))

  (testing "same depot is 0 km even when that depot has no edges in roads.json, while another depot is unreachable"
    (is (= 0 (routes/shortest-route-km (:adjacency sample-rules) "an giang" "an giang")))
    (is (nil? (routes/shortest-route-km (:adjacency sample-rules) "an giang" "hồ chí minh"))))

  (testing "roads effective date enables the 35 km distance result and changes the quoted total; earlier order has nil distance"
    (let [post-order (norm/parse-order
                      {:order_id "d1" :created_at "2025-09-08" :weight_g 1500
                       :from {:ward "Trấn Biên" :province "Đồng Nai"}
                       :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})
          pre-order (norm/parse-order
                     {:order_id "d2" :created_at "2025-08-31" :weight_g 1500
                      :from {:ward "Trấn Biên" :province "Đồng Nai"}
                      :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})
          q-post (first (dispatch/quote-orders-pure sample-rules [post-order]))
          q-pre (first (dispatch/quote-orders-pure sample-rules [pre-order]))]
      (is (= 35 (:distance_km q-post)))
      (is (= 36000 (:total q-post)))
      (is (nil? (:distance_km q-pre)))
      (is (= 37000 (:total q-pre))))))

(deftest shortest-route-can-fit-even-if-a-detour-exceeds-long
  (let [graph {"a" [["b" 25] ["c" 35]]
               "b" [["a" 25] ["c" Long/MAX_VALUE]]
               "c" [["a" 35] ["b" Long/MAX_VALUE]]}]
    (is (= 35 (routes/shortest-route-km graph "a" "c")))))

(deftest hub-dispatch-fills-exact-capacity-slips-across-board-increase-and-checks-too-heavy-on-order-date
  (let [tight-rules
        (assoc sample-rules
               :capacity-index
               (temporal/make-board-index
                [{:effective-from (LocalDate/parse "2025-06-01")
                  :motorbike-g {"bình dương" 60000 "hồ chí minh" 60000}
                  :truck-g {"nam" 100000}}
                 {:effective-from (LocalDate/parse "2025-06-29")
                  :motorbike-g {"bình dương" 80000 "hồ chí minh" 80000}
                  :truck-g {"nam" 100000}}]))
        mk (fn [id g]
             (norm/parse-order
              {:order_id id :created_at "2025-06-28" :weight_g g
               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
               :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}}))
        ;; Day 1 (06-28) has 60 kg; Day 2 (06-29) increases to 80 kg.
        ;; Order 1 (30 kg) + Order 2 (30 kg) fill 06-28 exactly.
        ;; Order 3 (70 kg) exceeds 06-28's 60 kg capacity -> TOO_HEAVY even though 06-29 has 80 kg, and takes 0 room.
        ;; Order 4 (60 kg) slips to 06-29 and fits inside 06-29's 80 kg board.
        [q1 q2 q3 q4] (dispatch/quote-orders-pure tight-rules
                                                  [(mk "cap-1" 30000)
                                                   (mk "cap-2" 30000)
                                                   (mk "cap-too-heavy" 70000)
                                                   (mk "cap-slip" 60000)])]
    (is (= "2025-06-28" (:pickup_date q1)))
    (is (= "2025-06-28" (:pickup_date q2)))
    (is (= "rejected" (:status q3)))
    (is (= "TOO_HEAVY" (:reason q3)))
    (is (= "2025-06-29" (:pickup_date q4)))))

(deftest large-orders-check-remaining-room-before-adding-booked-grams
  (let [day (LocalDate/parse "2025-06-28")
        rules (assoc sample-rules :capacity-index
                     (temporal/make-board-index
                      [(assoc-in (temporal/board-on-or-before (:capacity-index sample-rules) day)
                                 [:motorbike-g "bình dương"] 9000000000000000000)]))
        address {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
        orders (mapv (fn [[id grams]]
                       (norm/parse-order {:order_id id :created_at (str day)
                                          :weight_g grams :from address :to address}))
                     [["fits" 5000000000000000000]
                      ["slips" 5000000000000000000]
                      ["exact" 4000000000000000000]])
        pickups (fn [quotes] (mapv :pickup_date quotes))
        expected ["2025-06-28" "2025-06-29" "2025-06-28"]
        state (dispatch/make-stream-state rules)]
    (testing "the second order slips and leaves the remaining four quintillion grams free"
      (is (= expected (pickups (mapv #(dispatch/dispatch-order! rules state %) orders))))
      (is (= expected (pickups (dispatch/quote-orders-pure rules orders)))))))

(deftest backward-compatibility-preserves-pre-merger-price-and-matches-old-and-new-addresses-post-merger
  (testing "rule 1: pre-merger order can slip past merger day while retaining its lane, base, surcharge, and total"
    (let [mk (fn [id g]
               (norm/parse-order
                {:order_id id :created_at "2025-06-30" :weight_g g
                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                 :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}}))
          ;; Binh Duong motorbike hub is 20 kg on 06-30, merges into Ho Chi Minh (80 kg) on 07-01.
          [q1 q2] (dispatch/quote-orders-pure sample-rules [(mk "pre-1" 15000) (mk "pre-2" 15000)])]
      (is (= "2025-06-30" (:pickup_date q1)))
      (is (= "2025-07-01" (:pickup_date q2)))
      (is (= (:lane q1) (:lane q2)))
      (is (= (:base q1) (:base q2)))
      (is (= (:surcharge q1) (:surcharge q2)))
      (is (= (:total q1) (:total q2)))))

  (testing "rule 2: post-merger old, new, and mixed address formats give identical quotes from equal hub state"
    (let [old-ord (norm/parse-order
                   {:order_id "old-fmt" :created_at "2025-07-07" :weight_g 1500
                    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                    :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}})
          new-ord (norm/parse-order
                   {:order_id "new-fmt" :created_at "2025-07-07" :weight_g 1500
                    :from {:ward "Thủ Dầu Một" :province "Hồ Chí Minh"}
                    :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})
          mixed-ord (norm/parse-order
                     {:order_id "mix-fmt" :created_at "2025-07-07" :weight_g 1500
                      :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                      :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})
          q-old (dissoc (first (dispatch/quote-orders-pure sample-rules [old-ord])) :order_id)
          q-new (dissoc (first (dispatch/quote-orders-pure sample-rules [new-ord])) :order_id)
          q-mix (dissoc (first (dispatch/quote-orders-pure sample-rules [mixed-ord])) :order_id)]
      (is (= q-old q-new))
      (is (= q-old q-mix)))))

(deftest pickup-day-transitions-share-correct-capacity-without-repricing
  (let [quote-all (fn [orders]
                    (let [state (dispatch/make-stream-state sample-rules)]
                      (mapv #(dispatch/dispatch-order! sample-rules state (norm/parse-order %)) orders)))
        order (fn [id day grams from to]
                {:order_id id :created_at day :weight_g grams :from from :to to})]
    (testing "a later-dated arrival books the merged hub before a slipping old order"
      (let [old {:province "Bình Dương" :district "Thủ Dầu Một" :ward "Phú Cường"}
            new {:province "Hồ Chí Minh" :ward "Thủ Dầu Một"}
            ;; The first arrival leaves only 5 kg at the merged hub on July 1.
            quotes (quote-all [(order "merged" "2025-07-01" 75000 new new)
                           (order "old-fit" "2025-06-30" 15000 old old)
                           (order "old-slip" "2025-06-30" 15000 old old)])]
        (is (= [["2025-07-01" "2025-07-01" "LOCAL" 459000 13770 473000]
                ["2025-06-30" "2025-06-30" "LOCAL" 99000 2970 102000]
                ["2025-07-02" "2025-07-02" "LOCAL" 99000 2970 102000]]
               (mapv (juxt :pickup_date :promised_date :lane :base :surcharge :total) quotes)))))
    (testing "a pre-roads truck slips into the activation day without changing its quote"
      (let [from {:province "Đồng Nai" :ward "Trấn Biên"}
            to {:province "Hồ Chí Minh" :ward "Sài Gòn"}
            quotes (quote-all [(order "truck-fit" "2025-08-31" 60000 from to)
                           (order "truck-slip" "2025-08-31" 60000 from to)
                           (order "bike" "2025-09-01" 1500 from to)])]
        (is (= [["2025-08-31" "2025-09-02" nil 620000 37200 657000]
                ["2025-09-01" "2025-09-03" nil 620000 37200 657000]
                ["2025-09-01" "2025-09-03" 35 35000 1050 36000]]
               (mapv (juxt :pickup_date :promised_date :distance_km :base :surcharge :total) quotes)))))))

(deftest duplicate-orders-replay-first-quoted-or-rejected-output-without-consuming-capacity
  (let [valid-1 (norm/parse-order
                 {:order_id "dup-q" :created_at "2025-06-30" :weight_g 15000
                  :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                  :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
        valid-1-mutated-dup (norm/parse-order
                             {:order_id "dup-q" :created_at "2025-06-30" :weight_g -999
                              :from {:province "Atlantis"} :to {:province "Atlantis"}})
        rejected-1 (norm/parse-order
                    {:order_id "dup-r" :created_at "2025-06-30" :weight_g 0
                     :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                     :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
        rejected-1-valid-dup (norm/parse-order
                              {:order_id "dup-r" :created_at "2025-06-30" :weight_g 10000
                               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                               :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
        tight-fit (norm/parse-order
                   {:order_id "fit-after-dups" :created_at "2025-06-30" :weight_g 5000
                    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                    :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}})
        [q1 q1-dup r1 r1-dup q-fit]
        (dispatch/quote-orders-pure sample-rules [valid-1 valid-1-mutated-dup rejected-1 rejected-1-valid-dup tight-fit])]
    (is (= false (:duplicate q1)))
    (is (= (assoc q1 :duplicate true) q1-dup))
    (is (= "rejected" (:status r1)))
    (is (= "BAD_WEIGHT" (:reason r1)))
    (is (= (assoc r1 :duplicate true) r1-dup))
    ;; Binh Duong hub has 20 kg on 06-30: 15 kg (valid-1) + 5 kg (tight-fit) = 20 kg -> stays on 06-30!
    (is (= "2025-06-30" (:pickup_date q-fit)))))

(deftest streaming-dispatcher-matches-pure-reference-for-generated-weights-and-repeated-ids
  (let [order-gen (gen/let [id-num (gen/choose 1 8)
                            w (gen/elements [5000 10000 15000 25000 0])]
                    (norm/parse-order
                     {:order_id (str "prop-" id-num)
                      :created_at "2025-06-30"
                      :weight_g w
                      :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                      :to {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}}))
        res (tc/quick-check
             100
             (prop/for-all [orders (gen/vector order-gen 1 25)]
               (let [pure-out (dispatch/quote-orders-pure sample-rules orders)
                     st (dispatch/make-stream-state sample-rules)
                     stream-out (mapv #(dispatch/dispatch-order! sample-rules st %) orders)]
                 (= pure-out stream-out)))
             :seed 20261208)]
    (is (:pass? res) (pr-str res))))
