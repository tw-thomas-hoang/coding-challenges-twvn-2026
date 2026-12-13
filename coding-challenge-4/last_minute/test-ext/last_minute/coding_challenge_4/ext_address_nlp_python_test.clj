(ns last-minute.coding-challenge-4.ext-address-nlp-python-test
  "Integration tests for the libpython-clj Vietnamese address fallback (underthesea + rapidfuzz).
  Run via `mise exec -- bb test:address` (uses the isolated :ext-address-nlp-test alias)."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(def ^:private gaz (anlp/load-gazetteer "../data" "data/ext"))

(defn- with-python [f]
  (py-anlp/init-python!)
  (f))

(use-fixtures :once with-python)

(def ^:private abstaining-addresses
  "Addresses that must abstain as written. A rewrite that keeps the same administrative
  tokens must never let the hybrid parser return `:auto`."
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
   "Số 5, P. Võ Thị Sáu, Quận 3, TP.HCM"
   ;; The parenthesis keeps Quận 3 out of the deterministic split, so Python decides.
   "Số 5, P. Võ Thị Sáu (Quận 3), TP.HCM"])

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

(deftest hybrid-preserves-district-ward-conflict-as-an-abstention
  (let [result (py-anlp/parse-hybrid gaz "P. Ben Nghe, Q.7, TP.HCM")]
    (is (= :fallback (:route result)))
    (is (nil? (get-in result [:address :ward])))))

(deftest python-fallback-recovers-typos-and-unpunctuated-hcmc-hem-addresses
  (testing "deterministic path stays fast and never invokes Python on clean input"
    (let [res (py-anlp/parse-hybrid gaz "Hẻm 212/15/4B Nguyễn Trãi, P. Phạm Ngũ Lão, Q. 1, TP.HCM")]
      (is (= :deterministic (:method res)))
      (is (= :auto (:route res)))
      (is (= {:province "hồ chí minh" :district "1" :ward "phạm ngũ lão"} (:address res)))
      (is (= :ok (get-in res [:point :status])))))

  (testing "Python underthesea + rapidfuzz fallback recovers misspelled ward and province"
    (let [res (py-anlp/parse-hybrid gaz "Hẻm 55/10 Đường Bùi Viện, P. Pham Ngu Lo, Q. 1, HCM")]
      (is (= :python-underthesea-fallback (:method res)))
      (is (= {:province "hồ chí minh" :district "1" :ward "phạm ngũ lão"} (:address res)))
      (is (= :ok (get-in res [:point :status])))))

  (testing "Python fallback recovers typo in both province and ward"
    (let [res (py-anlp/parse-hybrid gaz "Số 12 Lê Lợi, P. Bến Nghe, Q. 1, TP. Ho Chi Mnh")]
      (is (= :python-underthesea-fallback (:method res)))
      (is (= {:province "hồ chí minh" :district "1" :ward "bến nghé"} (:address res)))
      (is (= :ok (get-in res [:point :status])))))

  (testing "PII redaction strips house numbers and phone numbers on hybrid output"
    (let [res (py-anlp/parse-hybrid gaz "Hẻm 12/3 Điện Biên Phủ, P. Đa Kao, TP.HCM giao trước 17h 0987654321")]
      (is (not (str/includes? (:redacted-preview res) "0987654321")))
      (is (not (str/includes? (:redacted-preview res) "12/3"))))))

(deftest labelled-42-case-evaluation-meets-precision-and-accuracy-bars
  (let [ev (py-anlp/evaluate-dataset gaz "data/ext/address-eval-set.json" 0.85)]
    (is (= 42 (:total ev)))
    (is (>= (double (:auto-precision ev)) 0.95))
    (is (>= (double (:full-accuracy ev)) 0.80))
    (is (pos? (long (:python-recovered ev))))))

(deftest hybrid-keeps-reordered-known-conflicts-out-of-python-fallback
  (doseq [raw ["Q.7, P. Ben Nghe, TP.HCM"
               "P. Ben Nghe, TP.HCM, Q.7"
               "TP.HCM, P. Ben Nghe, Q.7"]]
    (testing raw
      (let [result (py-anlp/parse-hybrid gaz raw)]
        (is (= [:deterministic :fallback :district-ward-conflict]
               ((juxt :method :route :reason) result)))
        (is (nil? (get-in result [:address :ward])))))))

(deftest hybrid-keeps-reordered-unambiguous-names-from-bypassing-conflict
  (let [result (py-anlp/parse-hybrid gaz "7, Ben Nghe, HCM")]
    (is (= [:deterministic :fallback :district-ward-conflict]
           ((juxt :method :route :reason) result)))
    (is (nil? (get-in result [:address :ward])))))

