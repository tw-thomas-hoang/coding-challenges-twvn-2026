(ns last-minute.coding-challenge-4.ext.address-proposer-python
  "Python proposers for `ext.address-verify`, behind the `:ext-address-nlp` alias so the
  judged uberjar never loads Python.

  Actions: each proposer function initialises Python on its first call (a process-global
  side effect, see `ext.address-nlp-python/init-python!`)."
  (:require [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp]
            [last-minute.coding-challenge-4.ext.address-proposers :as props]))

(defn python-proposer
  "Returns a proposer backed by `ext.address-nlp-python/parse-python-fallback` over `gaz`,
  reading the request's `:text`."
  [gaz]
  (fn [request]
    (props/parse-result->response :python (py-anlp/parse-python-fallback gaz (:text request)))))

(defn hybrid-proposer
  "Returns a proposer backed by `ext.address-nlp-python/parse-hybrid` over `gaz`, reading
  the request's `:text`."
  [gaz]
  (fn [request]
    (props/parse-result->response :hybrid (py-anlp/parse-hybrid gaz (:text request)))))
