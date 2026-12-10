(ns delivery.properties-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.normalize :as norm]
            [delivery.core.trace :as trace]
            [delivery.shell.data :as data]
            [delivery.shell.stream :as stream])
  (:import [java.io BufferedReader BufferedWriter StringReader StringWriter]
           [java.util HashMap]))

(def ^:private rules (data/load-rules "../data"))

(def ^:private seed
  (if-let [s (System/getenv "TEST_CHECK_SEED")]
    (Long/parseLong s)
    20261128))

(def ^:private old-addrs
  [{:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
   {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
   {:ward "Bến Thành" :district "Quận 1" :province "Hồ Chí Minh"}
   {:ward "Tân Phong" :district "Quận 7" :province "Hồ Chí Minh"}
   {:ward "Quang Vinh" :district "Biên Hòa" :province "Đồng Nai"}
   {:ward "Hàng Bạc" :district "Hoàn Kiếm" :province "Hà Nội"}
   {:ward "Thạch Thang" :district "Hải Châu" :province "Đà Nẵng"}])

(def ^:private new-addrs
  [{:ward "Thủ Dầu Một" :province "Hồ Chí Minh"}
   {:ward "Sài Gòn" :province "Hồ Chí Minh"}
   {:ward "Bến Thành" :province "Hồ Chí Minh"}
   {:ward "Tân Hưng" :province "Hồ Chí Minh"}
   {:ward "Trấn Biên" :province "Đồng Nai"}
   {:ward "Hoàn Kiếm" :province "Hà Nội"}
   {:ward "Hải Châu" :province "Đà Nẵng"}])

(def ^:private old-new-pairs (mapv vector old-addrs new-addrs))

(def ^:private gen-date
  (gen/elements ["2025-06-20" "2025-06-28" "2025-06-30" "2025-07-01" "2025-07-07" "2025-08-31" "2025-09-08"]))

(def ^:private gen-weight
  (gen/frequency [[8 (gen/choose 500 25000)]
                  [1 (gen/elements [0 -10 1.5 "1500" true nil 1500.0000000000000001])]]))

(def ^:private gen-order
  (gen/let [id-idx (gen/choose 1 12)
            created-at gen-date
            weight gen-weight
            from (gen/elements (concat old-addrs new-addrs [{:province "Atlantis"}]))
            to (gen/elements (concat old-addrs new-addrs))]
    {:order_id (str "prop-" id-idx)
     :created_at created-at
     :weight_g weight
     :from from
     :to to}))

(defn- run-stream-in-memory [orders trace?]
  (let [in-str (apply str (map #(str (stream/write-json-line %) "\n") orders))
        sw (StringWriter.)
        tw (when trace? (StringWriter.))]
    (with-open [rdr (BufferedReader. (StringReader. in-str))
                wtr (BufferedWriter. sw)]
      (if trace?
        (with-open [trw (BufferedWriter. tw)]
          (stream/process-stream-traced! rules rdr wtr trw))
        (stream/process-stream-fast! rules rdr wtr)))
    {:stdout (.toString sw)
     :trace (when trace? (.toString tw))}))

(deftest streaming-matches-pure-reference-and-trace-fidelity-property-test
  (let [res (tc/quick-check
             60
             (prop/for-all [orders (gen/vector gen-order 1 25)]
               (let [pure-quotes (dispatch/quote-orders-pure rules (mapv norm/parse-order orders))
                     fast (run-stream-in-memory orders false)
                     traced (run-stream-in-memory orders true)
                     fast-quotes (mapv stream/read-json-line (str/split-lines (:stdout fast)))
                     traces (mapv stream/read-json-line (str/split-lines (:trace traced)))
                     quote-by-line (HashMap.)
                     mismatches (reduce (fn [acc [q tr]]
                                          (when (not (:duplicate tr))
                                            (.put quote-by-line (long (:line tr)) q))
                                          (if-let [err (trace/verify-trace-entry rules quote-by-line q tr)]
                                            (conj acc err)
                                            acc))
                                        []
                                        (map vector fast-quotes traces))]
                 (and (= (:stdout fast) (:stdout traced))
                      (= pure-quotes fast-quotes)
                      (empty? mismatches))))
             :seed seed)]
    (is (:pass? res) (pr-str res))))

(deftest ac07-rule-2-metamorphic-property-test
  (let [res (tc/quick-check
             60
             (prop/for-all [created-at (gen/elements ["2025-07-01" "2025-07-07" "2025-09-08"])
                            weight (gen/choose 100 18000)
                            [from-old from-new] (gen/elements old-new-pairs)
                            [to-old to-new] (gen/elements old-new-pairs)]
               (let [[q-old] (dispatch/quote-orders-pure
                              rules [(norm/parse-order {:order_id "a" :created_at created-at :weight_g weight :from from-old :to to-old})])
                     [q-new] (dispatch/quote-orders-pure
                              rules [(norm/parse-order {:order_id "b" :created_at created-at :weight_g weight :from from-new :to to-new})])]
                 (= (dissoc q-old :order_id) (dissoc q-new :order_id))))
             :seed seed)]
    (is (:pass? res) (pr-str res))))

(deftest ac08-duplicate-never-leaks-capacity-property-test
  (let [res (tc/quick-check
             60
             (prop/for-all [weights (gen/vector (gen/choose 5000 18000) 2 8)]
               (let [base-orders (mapv (fn [i w]
                                         {:order_id (str "cap-" i)
                                          :created_at "2025-06-30"
                                          :weight_g w
                                          :from (first old-addrs)
                                          :to (first old-addrs)})
                                       (range)
                                       weights)
                     ;; Insert mutated duplicates of order 0 after order 0
                     dup-copy {:order_id "cap-0" :created_at "2025-06-30" :weight_g 99999
                               :from {:province "Atlantis"} :to {:province "Narnia"}}
                     with-dups (into [(first base-orders) dup-copy dup-copy] (rest base-orders))
                     q-base (dispatch/quote-orders-pure rules (mapv norm/parse-order base-orders))
                     q-with-dups (dispatch/quote-orders-pure rules (mapv norm/parse-order with-dups))
                     q-non-dups (vec (remove :duplicate q-with-dups))]
                 (= q-base q-non-dups)))
             :seed seed)]
    (is (:pass? res) (pr-str res))))
