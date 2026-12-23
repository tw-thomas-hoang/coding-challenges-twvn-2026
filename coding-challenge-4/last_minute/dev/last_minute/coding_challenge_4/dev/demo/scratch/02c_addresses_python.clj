;; Scene 2c (optional Python fallback): rule-based parser vs Python NLP in one Clojure REPL.
;; Aliases:      -A:test:ext-address-nlp
;; Working dir:  coding-challenge-4/last_minute
;; Env var:      PYTHONDONTWRITEBYTECODE=1 (keeps shared .venv-address-nlp read-only, no .pyc writes)
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses-python), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; If it breaks: If .venv-address-nlp is missing or libpython fails to load, switch to the
;;               rules-only file dev/last_minute/coding_challenge_4/dev/demo/scratch/02c_addresses.clj (no Python needed).
;; Run time:     ~3 seconds on first init-python! call, then under 1 second per form
;; Outputs:      recorded against source baseline bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses-python
  "Scene 2c hybrid Python address-parsing scratchpad illustrating ADR 0001 (isolated extension aliases) and ADR 0002 (domain values)."
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-nlp-python :as apy]))

(comment
  ;; 1. RECALL: hybrid Python fallback contract (address_nlp_python.clj:30-53,112-200).
  ;; Creative bonus idea (../README.md:271): "turns a messy address into the structured input".
  ;; Hybrid rule (src/last_minute/coding_challenge_4/ext/address_nlp_python.clj:186-198):
  ;;   Runs parse-deterministic first; keeps :auto and terminal conflicts untouched;
  ;;   only sends other low-confidence rows to Python (underthesea + rapidfuzz via libpython-clj2).
  ;; Note: 39 exact matches is NOT 39 auto-accepts; fuzzy recoveries cap at 0.84 and stay :fallback.
  ;; Scope: 0 wrong-auto applies to these 42 labelled cases; the documented TP. Thủ Dầu Một
  ;; provincial-city edge case (docs/extensions/address-nlp.md:14) still auto-accepts.
  {:fns    {'apy/init-python! '[]
            'apy/parse-hybrid '[gazetteer raw-address-string]}
   :output '{:address {:province str-or-nil :district str-or-nil :ward str-or-nil}
             :route ":auto | :fallback" :method ":deterministic | :python-underthesea-fallback"
             :confidence double :reason keyword-or-nil}}
  ;; => (baseline bf8b2bd) {:fns {apy/init-python! [], apy/parse-hybrid [gazetteer raw-address-string]}, :output {...}}

  ;; Standalone glossary for the hybrid parser.
  {:auto           "accepted at default 0.85 threshold on this panel (not universal safety)"
   :fallback       "abstention for review, even when the candidate address matches :gold"
   :confidence     "heuristic parser score, not a calibrated probability"
   :gold           "human-labelled expected address in data/ext/address-eval-set.json"
   :underthesea    "Vietnamese word tokenizer called inside the pinned Python venv"
   :rapidfuzz      "fuzzy string matcher capped at 0.84 so fuzzy recoveries stay :fallback"
   :libpython-clj2 "embedded Python bridge returning Python results as Clojure data"
   :init-python!   "process-global one-time boot of .venv-address-nlp/bin/python; caches module handles"}
  ;; => (baseline bf8b2bd) {:auto "...", :fallback "...", :confidence "...", :gold "...", :underthesea "...", :rapidfuzz "...", :libpython-clj2 "...", :init-python! "..."}

  ;; 2. LOOK AT THE DATA: inspect raw data/ext/address-eval-set.json with clojure.core BEFORE booting Python.
  (def panel
    (json/read-value (slurp "data/ext/address-eval-set.json")
                     (json/object-mapper {:decode-key-fn true})))
  ;; => (baseline bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses-python/panel

  (let [raws (map :raw panel)]
    {:rows              (count panel)
     :unique-raw        (count (set raws))
     :missing-raw-gold  (count (filter #(or (nil? (:raw %)) (nil? (:gold %))) panel))
     :district-present? (frequencies (map #(some? (get-in % [:gold :district])) panel))})
  ;; => (baseline bf8b2bd) {:rows 42, :unique-raw 42, :missing-raw-gold 0, :district-present? {true 27, false 15}}

  ;; Display 4 raw labelled rows before initializing Python or running any parser.
  (mapv #(select-keys % [:bucket :raw :gold]) (take 4 panel))
  ;; => (baseline bf8b2bd) [{:bucket "street-alley-old", :raw "Số 12/4 ngõ 85 ngách 3 phố Hàng Bạc, P. Hàng Bạc, Q. Hoàn Kiếm, TP. Hà Nội", :gold {:province "hà nội", :district "hoàn kiếm", :ward "hàng bạc"}} ...]

  ;; Process-global: call init-python! once per JVM (with PYTHONDONTWRITEBYTECODE=1);
  ;; repeated calls return the cached module handles.
  (vec (sort (keys (apy/init-python!))))
  ;; => (baseline bf8b2bd) [:rf-fuzz :rf-process :underthesea]

  ;; Side-by-side thesis check: send the SAME 42 sampled rows to rules-only and hybrid Python in ONE REPL.
  ;; Only non-auto, non-conflict rows reach Python (7 of 42); the other 35 stay deterministic.
  (def gaz (anlp/load-gazetteer "../data" "data/ext"))
  ;; => (baseline bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses-python/gaz

  (let [score (fn [parse-fn]
                (let [pairs (mapv (fn [row] [row (parse-fn gaz (:raw row))]) panel)
                      ok?   (fn [[row res]] (= (:gold row) (:address res)))]
                  {:routes      (frequencies (map (comp :route second) pairs))
                   :methods     (frequencies (map (comp :method second) pairs))
                   :exact-match (count (filter ok? pairs))
                   :wrong-auto  (count (filter (fn [[_ r :as p]] (and (= :auto (:route r)) (not (ok? p)))) pairs))}))]
    {:rules-only    (score anlp/parse-deterministic)
     :hybrid-python (score apy/parse-hybrid)})
  ;; => (baseline bf8b2bd) {:rules-only {:routes {:auto 33, :fallback 9}, :methods {:deterministic 42}, :exact-match 34, :wrong-auto 0}, :hybrid-python {:routes {:auto 34, :fallback 8}, :methods {:deterministic 35, :python-underthesea-fallback 7}, :exact-match 39, :wrong-auto 0}}

  ;; Find rows where hybrid Python recovers the exact human label (:gold) that rules-only missed.
  ;; keep-indexed = lazy map-with-index dropping nil results in one pass (keeps false, unlike filter).
  ;;   C#: xs.Select((x, i) => ...).Where(y => y != null).  Go: for i, x := range xs with if ok { out = append(...) }.
  (def recovered-rows
    (vec (keep-indexed
          (fn [i row]
            (let [d (anlp/parse-deterministic gaz (:raw row))
                  h (apy/parse-hybrid gaz (:raw row))]
              (when (and (not= (:gold row) (:address d)) (= (:gold row) (:address h)))
                {:idx i :bucket (:bucket row) :raw (:raw row)})))
          panel)))
  ;; => (baseline bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02c-addresses-python/recovered-rows

  recovered-rows
  ;; => (baseline bf8b2bd) [{:idx 22, :bucket "typo-province-and-ward", :raw "Số 12 Lê Lợi, P. Bến Nghe, Q. 1, TP. Ho Chi Mnh"} {:idx 23, :bucket "typo-ward", :raw "Hẻm 8, P. Tan Phng, Q. 7, HCM"} {:idx 25, :bucket "landmark-only", :raw "Gần chợ Bến Thành, Q.1, TP.HCM"} {:idx 39, :bucket "hcmc-hem-typo-ward", :raw "Hẻm 55/10 Đường Bùi Viện, P. Pham Ngu Lo, Q. 1, HCM"} {:idx 40, :bucket "hcmc-hem-typo-post-merger", :raw "Hẻm 9/2 Nguyễn Công Trứ, P. Nguyen Thai Bnh, TP.HCM"}]

  ;; 3. PICK ONE ROW: compare rules-only vs hybrid Python on the first recovered row from the sample above.
  ;; same data, same REPL, now the production function
  ;; Why: rules-only cannot match this typo row; libpython-clj2 recovers the address as a Clojure map
  ;; and caps fuzzy confidence at 0.84 so it fails closed to :fallback for review.
  ;; Prediction: rules-only returns :unknown-province; hybrid-python recovers the exact 3-level :address.
  (let [row (nth panel (:idx (first recovered-rows)))
        pick #(select-keys % [:address :route :method :confidence :reason])]
    {:raw           (:raw row)
     :gold          (:gold row)
     :rules-only    (pick (anlp/parse-deterministic gaz (:raw row)))
     :hybrid-python (pick (apy/parse-hybrid gaz (:raw row)))})
  ;; => (baseline bf8b2bd) {:raw "Số 12 Lê Lợi, P. Bến Nghe, Q. 1, TP. Ho Chi Mnh", :gold {:province "hồ chí minh", :district "1", :ward "bến nghé"}, :rules-only {:address {:province nil, :district nil, :ward nil}, :route :fallback, :method :deterministic, :confidence 0.2, :reason :unknown-province}, :hybrid-python {:address {:province "hồ chí minh", :district "1", :ward "bến nghé"}, :route :fallback, :method :python-underthesea-fallback, :confidence 0.84, :reason :py-recovered-3level}}

  ;; 4. CHANGE ONE THING: start from valid Q.7 and change ONLY Q.7 to Q.1 (district-ward conflict).
  ;; Prediction: hybrid-python refuses to override the terminal conflict and keeps :fallback (:district-ward-conflict).
  (let [valid    "Q.7, TP.HCM, P. Tân Hưng"
        conflict (str/replace valid "Q.7" "Q.1")
        pick     #(select-keys % [:address :route :method :reason])]
    {:valid-q7    (pick (apy/parse-hybrid gaz valid))
     :conflict-q1 (pick (apy/parse-hybrid gaz conflict))})
  ;; => (baseline bf8b2bd) {:valid-q7 {:address {:province "hồ chí minh", :district nil, :ward "tân hưng"}, :route :auto, :method :deterministic, :reason :post-merger-2level}, :conflict-q1 {:address {:province "hồ chí minh", :district nil, :ward nil}, :route :fallback, :method :deterministic, :reason :district-ward-conflict}}

  ;; 5. NOT SHOWN: hosted LLM fallback, human review queue, or wiring free-text parsing ahead of ./run.sh.
  )
