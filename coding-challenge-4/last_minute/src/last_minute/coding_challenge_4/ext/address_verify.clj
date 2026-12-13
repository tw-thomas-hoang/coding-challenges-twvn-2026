(ns last-minute.coding-challenge-4.ext.address-verify
  "Optional address verifier: any proposer suggests a province, district and ward, and
  this namespace alone decides `:sure` or `:not-sure` against the official mapping.

  Boundaries: the proposal request and response cross the proposer boundary as the Malli
  schemas `ProposalRequest` and `ProposalResponse`. Never on the judged `./run.sh` path."
  (:require [malli.core :as m]))

(def ProposalRequest
  "Text a proposer reads: `:text` with phone numbers removed, `:canonical` as the verifier
  reads it, and the most candidates the caller wants back."
  [:map {:closed true}
   [:text :string]
   [:canonical :string]
   [:max-candidates [:int {:min 1 :max 10}]]])

(def ^:private Name [:maybe [:string {:min 1}]])

(def Candidate
  "One proposed address. A nil or absent district means the new, district-free format."
  [:map
   [:province [:string {:min 1}]]
   [:district {:optional true} Name]
   [:ward {:optional true} Name]
   [:score {:optional true} [:double {:min 0.0 :max 1.0}]]])

(def ProposalResponse
  "What a proposer returns. `:score` and `:elapsed-ms` are reported, never used to decide."
  [:map
   [:proposer :keyword]
   [:candidates [:vector Candidate]]
   [:elapsed-ms {:optional true} [:double {:min 0.0}]]])

(def Verdict
  "The verifier's answer. `:sure` carries a mapping address; `:not-sure` carries reasons."
  [:multi {:dispatch :decision}
   [:sure [:map
           [:decision [:= :sure]]
           [:format [:enum :old :new]]
           [:address [:map
                      [:province :string]
                      [:district [:maybe :string]]
                      [:ward :string]]]]]
   [:not-sure [:map
               [:decision [:= :not-sure]]
               [:reasons [:vector :keyword]]]]])

(defn load-reference
  "Returns the verifier reference built from `mapping.csv` and `provinces.json` in
  `data-dir` and `wards.csv` and `address-aliases.json` in `ext-dir`."
  [data-dir ext-dir]
  {:data-dir data-dir :ext-dir ext-dir})

(defn proposal-request
  "Returns the `ProposalRequest` for raw address text `raw` under `ref`."
  [_ref raw]
  {:text (str raw) :canonical (str raw) :max-candidates 3})

(defn propose-mentions
  "Returns a `ProposalResponse` listing the mapping addresses that the mentions in
  `request` support under `ref`."
  [_ref _request]
  {:proposer :mentions :candidates []})

(defn verify
  "Returns a `Verdict` for raw address text `raw` and proposer output `response` under
  `ref`."
  [_ref _raw response]
  (if (m/validate ProposalResponse response)
    {:decision :not-sure :reasons [:not-implemented]}
    {:decision :not-sure :reasons [:malformed-response]}))
