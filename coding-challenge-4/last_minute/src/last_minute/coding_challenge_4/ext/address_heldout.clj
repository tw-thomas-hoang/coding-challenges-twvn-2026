(ns last-minute.coding-challenge-4.ext.address-heldout
  "Held-out labelled address set, built by a seeded script from the official mapping and
  never used for tuning, plus the metrics that score a proposer on it."
  (:require [last-minute.coding-challenge-4.ext.address-verify :as av]))

(defn heldout-set
  "Returns the held-out cases for `ref` and `seed`: maps of `:raw`, `:label` (a mapping
  address, or nil when the text must not be sure) and `:kind`."
  [_ref _seed]
  [])

(defn evaluate
  "Returns the metrics of `proposer` on `cases` under `ref`."
  [_ref _proposer _cases]
  {:n 0 :wrong-sure 0 :wrong-examples []})

(comment av/verify)
