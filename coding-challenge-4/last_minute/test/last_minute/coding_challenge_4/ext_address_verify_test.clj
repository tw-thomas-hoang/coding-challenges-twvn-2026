(ns last-minute.coding-challenge-4.ext-address-verify-test
  "Rules for the address verifier that must hold for any rewrite of an address and for
  any proposer. Generators build addresses from the official mapping, so the rules are
  not tied to an example list; a failure prints its shrunk counterexample."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [last-minute.coding-challenge-4.ext.address-verify :as av]
            [malli.core :as m])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(def ^:private ref-data (av/load-reference "../data" "data/ext"))

(def ^:private mapping-rows
  (let [[header & rows] (str/split-lines (slurp (io/file "../data/mapping.csv")))
        ks (mapv keyword (str/split header #","))]
    (mapv #(zipmap ks (str/split % #",")) rows)))

(def ^:private addresses
  "Every address the official mapping confirms: old triples and new pairs."
  (vec (distinct
        (concat (for [r mapping-rows]
                  {:province (:old_province r) :district (:old_district r) :ward (:old_ward r)})
                (for [r mapping-rows]
                  {:province (:new_province r) :district nil :ward (:new_ward r)})))))

;; ---------------------------------------------------------------------------
;; Rendering: a spec holds the address content; the surface choices vary freely.

(def ^:private province-aliases
  {"Hồ Chí Minh" ["HCM" "TP.HCM" "TPHCM" "TP HCM"]
   "Hà Nội" ["HN"]})

(defn- province-forms [p]
  (into [p (str "Tỉnh " p) (str "TP. " p) (str "Thành phố " p) (str "TP." p)]
        (province-aliases p)))

(defn- district-forms [d]
  (if-let [[_ n] (re-matches #"Quận (\d+)" d)]
    [d (str "Q." n) (str "Q" n) (str "Q " n) (str "Q. " n)]
    [d (str "Quận " d) (str "Q. " d) (str "TP. " d) (str "Thành phố " d) (str "TX. " d)
     (str "Thị xã " d) (str "Huyện " d) (str "H. " d)]))

(defn- ward-forms [w]
  [w (str "Phường " w) (str "P. " w) (str "P." w) (str "Xã " w) (str "X. " w)])

(def ^:private distractors
  ["Số 12" "12/4" "123/4B" "Hẻm 45/12" "đường Lê Lợi" "Nguyễn Huệ" "phố Lý Thường Kiệt"
   "gọi trước 0909123456" "giao giờ hành chính"])

(def ^:private separators [", " "; " " - " " " " / " ","])

(defn- render
  "Renders `parts` (vectors of surface forms) with choice indexes `picks`, order `order`,
  separators `seps`, optional parenthesised part index `paren` and a `case-fn`."
  [{:keys [parts]} {:keys [picks order seps paren case-fn]}]
  (let [chosen (mapv (fn [i] (let [forms (nth parts i)]
                               (nth forms (mod (nth picks i) (count forms)))))
                     order)
        chosen (if (and paren (< paren (count chosen)))
                 (update chosen paren #(str "(" % ")"))
                 chosen)
        text (reduce (fn [acc [i s]] (str acc (nth separators (mod (nth seps i) (count separators))) s))
                     (first chosen)
                     (map-indexed vector (rest chosen)))]
    ((or case-fn identity) text)))

(def ^:private surface-fns
  {:as-is identity
   :upper #(.toUpperCase ^String % Locale/ROOT)
   :lower #(.toLowerCase ^String % Locale/ROOT)
   :nfd #(Normalizer/normalize ^String % Normalizer$Form/NFD)})

(defn- gen-surface [n]
  (gen/hash-map
   :picks (gen/vector (gen/choose 0 20) n)
   :order (gen/shuffle (vec (range n)))
   :seps (gen/vector (gen/choose 0 20) (max 0 (dec n)))
   :paren (gen/one-of [(gen/return nil) (gen/choose 0 (max 0 (dec n)))])
   :case-key (gen/elements (keys surface-fns))))

(defn- with-case [surface] (assoc surface :case-fn (surface-fns (:case-key surface))))

(defn- address-parts [{:keys [province district ward]}]
  (cond-> [(ward-forms ward) (province-forms province)]
    district (conj (district-forms district))))

(def ^:private gen-positive
  "A mapping address plus up to two distractor parts."
  (gen/let [address (gen/elements addresses)
            extra (gen/vector (gen/elements distractors) 0 2)]
    {:address address
     :parts (into (address-parts address) (map vector extra))}))

(def ^:private conflicts
  "Mentions that no confirmed address can explain alongside another address."
  (fn [{:keys [province district ward]}]
    (remove nil?
            [["Q. Ba Đình" "Quận Ba Đình"]
             ["P. 11" "Phường 11"]
             (when-not (= ward "Tân Định") ["P. Tân Định" "Phường Tân Định"])
             (when-not (#{"Bình Dương" "Hồ Chí Minh"} province) ["Bình Dương"])
             (when-not (= province "Cà Mau") ["Tỉnh Cà Mau" "Cà Mau"])
             (when-not (= district "Quận 7") ["Q.7" "Quận 7" "Q7"])
             ["gần chợ"]])))

(def ^:private gen-negative
  "A positive address with one part that the address cannot explain."
  (gen/let [{:keys [address parts]} gen-positive
            extra (gen/elements (conflicts address))]
    {:address address :parts (conj parts extra)}))

(def ^:private gen-content (gen/one-of [gen-positive gen-negative]))

(defn- decide [raw]
  (av/verify ref-data raw (av/propose-mentions ref-data (av/proposal-request ref-data raw))))

(defn- strip-diacritics [^String s]
  (-> (Normalizer/normalize s Normalizer$Form/NFD)
      (str/replace #"\p{M}+" "")
      (str/replace "đ" "d")
      (str/replace "Đ" "D")))

(def ^:private gen-name
  (gen/one-of [(gen/elements (mapcat (juxt :province :district :ward) addresses))
               (gen/elements ["Ba Đình" "Quận 3" "Tân Định" "Bến Nghé" "7" "sài gòn"])
               (gen/fmap str/join (gen/vector gen/char-alpha 1 8))]))

(def ^:private gen-response
  "An adversarial proposer: any names, from any row or from nowhere."
  (gen/let [cands (gen/vector (gen/hash-map :province (gen/such-that seq gen-name)
                                            :district (gen/one-of [(gen/return nil) gen-name])
                                            :ward gen-name)
                              0 3)]
    {:proposer :adversary
     :candidates (mapv (fn [c] (into {} (remove (comp nil? val)) c)) cands)}))

(defn- text-of
  "Renders `content` with `surface`, keeping only the order indexes that name a part."
  [{:keys [parts] :as content} surface]
  (render content (with-case (update surface :order #(filterv (fn [i] (< i (count parts))) %)))))

(defn- check!
  "Runs `property` `n` times and reports the shrunk counterexample with its rendered text."
  [label n property]
  (let [res (tc/quick-check n property {:seed 20261213})
        [content surface] (get-in res [:shrunk :smallest])]
    (is (:pass? res)
        (str label ": shrunk counterexample " (pr-str (text-of content surface))
             " for " (pr-str (:address content)) " " (pr-str (get-in res [:shrunk :smallest]))))))

;; ---------------------------------------------------------------------------
;; Rules

(deftest the-boundary-schemas-hold-for-requests-and-proposals
  (doseq [raw ["P. Bến Nghé, Q.1, TP.HCM" "" "gọi 0909123456"]]
    (testing raw
      (let [request (av/proposal-request ref-data raw)]
        (is (m/validate av/ProposalRequest request))
        (is (not (str/includes? (:text request) "0909123456")) "phone numbers never cross")
        (is (m/validate av/ProposalResponse (av/propose-mentions ref-data request)))
        (is (m/validate av/Verdict (decide raw))))))
  (testing "a malformed proposal is an abstention, not an exception"
    (doseq [bad [nil {} {:proposer :x} {:proposer :x :candidates [{:ward "Bến Nghé"}]}]]
      (is (= {:decision :not-sure :reasons [:malformed-response]}
             (av/verify ref-data "P. Bến Nghé, Q.1, TP.HCM" bad))))))

(deftest every-mapping-address-is-sure-in-every-clean-rendering
  (check! "recall" 300
          (prop/for-all [{:keys [address] :as content} gen-positive
                         surface (gen-surface 5)]
            (let [raw (text-of content surface)
                  verdict (decide raw)]
              (and (= :sure (:decision verdict))
                   (= address (:address verdict)))))))

(deftest an-unexplained-mention-is-never-sure
  (check! "unexplained mention" 300
          (prop/for-all [content gen-negative
                         surface (gen-surface 6)]
            (let [raw (text-of content surface)]
              (= :not-sure (:decision (decide raw)))))))

(deftest surface-rewrites-never-change-the-decision
  (check! "rewrite invariance" 300
          (prop/for-all [content gen-content
                         a (gen-surface 6)
                         b (gen-surface 6)]
            (= (decide (text-of content a)) (decide (text-of content b))))))

(deftest removing-diacritics-never-promotes-to-sure
  (check! "diacritics" 300
          (prop/for-all [content gen-content
                         surface (gen-surface 6)]
            (let [raw (text-of content surface)
                  before (decide raw)
                  after (decide (strip-diacritics raw))]
              (or (= :not-sure (:decision after))
                  (= before after))))))

(deftest no-proposer-can-make-the-verifier-sure-of-another-address
  (check! "adversarial proposer" 500
          (prop/for-all [content gen-content
                         surface (gen-surface 6)
                         response gen-response]
            (let [raw (text-of content surface)
                  verdict (av/verify ref-data raw response)]
              (or (= :not-sure (:decision verdict))
                  (and (some #{(:address verdict)} addresses)
                       (= verdict (decide raw))))))))
