(ns last-minute.coding-challenge-4.ext-address-heldout-test
  "The held-out set is the acceptance bar for the verifier: built by a script from the
  official mapping, never used for tuning, and scored for wrong confident answers."
  (:require [clojure.test :refer [deftest is testing]]
            [last-minute.coding-challenge-4.ext.address-heldout :as heldout]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-proposers :as props]
            [last-minute.coding-challenge-4.ext.address-verify :as av]))

(def ^:private ref-data (av/load-reference "../data" "data/ext"))
(def ^:private gaz (anlp/load-gazetteer "../data" "data/ext"))
(def ^:private cases (heldout/heldout-set ref-data 7))

(deftest the-heldout-set-covers-every-mapping-address-both-ways
  (let [labels (set (keep :label cases))]
    (is (= (set (map :address (:addresses ref-data))) labels))
    (is (<= 200 (count (filter :label cases))))
    (is (<= 200 (count (remove :label cases))))
    (is (= cases (heldout/heldout-set ref-data 7)) "the same seed builds the same set")))

(deftest no-proposer-gives-a-wrong-confident-answer-on-the-heldout-set
  (doseq [[k proposer] {:mentions #(av/propose-mentions ref-data %)
                        :rules (props/rules-proposer gaz)}]
    (testing k
      (let [{:keys [n wrong-sure wrong-examples]} (heldout/evaluate ref-data proposer cases)]
        (is (= (count cases) n))
        (is (zero? wrong-sure) (pr-str (take 3 wrong-examples)))))))
