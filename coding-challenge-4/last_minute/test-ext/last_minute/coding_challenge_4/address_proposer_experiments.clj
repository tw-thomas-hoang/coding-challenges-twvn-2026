(ns last-minute.coding-challenge-4.address-proposer-experiments
  "Experiments behind the proposer and verifier redesign, run by
  `mise exec -- bb ext:address-proposer-eval [--out DIR] [--ollama MODEL] [--ollama-n N]`.

  Writes to `DIR` (default `target/address-proposer-eval`): `report.md` (all tables),
  `bridge-log.jsonl` (each request sent to Python and each response), and
  `disagreements.tsv` (inputs where the rules-only and hybrid readers differ).

  Actions: reads data files, initialises Python, optionally calls a local ollama server,
  writes files, prints the report and exits the JVM."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test.check :as tc]
            [clojure.test.check.properties :as prop]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext-address-verify-test :as rules]
            [last-minute.coding-challenge-4.ext.address-heldout :as heldout]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [last-minute.coding-challenge-4.ext.address-nlp-python :as py-anlp]
            [last-minute.coding-challenge-4.ext.address-proposer-python :as pyp]
            [last-minute.coding-challenge-4.ext.address-proposers :as props]
            [last-minute.coding-challenge-4.ext.address-verify :as av])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(set! *warn-on-reflection* true)

(def ^:private heldout-seed
  "Seed 7 shaped one verifier fix; 2027 is the run nothing was tuned on."
  2027)

(defn- fmt [x] (if (float? x) (format "%.3f" (double x)) (str x)))

