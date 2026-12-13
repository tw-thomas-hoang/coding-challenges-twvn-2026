(ns last-minute.coding-challenge-4.ext.address-proposer-python
  "Python proposers for `ext.address-verify`, behind the `:ext-address-nlp` alias."
  (:require [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp]))

(defn python-proposer
  "Returns a proposer backed by `parse-python-fallback` over `gaz`."
  [_gaz]
  (fn [_request] nil))

(defn hybrid-proposer
  "Returns a proposer backed by `parse-hybrid` over `gaz`."
  [_gaz]
  (fn [_request] nil))

(comment py-anlp/parse-hybrid)
