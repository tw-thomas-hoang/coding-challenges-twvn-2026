(ns last-minute.coding-challenge-4.ext-address-nlp-python-test
  "Integration tests for the libpython-clj Vietnamese address fallback (underthesea + rapidfuzz).
  Run via `mise exec -- bb test:address` (uses the isolated :ext-address-nlp-test alias)."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing use-fixtures]]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp]))

(def ^:private gaz (anlp/load-gazetteer "../data" "data/ext"))

(defn- with-python [f]
  (py-anlp/init-python!)
  (f))

(use-fixtures :once with-python)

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
