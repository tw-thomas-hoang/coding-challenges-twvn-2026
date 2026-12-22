(ns last-minute.coding-challenge-4.ext-address-proposer-contract-test
  "One contract test at the proposer boundary. Every proposer, today's rules and Python
  readers and a small model later, must return a `ProposalResponse` for every
  `ProposalRequest`, be logged at the bridge, and never move the verifier off the answer
  it reaches on its own. Set `CC4_OLLAMA_MODEL` (for example `qwen2.5:1.5b`) to include
  the local ollama proposer. Run via `mise exec -- bb test:address-proposer`."
  (:require [clojure.test :refer [deftest is testing use-fixtures]]
            [clojure.test.check :as tc]
            [clojure.test.check.properties :as prop]
            [last-minute.coding-challenge-4.ext-address-verify-test :as rules]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp]
            [last-minute.coding-challenge-4.ext.address-proposer-python :as pyp]
            [last-minute.coding-challenge-4.ext.address-proposers :as props]
            [last-minute.coding-challenge-4.ext.address-verify :as av]
            [malli.core :as m]))

(def ^:private gaz (anlp/load-gazetteer "../data" "data/ext"))
(def ^:private ref-data (av/load-reference "../data" "data/ext"))

(use-fixtures :once (fn [f] (py-anlp/init-python!) (f)))

(defn- proposers []
  (cond-> {:rules (props/rules-proposer gaz)
           :python (pyp/python-proposer gaz)
           :hybrid (pyp/hybrid-proposer gaz)}
    (System/getenv "CC4_OLLAMA_MODEL")
    (assoc :ollama (props/ollama-proposer "http://localhost:11434" (System/getenv "CC4_OLLAMA_MODEL")))))

(def ^:private samples
  ["P. Bến Nghé, Q.1, TP.HCM" "Hoàn Kiếm, Hà Nội, Hàng Bạc" "Q. Ba Đình, Hà Nội, P. Hàng Đào"
   "Số 5, P. Võ Thị Sáu (Quận 3), TP.HCM" "gọi trước 0909123456" "" "Bình Phước, Đồng Nai"])

(deftest every-proposer-answers-every-request-in-the-response-schema
  (doseq [[k proposer] (proposers)
          raw samples]
    (testing (str k " " raw)
      (let [request (av/proposal-request ref-data raw)]
        (is (m/validate av/ProposalRequest request))
        (is (m/validate av/ProposalResponse (proposer request)))))))

(deftest the-bridge-logs-each-request-and-response
  (let [records (atom [])
        proposer (props/logging (pyp/python-proposer gaz) #(swap! records conj %))]
    (doseq [raw samples] (proposer (av/proposal-request ref-data raw)))
    (is (= (count samples) (count @records)))
    (is (every? #(and (m/validate av/ProposalRequest (:request %))
                      (m/validate av/ProposalResponse (:response %))
                      (number? (:elapsed-ms %)))
                @records))))

(deftest no-proposer-moves-the-verifier-off-its-own-answer
  (doseq [[k proposer] (dissoc (proposers) :ollama)]
    (testing k
      (let [res (tc/quick-check 150
                                (prop/for-all [content @#'rules/gen-content
                                               surface (@#'rules/gen-surface 6)]
                                  (let [raw (@#'rules/text-of content surface)
                                        request (av/proposal-request ref-data raw)
                                        verdict (av/verify ref-data raw (proposer request))]
                                    (or (= :not-sure (:decision verdict))
                                        (= verdict (av/verify ref-data raw (av/propose-mentions ref-data request))))))
                                {:seed 20261213})
            [content surface] (get-in res [:shrunk :smallest])]
        (is (:pass? res) (str k ": shrunk counterexample "
                              (when content (pr-str (@#'rules/text-of content surface)))))))))
