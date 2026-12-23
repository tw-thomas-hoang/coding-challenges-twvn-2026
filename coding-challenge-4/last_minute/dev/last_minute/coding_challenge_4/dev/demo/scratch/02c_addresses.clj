;; Scene 2c: messy Vietnamese address parsing and conflict abstention.
;; Aliases:      -A:test (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 1 second (rule-based Clojure gazetteer; no Python needed)
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses
  "Scene 2c address-parsing scratchpad illustrating ADR 0002 (domain values) and ADR 0003 (merger-era address mapping)."
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]))

(comment
  ;; 1. RECALL: address normalisation rule and deterministic parser contract.
  ;; Creative bonus idea (../README.md:271): "turns a messy address into the structured input".
  ;; Name comparison rule (../README.md:66-73):
  ;;   Unicode NFC, collapse whitespace, ignore case, strip one leading prefix
  ;;   (Tỉnh, Thành phố, TP, Quận, Q, Huyện, H, Thị xã, TX, Phường, P, Xã, X, Thị trấn, TT).
  ;; Parser rule (src/last_minute/coding_challenge_4/ext/address_nlp.clj:7-10):
  ;;   Preserves prefixes until disambiguation completes, and routes conflicts to :fallback.
  {:fn       'anlp/parse-deterministic
   :args     '[gazetteer raw-address-string]
   :output   '{:address {:province str-or-nil :district str-or-nil :ward str-or-nil}
               :route ":auto | :fallback" :reason keyword-or-nil
               :road-access ":main | :alley"}
   :glossary {:auto      "high-confidence rule match (still has a known TP. Thủ Dầu Một edge case)"
              :fallback  "route to human review or optional Python parser, not a baseline error code"
              :gold      "human-labelled expected address in the 42-case test file"
              :gazetteer "lookup tables of provinces, districts, wards, and aliases from ../data and data/ext"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:fn anlp/parse-deterministic, :args [gazetteer raw-address-string], :output {...}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: inspect the raw 42-case test file in data/ext/address-eval-set.json.
  (def panel
    (json/read-value (slurp "data/ext/address-eval-set.json")
                     (json/object-mapper {:decode-key-fn true})))
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses/panel

  (let [lens (sort (map #(count (:raw %)) panel))]
    {:case-count       (count panel)
     :post-merger-2lvl (count (filter #(nil? (get-in % [:gold :district])) panel))
     :buckets          (count (distinct (map :bucket panel)))
     :raw-char-stats   {:min (first lens) :median (nth lens (quot (count lens) 2)) :max (last lens)}})
  ;; => (baseline a283444, committed in bf8b2bd) {:case-count 42, :post-merger-2lvl 15, :buckets 29, :raw-char-stats {:min 25, :median 51, :max 83}}

  ;; Sample 4 labelled rows from the 42-case file (indexes 0, 1, 10, 41).
  ;; select-keys = returns a new map with only the listed keys (missing keys are omitted, not nil).
  ;;   C#: anonymous/record projection new { x.Bucket, x.Raw }.  Go: copy selected fields into a smaller struct or map.
  (mapv (fn [idx] (select-keys (nth panel idx) [:bucket :raw :gold])) [0 1 10 41])
  ;; => (baseline a283444, committed in bf8b2bd) [{:bucket "street-alley-old", :raw "Số 12/4 ngõ 85 ngách 3 phố Hàng Bạc, P. Hàng Bạc, Q. Hoàn Kiếm, TP. Hà Nội", :gold {:province "hà nội", :district "hoàn kiếm", :ward "hàng bạc"}} ...]

  ;; Quality check: run the rule-based parser across all 42 cases and score against human labels (:gold).
  (let [gaz   (anlp/load-gazetteer "../data" "data/ext")
        pairs (mapv (fn [row] [row (anlp/parse-deterministic gaz (:raw row))]) panel)
        ok?   (fn [[row res]] (= (:gold row) (:address res)))]
    {:routes      (frequencies (map (comp :route second) pairs))
     :exact-match (count (filter ok? pairs))
     :wrong-auto  (count (filter (fn [[_ res :as p]] (and (= :auto (:route res)) (not (ok? p)))) pairs))
     :road-access (frequencies (map (comp :road-access second) pairs))})
  ;; => (baseline a283444, committed in bf8b2bd) {:routes {:auto 33, :fallback 9}, :exact-match 34, :wrong-auto 0, :road-access {:alley 21, :main 21}}

  ;; 3. PICK ONE ROW: parse panel row 10 (displayed above: post-merger 2-level address with TP.HCM alias).
  ;; same data, same REPL, now the production function
  ;; Why: post-merger ward Thủ Dầu Một moved into Hồ Chí Minh and omits the district level.
  ;; Prediction: {:route :auto, :address {:province "hồ chí minh", :district nil, :ward "thủ dầu một"}}.
  (let [gaz (anlp/load-gazetteer "../data" "data/ext")
        row (nth panel 10)]
    {:raw    (:raw row)
     :parsed (select-keys (anlp/parse-deterministic gaz (:raw row))
                          [:address :route :reason :road-access])})
  ;; => (baseline a283444, committed in bf8b2bd) {:raw "Số 10 đường Yersin, P. Thủ Dầu Một, TP.HCM", :parsed {:address {:province "hồ chí minh", :district nil, :ward "thủ dầu một"}, :route :auto, :reason :post-merger-2level, :road-access :main}}

  ;; 4. CHANGE ONE THING: start from a valid Q.7 address and change ONLY "Q.7" to "Q.1" (wrong district).
  ;; Prediction: valid Q.7 returns :auto; changing Q.7 to Q.1 triggers :fallback (:district-ward-conflict).
  (let [gaz      (anlp/load-gazetteer "../data" "data/ext")
        valid    "Q.7, TP.HCM, P. Tân Hưng"
        conflict (str/replace valid "Q.7" "Q.1")]
    {:valid-q7    (select-keys (anlp/parse-deterministic gaz valid) [:address :route :reason])
     :conflict-q1 (select-keys (anlp/parse-deterministic gaz conflict) [:address :route :reason])})
  ;; => (baseline a283444, committed in bf8b2bd) {:valid-q7 {:address {:province "hồ chí minh", :district nil, :ward "tân hưng"}, :route :auto, :reason :post-merger-2level}, :conflict-q1 {:address {:province "hồ chí minh", :district nil, :ward nil}, :route :fallback, :reason :district-ward-conflict}}

  ;; 5. NOT SHOWN: optional Python address model (needs -A:test:ext-address-nlp and .venv-address-nlp) or human review queue.
  )