(defn- table [header rows]
  (str/join "\n" (concat [(str "| " (str/join " | " header) " |")
                          (str "|" (str/join "|" (repeat (count header) " --- ")) "|")]
                         (map #(str "| " (str/join " | " (map fmt %)) " |") rows))))

(defn- key-of [address]
  (when address
    (let [nk @#'av/name-key]
      (into {} (map (fn [k] [k (some-> (get address k) nk not-empty)])) [:province :district :ward]))))

(defn- metrics-row [label n-note m]
  [label n-note (:positives m) (:wrong-sure m) (:correct-sure m) (:recall m)
   (:not-sure-rate m) (:ms-per-call m)])

(def ^:private metrics-header
  ["proposer" "n" "positives" "wrong sure" "correct sure" "recall" "not-sure rate" "ms/call"])

(defn- every-nth [k xs] (vec (take-nth k xs)))

(defn- heldout-section [ref gaz ollama-model ollama-n]
  (let [cases (heldout/heldout-set ref heldout-seed)
        sample (every-nth (max 1 (quot (count cases) ollama-n)) cases)
        proposers (cond-> [[:mentions #(av/propose-mentions ref %) cases]
                           [:rules (props/rules-proposer gaz) cases]
                           [:python (pyp/python-proposer gaz) cases]
                           [:hybrid (pyp/hybrid-proposer gaz) cases]
                           [:mentions-on-ollama-sample #(av/propose-mentions ref %) sample]
                           [:hybrid-on-ollama-sample (pyp/hybrid-proposer gaz) sample]]
                    ollama-model (conj [:ollama (props/ollama-proposer "http://localhost:11434" ollama-model) sample]))
        results (mapv (fn [[k p cs]] [k (heldout/evaluate ref p cs) (count cs)]) proposers)
        reasons (frequencies (mapcat (comp :reasons :verdict)
                                     (filter :label (:rows (second (first results))))))]
    {:results results
     :md (str "## Held-out set (seed " heldout-seed ", built from the mapping, never tuned on)\n\n"
              (table metrics-header (map (fn [[k m n]] (metrics-row (name k) n m)) results))
              "\n\nNot-sure reasons on positives, mentions proposer: "
              (pr-str (into (sorted-map) reasons))
              "\n\nWrong confident examples (any proposer): "
              (pr-str (vec (mapcat (fn [[_ m]] (:wrong-examples m)) results))) "\n")}))

(defn- panel-section [ref gaz]
  (let [cases (json/read-value (slurp (io/file "data/ext/address-eval-set.json") :encoding "UTF-8")
                               json/keyword-keys-object-mapper)
        hybrid (pyp/hybrid-proposer gaz)
        score (fn [proposer]
                (let [rows (map (fn [{:keys [raw gold]}]
                                  (let [v (av/verify ref raw (proposer (av/proposal-request ref raw)))
                                        sure? (= :sure (:decision v))]
                                    {:sure? sure? :right? (and sure? (= (key-of gold) (key-of (:address v))))}))
                                cases)]
                  [(count rows) (count (filter :sure? rows)) (count (filter :right? rows))
                   (count (filter #(and (:sure? %) (not (:right? %))) rows))]))
        old-hybrid (map (fn [{:keys [raw gold]}]
                          (let [r (py-anlp/parse-hybrid gaz raw)]
                            {:auto? (= :auto (:route r)) :right? (= (key-of gold) (key-of (:address r)))}))
                        cases)]
    (str "## The 42-case panel (secondary; not the gate)\n\n"
         (table ["reader" "n" "sure or auto" "correct" "wrong confident"]
                [(into ["verifier + mentions"] (score #(av/propose-mentions ref %)))
                 (into ["verifier + hybrid"] (score hybrid))
                 ["current parse-hybrid" (count old-hybrid) (count (filter :auto? old-hybrid))
                  (count (filter #(and (:auto? %) (:right? %)) old-hybrid))
                  (count (filter #(and (:auto? %) (not (:right? %))) old-hybrid))]])
         "\n\nThe panel's gold labels include demo wards outside the mapping, which the verifier never confirms.\n")))

(defn- public-addresses []
  (let [from-load (with-open [in (java.util.zip.GZIPInputStream. (io/input-stream "../load/orders-1m.jsonl.gz"))
                              rdr (io/reader in :encoding "UTF-8")]
                    (into #{} (comp (take 200000)
                                    (mapcat #(let [o (json/read-value % json/keyword-keys-object-mapper)]
                                               [(:from o) (:to o)])))
                          (line-seq rdr)))
        examples (json/read-value (slurp (io/file "../examples/worked-examples.json") :encoding "UTF-8")
                                  json/keyword-keys-object-mapper)
        from-examples (into #{} (filter #(and (map? %) (contains? % :province)))
                            (tree-seq coll? #(if (map? %) (vals %) (seq %)) examples))]
    (sort-by pr-str (into from-load from-examples))))

(defn- public-section [ref]
  (let [rows (for [a (public-addresses)
                   :let [raw (str/join ", " (remove str/blank? [(:ward a) (:district a) (:province a)]))
                         v (av/verify ref raw (av/propose-mentions ref (av/proposal-request ref raw)))]]
               [raw (name (:decision v)) (if (= :sure (:decision v))
                                           (pr-str (:address v))
                                           (pr-str (:reasons v)))])]
    (str "## Every distinct address in the public data (load file, first 200k orders, and worked examples)\n\n"
         "Rendered as `ward, district, province`.\n\n"
         (table ["text" "decision" "address or reasons"] rows) "\n")))

(defn- bridge-log! [ref gaz out-dir cases]
  (let [f (io/file out-dir "bridge-log.jsonl")
        records (atom [])
        proposer (props/logging (pyp/python-proposer gaz) #(swap! records conj %))]
    (doseq [raw cases] (proposer (av/proposal-request ref raw)))
    (with-open [w (io/writer f :encoding "UTF-8")]
      (doseq [r @records] (.write w (str (json/write-value-as-string r) "\n"))))
    (str "## Bridge log\n\n" (count @records) " Python calls logged to `bridge-log.jsonl`; mean "
         (fmt (/ (reduce + (map :elapsed-ms @records)) (max 1 (count @records)))) " ms per call.\n")))

(defn- disagreements! [gaz out-dir texts]
  (let [rows (for [raw texts
                   :let [d (anlp/parse-deterministic gaz raw)
                         h (py-anlp/parse-hybrid gaz raw)]
                   :when (or (not= (:route d) (:route h)) (not= (:address d) (:address h)))]
               [raw (:route d) (pr-str (:address d)) (:route h) (pr-str (:address h))])]
    (with-open [w (io/writer (io/file out-dir "disagreements.tsv") :encoding "UTF-8")]
      (.write w "text\trules_route\trules_address\thybrid_route\thybrid_address\n")
      (doseq [r rows] (.write w (str (str/join "\t" (map #(str/replace (str %) #"[\t\n]" " ") r)) "\n"))))
    (str "## Rules-only versus hybrid disagreements\n\n" (count rows) " of " (count texts)
         " inputs differ in route or address (`disagreements.tsv`). Of those, the hybrid is `:auto` on "
         (count (filter #(= :auto (nth % 3)) rows)) ".\n")))

(defn- normalisation-section [ref gaz cases]
  (let [python (pyp/python-proposer gaz)
        variants (fn [raw] [raw (.toUpperCase ^String raw Locale/ROOT) (Normalizer/normalize ^String raw Normalizer$Form/NFD)])
        run (fn [field]
              (let [rows (for [{:keys [raw label]} cases]
                           (let [vs (variants raw)
                                 props (map #(set (map key-of (:candidates (python (assoc (av/proposal-request ref %)
                                                                                           :text (get (av/proposal-request ref %) field))))))
                                            vs)
                                 verdicts (map #(av/verify ref % (python (assoc (av/proposal-request ref %)
                                                                                :text (get (av/proposal-request ref %) field))))
                                               vs)]
                             {:invariant? (apply = props)
                              :correct (count (filter #(and (= :sure (:decision %)) (= label (:address %))) verdicts))
                              :wrong (count (filter #(and (= :sure (:decision %)) (not= label (:address %))) verdicts))}))]
                [(count rows) (count (filter :invariant? rows)) (reduce + (map :correct rows)) (reduce + (map :wrong rows))]))]
    (str "## Normalisation before or after the bridge (Python proposer)\n\n"
         "Each positive is sent as written, in upper case and in NFD. `as written` sends the text; "
         "`canonical` sends the verifier's canonical text (normalised before the bridge).\n\n"
         (table ["sent to Python" "addresses" "same proposal in all 3 forms" "correct sure (of 3n)" "wrong sure"]
                [(into ["as written (after the bridge)"] (run :text))
                 (into ["canonical (before the bridge)"] (run :canonical))])
         "\n")))

(defn- legacy-properties [gaz]
  (let [check (fn [label reader]
                (let [res (tc/quick-check 300
                                          (prop/for-all [content @#'rules/gen-negative
                                                         surface (@#'rules/gen-surface 6)]
                                            (not= :auto (:route (reader (@#'rules/text-of content surface)))))
                                          {:seed 20261213})
                      [content surface] (get-in res [:shrunk :smallest])]
                  [label (if (:pass? res) "pass" "FAIL") (:num-tests res)
                   (if (:pass? res) "" (pr-str (@#'rules/text-of content surface)))]))]
    (str "## The property generators against the current readers\n\n"
         "Rule: a mention the address cannot explain is never `:auto`. 300 trials, same seed as the suite.\n\n"
         (table ["reader" "result" "trials" "shrunk counterexample"]
                [(check "parse-deterministic" #(anlp/parse-deterministic gaz %))
                 (check "parse-hybrid" #(py-anlp/parse-hybrid gaz %))])
         "\n")))

(defn -main
  "Runs every experiment and writes the report; see the namespace docstring for `args`."
  [& args]
  (let [opts (apply hash-map args)
        out-dir (doto (io/file (get opts "--out" "target/address-proposer-eval")) (.mkdirs))
        ollama-model (get opts "--ollama")
        ollama-n (parse-long (get opts "--ollama-n" "120"))
        ref (av/load-reference "../data" "data/ext")
        gaz (anlp/load-gazetteer "../data" "data/ext")
        _ (py-anlp/init-python!)
        {:keys [md]} (heldout-section ref gaz ollama-model ollama-n)
        heldout-cases (heldout/heldout-set ref heldout-seed)
        panel (map :raw (json/read-value (slurp (io/file "data/ext/address-eval-set.json") :encoding "UTF-8")
                                         json/keyword-keys-object-mapper))
        report (str/join "\n"
                         [(str "# Address proposer experiments\n\nOllama model: " (or ollama-model "not run") "\n")
                          md
                          (panel-section ref gaz)
                          (public-section ref)
                          (bridge-log! ref gaz out-dir (concat panel (map :raw (every-nth 10 heldout-cases))))
                          (disagreements! gaz out-dir (concat panel (map :raw heldout-cases)))
                          (normalisation-section ref gaz (every-nth 5 (filter #(= :positive (:kind %)) heldout-cases)))
                          (legacy-properties gaz)])]
    (spit (io/file out-dir "report.md") report :encoding "UTF-8")
    (println report)
    (shutdown-agents)
    (System/exit 0)))
