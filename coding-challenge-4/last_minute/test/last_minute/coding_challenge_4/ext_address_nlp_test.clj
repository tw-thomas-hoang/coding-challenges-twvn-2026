(ns last-minute.coding-challenge-4.ext-address-nlp-test
  "Unit tests for the deterministic Vietnamese address gazetteer, prefix-preserving
  disambiguation, ward-point attachment, and PII redaction (no house or phone numbers logged)."
  (:require [clojure.data.csv :as csv]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(def ^:private gaz (anlp/load-gazetteer "../data" "data/ext"))

(def ^:private abstaining-addresses
  "Addresses that must abstain as written. A rewrite that keeps the same administrative
  tokens must never turn one of them into `:auto`."
  ["P. Bến Nghé, Q.7, TP.HCM"
   "7, Bến Nghé, HCM"
   "P. Hàng Đào, Hà Nội, Q.7"
   "TP.HCM, Q.1, Q.7, P. Tân Quy"
   "P. Tân Phú, Tỉnh Đồng Nai, Phường Bình Phước"
   "Hẻm 8, P. Bình Phước, P. Tân Phú"
   "Hẻm 8, P. Bình Phước, Tỉnh Đồng Nai, P. Tân Phú"
   "Hẻm 4 Q7, Hà Nội, P. Hàng Đào"
   "Hẻm 4 TX. Hội An, Đà Nẵng, P. Thạch Thang"
   "Hẻm 4 Thị xã Hội An, Đà Nẵng, P. Thạch Thang"
   "Hẻm 4 P2, P4, TP.HCM"
   "Hẻm 4 Xã Bình Phước, P. Tân Phú"
   "Q. Ba Đình, Hà Nội, P. Hàng Đào"
   "Đồng Nai, P. Sài Gòn, TP. Hồ Chí Minh"])

(defn- permutations [xs]
  (if (empty? xs)
    [[]]
    (for [i (range (count xs))
          more (permutations (into (subvec xs 0 i) (subvec xs (inc i))))]
      (into [(nth xs i)] more))))

(defn- reorderings
  "Returns every order of the comma-separated parts of `raw`, joined with `\", \"`."
  [raw]
  (map #(str/join ", " %) (permutations (str/split raw #", "))))

(defn- comma-drops
  "Returns `raw` with one comma replaced by a space, for each comma that precedes a
  tagged part: every brief section 2.2 prefix, dotted, spelled out, or attached to a
  number such as `Q7` or `P2`."
  [raw]
  (let [parts (str/split raw #", ")]
    (for [i (range 1 (count parts))
          :when (re-find #"(?iU)^(?:(?:p|x|q|h|tt|tx|tp)[.\d\s]|(?:phường|xã|thị trấn|quận|huyện|thị xã|thành phố|tỉnh)\b)"
                         (nth parts i))]
      (str (str/join ", " (subvec parts 0 i)) " " (str/join ", " (subvec parts i))))))

(def ^:private spellings
  "Rewrites the brief allows in input names: case, and Unicode NFD instead of NFC."
  {:upper #(.toUpperCase ^String % Locale/ROOT)
   :lower #(.toLowerCase ^String % Locale/ROOT)
   :nfd #(Normalizer/normalize ^String % Normalizer$Form/NFD)})

(deftest post-merger-wards-respect-explicit-source-districts
  (doseq [raw (reorderings "Q.1, TP.HCM, P. Tân Hưng")]
    (testing raw
      (is (= :fallback (:route (anlp/parse-deterministic gaz raw))))))
  (is (= :auto (:route (anlp/parse-deterministic gaz "Q.7, TP.HCM, P. Tân Hưng"))))
  (let [[header & data] (csv/read-csv (slurp "../data/mapping.csv"))
        rows (map #(zipmap (map keyword header) %) data)
        wards (group-by (juxt :new_province :new_ward) rows)
        districts (distinct (map :old_district rows))]
    (doseq [[[province ward] sources] wards
            :let [source-districts (set (map :old_district sources))
                  district (first (remove source-districts districts))
                  tagged (if (str/starts-with? district "Quận ") district (str "Quận " district))]
            raw (reorderings (str tagged ", Tỉnh " province ", P. " ward))]
      (testing raw
        (is (= :fallback (:route (anlp/parse-deterministic gaz raw))))))))

(deftest mapped-old-ward-retains-its-district
  ;; The public mapping places Bến Nghé in District 1 and maps it to Sài Gòn.
  (doseq [[raw expected]
          [["P. Bến Nghé, Q.1, TP.HCM"
            {:province "hồ chí minh" :district "1" :ward "bến nghé"}]
           ["P. Sai Gon, HCM"
            {:province "hồ chí minh" :district nil :ward "sài gòn"}]]]
    (testing raw
      (let [result (anlp/parse-deterministic gaz raw)]
        (is (= :auto (:route result)))
        (is (= expected (:address result))))))

  (testing "the same ward cannot be auto-accepted under a conflicting known district"
    (let [result (anlp/parse-deterministic gaz "P. Bến Nghé, Q.7, TP.HCM")]
      (is (= :fallback (:route result)))
      (is (nil? (get-in result [:address :ward]))))))

(deftest pii-redaction-strips-phone-numbers-and-house-alley-numbers
  (testing "phone numbers and house/alley numbers are never preserved in redacted-preview"
    (let [raw "Số 12/4 ngõ 85 ngách 3 phố Hàng Bạc, P. Hàng Bạc, Q. Hoàn Kiếm, TP. Hà Nội gọi 0909123456"
          redacted (anlp/redact-pii raw)]
      (is (not (str/includes? redacted "0909123456")))
      (is (not (str/includes? redacted "12/4")))
      (is (not (str/includes? redacted "85")))
      (is (str/includes? redacted "Hàng Bạc")))))

(deftest deterministic-parser-resolves-structured-address-road-access-and-ward-point
  (testing "Hanoi 3-level street+alley line resolves structured input, :alley access, and ward point"
    (let [res (anlp/parse-deterministic
               gaz
               "Số 12/4 ngõ 85 ngách 3 phố Hàng Bạc, P. Hàng Bạc, Q. Hoàn Kiếm, TP. Hà Nội")]
      (is (= :auto (:route res)))
      (is (= :deterministic (:method res)))
      (is (= :alley (:road-access res)))
      (is (= {:province "hà nội" :district "hoàn kiếm" :ward "hàng bạc"} (:address res)))
      (is (= :ok (get-in res [:point :status])))
      (is (= :seeded-ward-point (get-in res [:point :precision])))))

  (testing "HCMC hẻm line with alias resolves structured input, :alley access, and HCMC ward point"
    (let [res (anlp/parse-deterministic
               gaz
               "Hẻm 212/15/4B Nguyễn Trãi, P. Phạm Ngũ Lão, Q. 1, TP.HCM")]
      (is (= :auto (:route res)))
      (is (= :alley (:road-access res)))
      (is (= {:province "hồ chí minh" :district "1" :ward "phạm ngũ lão"} (:address res)))
      (is (= :ok (get-in res [:point :status])))))

  (testing "post-merger collision P. Hoàn Kiếm, Hà Nội preserves P. prefix so it resolves as new ward, not old district"
    (let [res (anlp/parse-deterministic
               gaz
               "Số 5 Đinh Tiên Hoàng, P. Hoàn Kiếm, TP. Hà Nội")]
      (is (= :auto (:route res)))
      (is (= {:province "hà nội" :district nil :ward "hoàn kiếm"} (:address res)))
      (is (= :ok (get-in res [:point :status])))))

  (testing "unmatched or typo input fails closed to :fallback"
    (let [res (anlp/parse-deterministic gaz "Hẻm 8, P. Tan Phng, Q. 7, HCM")]
      (is (= :fallback (:route res))))))

(deftest reordered-administrative-tokens-preserve-district-ward-consistency
  (doseq [order [[0 1 2] [0 2 1] [1 0 2] [1 2 0] [2 0 1] [2 1 0]]
          district ["1" "7"]]
    (let [parts ["P. Bến Nghé" (str "Q." district) "TP.HCM"]
          raw (str/join ", " (map parts order))
          result (anlp/parse-deterministic gaz raw)]
      (testing raw
        (if (= "1" district)
          (do
            (is (= :auto (:route result)))
            (is (= {:province "hồ chí minh" :district "1" :ward "bến nghé"}
                   (:address result))))
          (do
            (is (= [:fallback :district-ward-conflict]
                   ((juxt :route :reason) result)))
            (is (nil? (get-in result [:address :ward])))))))))

(deftest reordered-unambiguous-names-do-not-drop-a-known-district
  (doseq [raw ["7, P. Bến Nghé, HCM" "Q.7, Bến Nghé, HCM" "7, Bến Nghé, HCM"]]
    (testing raw
      (let [result (anlp/parse-deterministic gaz raw)]
        (is (= [:fallback :district-ward-conflict]
               ((juxt :route :reason) result)))
        (is (nil? (get-in result [:address :ward]))))))
  (let [result (anlp/parse-deterministic gaz "1, Bến Nghé, HCM")]
    (is (= :auto (:route result)))
    (is (= {:province "hồ chí minh" :district "1" :ward "bến nghé"} (:address result)))))

(deftest province-selection-respects-tags-and-mapped-wards
  (doseq [raw ["12 Đường A, P. Bình Phước, X. Tân Phú"
               "Đồng Naii, P. Bình Phước, Tân Phú"
               "Hẻm 8, P. Bình Phước, P. Tân Phú"
               "Tỉnh Đồng Nai, Tỉnh Bình Phước, P. Bình Phước"]]
    (testing raw
      (let [result (anlp/parse-deterministic gaz raw)]
        (is (= :fallback (:route result)))
        (is (nil? (get-in result [:address :province]))))))
  (doseq [raw ["12 Đường A, Đồng Nai, Bình Phước"
               "12 Đường A, Tỉnh Đồng Nai, Bình Phước"]]
    (testing raw
      (let [result (anlp/parse-deterministic gaz raw)]
        (is (= :auto (:route result)))
        (is (= {:province "đồng nai" :district nil :ward "bình phước"} (:address result)))))))

(deftest explicit-province-must-account-for-competing-bare-province-names
  (doseq [seed ["Đồng Nai, P. Sài Gòn, TP. Hồ Chí Minh"
               "Dong Nai, P. Sai Gon, TP. Ho Chi Minh"]
          raw (reorderings seed)
          threshold [0.0 0.85]]
    (testing raw
      (is (= [:fallback :ambiguous-province
              {:province nil :district nil :ward nil}]
             ((juxt :route :reason :address)
              (anlp/parse-deterministic gaz raw threshold))))))
  (doseq [raw ["Bình Phước, Tỉnh Đồng Nai"
               "Tỉnh Đồng Nai, Bình Phước"
               "Binh Phuoc, Tỉnh Đồng Nai"
               "Tỉnh Đồng Nai, Binh Phuoc"]]
    (testing raw
      (is (= [:auto {:province "đồng nai" :district nil :ward "bình phước"}]
             ((juxt :route :address) (anlp/parse-deterministic gaz raw))))))
  (is (= [:auto {:province "hồ chí minh" :district nil :ward "sài gòn"}]
         ((juxt :route :address)
          (anlp/parse-deterministic gaz "Hồ Chí Minh, P. Sài Gòn, TP. Hồ Chí Minh")))))

(deftest explicit-districts-must-agree-with-the-province-and-each-other
  ;; The public mapping puts Hàng Đào in Hoàn Kiếm and Tân Quy in District 7.
  (doseq [[raw reason] [["Q.7, Hà Nội, P. Hàng Đào" :district-province-conflict]
                        ["P. Hàng Đào, Hà Nội, Q.7" :district-province-conflict]
                        ["TP.HCM, Q.7, Q.1, P. Tân Quy" :ambiguous-district]
                        ["TP.HCM, Q.1, Q.7, P. Tân Quy" :ambiguous-district]
                        ;; Ba Đình is a real district the public mapping does not list.
                        ["Q. Ba Đình, Hà Nội, P. Hàng Đào" :unknown-district]
                        ["P. Hàng Đào, Hà Nội, Q. Ba Đình" :unknown-district]]]
    (testing raw
      (let [result (anlp/parse-deterministic gaz raw)]
        (is (= [:fallback reason] ((juxt :route :reason) result)))
        (is (nil? (get-in result [:address :ward]))))))
  (doseq [raw ["TP.HCM, Q.7, P. Tân Quy" "P. Tân Quy, Q.7, TP.HCM"]]
    (testing raw
      (is (= [:auto {:province "hồ chí minh" :district "7" :ward "tân quy"}]
             ((juxt :route :address) (anlp/parse-deterministic gaz raw)))))))

(deftest reordering-parts-never-turns-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          raw (reorderings seed)]
    (testing (str seed " reordered as " raw)
      (is (= :fallback (:route (anlp/parse-deterministic gaz raw)))))))

(deftest administrative-tags-are-recognised-in-any-case-and-unicode-form
  (doseq [raw ["P. Tân Phú, Tỉnh Đồng Nai, Phường Bình Phước"
               "P. Tân Phú, Tỉnh Đồng Nai, PHƯỜNG BÌNH PHƯỚC"
               ((:nfd spellings) "P. Tân Phú, Tỉnh Đồng Nai, Phường Bình Phước")]]
    (testing raw
      (is (= [:fallback :ambiguous-ward]
             ((juxt :route :reason) (anlp/parse-deterministic gaz raw))))))
  (doseq [raw ["PHƯỜNG BẾN NGHÉ, QUẬN 1, TP. HỒ CHÍ MINH"
               ((:nfd spellings) "Phường Bến Nghé, Quận 1, Thành phố Hồ Chí Minh")]]
    (testing raw
      (is (= [:auto {:province "hồ chí minh" :district "1" :ward "bến nghé"}]
             ((juxt :route :address) (anlp/parse-deterministic gaz raw)))))))

(deftest case-and-unicode-form-never-turn-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          raw (reorderings seed)
          [spelling rewrite] spellings
          :let [rewritten (rewrite raw)]]
    (testing (str seed " as " (name spelling) " " rewritten)
      (is (= :fallback (:route (anlp/parse-deterministic gaz rewritten)))))))

(deftest a-missing-comma-before-a-tag-keeps-every-explicit-ward
  (doseq [raw ["Hẻm 4 P. Bình Phước, P. Tân Phú" "Hẻm 4, P. Bình Phước, P. Tân Phú"]]
    (testing raw
      (is (= [:fallback :ambiguous-province]
             ((juxt :route :reason) (anlp/parse-deterministic gaz raw))))))
  (is (= [:auto {:province "hà nội" :district "hoàn kiếm" :ward "hàng bạc"}]
         ((juxt :route :address)
          (anlp/parse-deterministic gaz "Số 5 P. Hàng Bạc, Q. Hoàn Kiếm, Hà Nội")))))

(deftest a-missing-comma-never-turns-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          ordered (reorderings seed)
          raw (comma-drops ordered)]
    (testing (str seed " written as " raw)
      (is (= :fallback (:route (anlp/parse-deterministic gaz raw)))))))

(deftest exact-administrative-conflicts-use-mapping-or-abstain
  (let [result (anlp/parse-deterministic gaz "Hẻm 8, P. Bình Phước, Tỉnh Đồng Nai, P. Tân Phú")]
    (is (= [:fallback :ambiguous-ward {:province "đồng nai" :district nil :ward nil}]
           ((juxt :route :reason :address) result))))
  (let [result (anlp/parse-deterministic gaz "Hoàn Kiếm, Hà Nội, Hàng Bạc")]
    (is (= [:auto {:province "hà nội" :district "hoàn kiếm" :ward "hàng bạc"}]
           ((juxt :route :address) result)))))

(deftest administrative-spacing-and-spelling-preserve-roles
  (doseq [raw ["Q\u00a099, P. Bến Nghé, TP.HCM"
               "P. Bến Nghé, Q\u200399, TP.HCM"]]
    (testing raw
      (is (= [:fallback :unknown-district {:province "hồ chí minh" :district nil :ward nil}]
             ((juxt :route :reason :address) (anlp/parse-deterministic gaz raw))))))
  (doseq [[raw expected] [["Phường Phú Cường, Thị xã Thủ Dầu Một, Bình Dương"
                           {:province "bình dương" :district "thủ dầu một" :ward "phú cường"}]
                          ["Phường Phú Cường THỊ\u00a0XÃ Thủ Dầu Một, Bình Dương"
                           {:province "bình dương" :district "thủ dầu một" :ward "phú cường"}]
                          ["P. Bến Nghé, Q1, Q.1, TP.HCM"
                           {:province "hồ chí minh" :district "1" :ward "bến nghé"}]]]
    (testing raw
      (is (= [:auto expected] ((juxt :route :address) (anlp/parse-deterministic gaz raw)))))))