(deftest hybrid-keeps-province-role-and-abstention
  (doseq [raw ["12 Đường A, P. Bình Phước, X. Tân Phú"
               "Đồng Naii, P. Bình Phước, Tân Phú"
               "Hẻm 8, P. Bình Phước, P. Tân Phú"
               "Tỉnh Đồng Nai, Tỉnh Bình Phước, P. Bình Phước"]]
    (testing raw
      (let [result (py-anlp/parse-hybrid gaz raw)]
        (is (= :fallback (:route result)))
        (is (nil? (get-in result [:address :province]))))))
  (doseq [raw ["12 Đường A, Đồng Nai, Bình Phước"
               "12 Đường A, Tỉnh Đồng Nai, Bình Phước"]]
    (testing raw
      (let [result (py-anlp/parse-hybrid gaz raw)]
        (is (= :auto (:route result)))
        (is (= {:province "đồng nai" :district nil :ward "bình phước"} (:address result)))))))

(deftest hybrid-abstains-on-competing-or-foreign-explicit-districts
  (doseq [raw ["Q.7, Hà Nội, P. Hàng Đào"
               "P. Hàng Đào, Hà Nội, Q.7"
               "TP.HCM, Q.7, Q.1, P. Tân Quy"
               "TP.HCM, Q.1, Q.7, P. Tân Quy"
               "Q. Ba Đình, Hà Nội, P. Hàng Đào"
               "P. Hàng Đào, Hà Nội, Q. Ba Đình"]]
    (testing raw
      (let [result (py-anlp/parse-hybrid gaz raw)]
        (is (= [:deterministic :fallback] ((juxt :method :route) result)))
        (is (nil? (get-in result [:address :ward])))))))

(deftest hybrid-reordering-never-turns-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          raw (reorderings seed)]
    (testing (str seed " reordered as " raw)
      (is (= :fallback (:route (py-anlp/parse-hybrid gaz raw)))))))

(deftest hybrid-recognises-ward-tags-in-any-case-and-unicode-form
  (doseq [raw ["P. Tân Phú, Tỉnh Đồng Nai, Phường Bình Phước"
               "P. Tân Phú, Tỉnh Đồng Nai, PHƯỜNG BÌNH PHƯỚC"
               ((:nfd spellings) "P. Tân Phú, Tỉnh Đồng Nai, Phường Bình Phước")]]
    (testing raw
      (is (= [:deterministic :fallback :ambiguous-ward]
             ((juxt :method :route :reason) (py-anlp/parse-hybrid gaz raw)))))))

(deftest hybrid-case-and-unicode-form-never-turn-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          raw (reorderings seed)
          [spelling rewrite] spellings
          :let [rewritten (rewrite raw)]]
    (testing (str seed " as " (name spelling) " " rewritten)
      (is (= :fallback (:route (py-anlp/parse-hybrid gaz rewritten)))))))

(deftest hybrid-keeps-every-explicit-ward-when-a-comma-is-missing
  (doseq [raw ["Hẻm 4 P. Bình Phước, P. Tân Phú" "Hẻm 4, P. Bình Phước, P. Tân Phú"]]
    (testing raw
      (is (= [:deterministic :fallback :ambiguous-province]
             ((juxt :method :route :reason) (py-anlp/parse-hybrid gaz raw)))))))

(deftest hybrid-missing-comma-never-turns-an-abstention-into-auto
  (doseq [seed abstaining-addresses
          ordered (reorderings seed)
          raw (comma-drops ordered)]
    (testing (str seed " written as " raw)
      (is (= :fallback (:route (py-anlp/parse-hybrid gaz raw)))))))

(deftest hybrid-preserves-exact-administrative-conflict-decisions
  (let [result (py-anlp/parse-hybrid gaz "Hẻm 8, P. Bình Phước, Tỉnh Đồng Nai, P. Tân Phú")]
    (is (= [:deterministic :fallback :ambiguous-ward {:province "đồng nai" :district nil :ward nil}]
           ((juxt :method :route :reason :address) result))))
  (let [result (py-anlp/parse-hybrid gaz "Hoàn Kiếm, Hà Nội, Hàng Bạc")]
    (is (= [:auto {:province "hà nội" :district "hoàn kiếm" :ward "hàng bạc"}]
           ((juxt :route :address) result))))
  (let [python-called? (atom false)]
    (with-redefs [py-anlp/parse-python-fallback
                  (fn [& _] (reset! python-called? true) {})]
      (py-anlp/parse-hybrid gaz "Hẻm 8, P. Bình Phước, Tỉnh Đồng Nai, P. Tân Phú")
      (is (false? @python-called?)))))
