(ns last-minute.coding-challenge-4.ext.address-proposers
  "Proposers for `ext.address-verify`: each takes a `ProposalRequest` and returns a
  `ProposalResponse`. They suggest; only the verifier decides."
  (:require [last-minute.coding-challenge-4.ext.address-nlp :as anlp]))

(defn rules-proposer
  "Returns a proposer backed by `ext.address-nlp/parse-deterministic` over `gaz`."
  [_gaz]
  (fn [_request] nil))

(defn ollama-proposer
  "Returns a proposer that asks the local ollama server at `base-url` to fill the
  response with model `model`."
  [_base-url _model]
  (fn [_request] nil))

(defn logging
  "Returns `proposer` wrapped so each call also passes `{:request :response
  :elapsed-ms}` to `sink`."
  [proposer _sink]
  proposer)

(comment anlp/parse-deterministic)
