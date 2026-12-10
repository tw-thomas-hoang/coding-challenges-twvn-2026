(ns threeway.live-cap-test
  (:require [clojure.test :refer [deftest is run-tests]]
            [malli.instrument :as mi]
            [threeway.common :as c]
            [threeway.malli-maps :as mm]
            [threeway.plain-maps :as pm]
            [threeway.unit-records :as ur])
  (:import [java.time LocalDate]))

(def base-rules
  (let [r (c/load-raw-rules (System/getenv "CC4_DATA"))
        hi-board {:effective_from (LocalDate/parse "2025-10-01") :petrol 26000 :diesel 25000}
        pre-board {:effective_from (LocalDate/parse "2025-09-10") :petrol 26000 :diesel 25000}]
    (-> r
        (update :fuel-boards #(c/make-board-index (concat (:boards %) [pre-board hi-board])))
        (assoc-in [:fees :cap_override] {:effective_from (LocalDate/parse "2025-10-01") :cap_percent 9}))))

(def post-order
  {:order_id "cap-post" :created_at "2025-10-05" :weight_g 1000
   :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
   :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})

(def pre-order
  {:order_id "cap-pre" :created_at "2025-09-15" :weight_g 1000
   :from {:ward "Sài Gòn" :province "Hồ Chí Minh"}
   :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}})

(deftest plain-maps-date-effective-cap-test
  ;; Pre-2025-10-01 stays at 15% of 15,000 = 2,250; post-2025-10-01 caps at 9% = 1,350
  (is (= 2250 (:surcharge (pm/evaluate-order base-rules pre-order))))
  (is (= 1350 (:surcharge (pm/evaluate-order base-rules post-order)))))

(deftest malli-maps-date-effective-cap-test
  (mi/instrument! {:filters [(mi/-filter-ns 'threeway.malli-maps)]})
  (try
    (let [r (mm/adapt-rules base-rules)]
      (is (= 2250 (:quote/surcharge-vnd (mm/evaluate-order r pre-order))))
      (is (= 1350 (:quote/surcharge-vnd (mm/evaluate-order r post-order)))))
    (finally (mi/unstrument!))))

(deftest unit-records-date-effective-cap-test
  (mi/instrument! {:filters [(mi/-filter-ns 'threeway.unit-records)]})
  (try
    (let [r (ur/adapt-rules base-rules)]
      (is (= 2250 (:vnd (:surcharge (ur/evaluate-order r pre-order)))))
      (is (= 1350 (:vnd (:surcharge (ur/evaluate-order r post-order))))))
    (finally (mi/unstrument!))))
