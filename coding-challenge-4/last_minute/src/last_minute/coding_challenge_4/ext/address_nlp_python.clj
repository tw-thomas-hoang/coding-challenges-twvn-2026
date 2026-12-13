(ns last-minute.coding-challenge-4.ext.address-nlp-python
  "Optional Python Vietnamese NLP fallback (`underthesea` word tokenization + `rapidfuzz`
  fuzzy matching) via `libpython-clj2`, plus an evaluation benchmark CLI.

  Boundaries: isolated behind the `:ext-address-nlp` alias in `deps.edn` so the judged
  uberjar never bundles `libpython-clj` or Python. Leaves deterministic gazetteer loading,
  exact/ASCII parsing, and PII redaction to `ext.address-nlp`. Contains no hardcoded city
  names and never prints raw house or phone numbers.

  Actions: every public function performs side effects (`init-python!` mutates process-global
  Python runtime state; `parse-python-fallback`, `parse-hybrid`, and `evaluate-dataset`
  initialize Python on demand; `evaluate-dataset` reads JSON from disk; `-main` prints to
  stdout and exits the JVM)."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp]
            [libpython-clj2.python :as py])
  (:import [java.text Normalizer Normalizer$Form]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (json/object-mapper {:decode-key-fn true}))

(def ^:private py-state (atom nil))

(def ^:private note-strip-re
  #"(?i)(?:giao\s+.*|gọi\s+trước.*|goi\s+truoc.*|gọi\s+0\d{8,10}.*|\+?84\d{9,10}|\b0\d{9,10}\b)")

(def ^:private ward-prefix-re
  #"(?iu)^(?:phường|phuong|xã|xa|thị trấn|thi tran|p|x|tt)(?:\.\s*|\s+|(?=\d))")

(defn init-python!
  "Initializes `libpython-clj2` once against `CC4_PYTHON_EXE` (or
  `\".venv-address-nlp/bin/python\"` relative to the working directory), imports
  `underthesea`, `rapidfuzz.process`, and `rapidfuzz.fuzz`, caches the module handles in
  `py-state`, and returns `{:underthesea :rf-process :rf-fuzz}`. Throws `ex-info` with
  `:python-executable` when the interpreter is missing. Not synchronized for concurrent
  cold-start calls; initialize once before parallel use."
  []
  (or @py-state
      (let [exe (or (System/getenv "CC4_PYTHON_EXE")
                    (.getAbsolutePath (io/file ".venv-address-nlp/bin/python")))]
        (when-not (.exists (io/file exe))
          (throw (ex-info (str "Pinned Python venv not found at " exe
                               ". Run `mise exec -- bb ext:setup-address-nlp` first.")
                          {:python-executable exe})))
        (py/initialize! {:python-executable exe})
        (let [underthesea (py/import-module "underthesea")
              rf-process (py/import-module "rapidfuzz.process")
              rf-fuzz (py/import-module "rapidfuzz.fuzz")
              st {:underthesea underthesea
                  :rf-process rf-process
                  :rf-fuzz rf-fuzz}]
          (reset! py-state st)
          st))))

(defn- rf-best-match
  "Finds the best fuzzy match for normalized ASCII `query` in `ascii-map` using
  rapidfuzz.process.extractOne (ratio scorer). Returns {:value :score} when score >= min-score."
  [{:keys [rf-process rf-fuzz]} ^String query ascii-map ^double min-score]
  (when (and (>= (count query) 3) (seq ascii-map))
    (let [choices (vec (keys ascii-map))
          ratio-fn (py/get-attr rf-fuzz "ratio")
          res (py/call-attr-kw rf-process "extractOne" [query choices]
                               {:scorer ratio-fn :score_cutoff min-score})]
      (when res
        (let [[matched-key score _idx] (vec res)]
          {:value (get ascii-map matched-key)
           :score (double score)})))))

(defn- py-word-tokenize [{:keys [underthesea]} ^String s]
  (vec (py/call-attr underthesea "word_tokenize" s)))

(defn- candidate-chunks
  "Combines comma/dash segments with underthesea Vietnamese word-tokenized spans."
  [py-env ^String raw]
  (let [cleaned (-> (Normalizer/normalize raw Normalizer$Form/NFC)
                    (str/replace note-strip-re "")
                    (str/replace #"^[\s,;\-]+|[\s,;\-]+$" ""))
        comma-parts (->> (str/split cleaned #"\s*,\s*|\s+-\s+")
                         (map str/trim)
                         (remove str/blank?)
                         vec)
        toks (->> (py-word-tokenize py-env cleaned)
                  (map str)
                  (remove #(or (str/blank? %) (contains? #{"," "-" ";"} %)))
                  vec)
        bigrams (vec (for [i (range (max 0 (dec (count toks))))]
                       (str (nth toks i) " " (nth toks (inc i)))))
        trigrams (vec (for [i (range (max 0 (- (count toks) 2)))]
                        (str (nth toks i) " " (nth toks (inc i)) " " (nth toks (+ i 2)))))]
    {:comma-parts comma-parts
     :tokens toks
     :spans (vec (distinct (concat (reverse comma-parts) (reverse trigrams) (reverse bigrams) (reverse toks))))}))

(defn- find-best-in-spans
  [py-env spans exact-map ascii-map aliases min-score]
  (let [ms (double min-score)]
    (or (some (fn [s]
                (when-let [m (anlp/match-token s exact-map ascii-map aliases)]
                  {:value (:value m) :score (* 100.0 (double (:confidence m))) :span s :how (:how m)}))
              spans)
        (reduce
         (fn [acc s]
           (let [q (anlp/norm-ascii s)]
             (if-let [m (rf-best-match py-env q ascii-map ms)]
               (if (or (nil? acc) (> (double (:score m)) (double (:score acc))))
                 (assoc m :span s :how :rapidfuzz)
                 acc)
               acc)))
         nil
         spans))))

(defn parse-python-fallback
  "Parses `raw` using `underthesea` word tokenization and `rapidfuzz` ratio matching over
  `gaz` (from `ext.address-nlp/load-gazetteer`) at confidence `threshold` (default `0.85`).
  Calls `init-python!` on demand. Returns the same result map shape as
  `ext.address-nlp/parse-deterministic`, with `:method :python-underthesea-fallback` and
  `:reason` in `#{:py-unknown-province :py-recovered-3level :py-recovered-2level :py-partial}`.
  Fuzzy (`:rapidfuzz`) component scores are capped at `0.84` so fuzzy-only recoveries fail
  closed to `:route :fallback` at the default `0.85` threshold."
  ([gaz raw] (parse-python-fallback gaz raw 0.85))
  ([gaz raw threshold]
   (let [py-env (init-python!)
         {:keys [comma-parts spans]} (candidate-chunks py-env (str raw))
         redacted (anlp/redact-pii (str raw))
         prov-m (find-best-in-spans py-env spans (:prov-exact gaz) (:prov-ascii gaz) (:aliases gaz) 82.0)]
     (if-not prov-m
       {:address {:province nil :district nil :ward nil}
        :road-access (anlp/detect-road-access (str raw))
        :point {:status :unknown-ward :ward-key [nil nil]}
        :confidence 0.20
        :method :python-underthesea-fallback
        :route :fallback
        :reason :py-unknown-province
        :redacted-preview redacted}
       (let [prov (:value prov-m)
             p-score (double (:score prov-m))
             rem-spans (vec (remove #(= % (:span prov-m)) spans))
             ;; Check if there is an explicit ward-prefixed chunk (e.g., "P. ...")
             ward-prefixed-spans (filterv #(boolean (re-find ward-prefix-re %)) comma-parts)
             dist-cands (get-in gaz [:districts-by-prov prov] #{})
             dist-exact (into {} (map (fn [d] [d d])) dist-cands)
             dist-ascii (into {} (map (fn [d] [(anlp/norm-ascii d) d])) dist-cands)
             ;; Match district only on chunks that are NOT ward-prefixed
             dist-spans (vec (remove #(boolean (re-find ward-prefix-re %)) rem-spans))
             dist-m (find-best-in-spans py-env dist-spans dist-exact dist-ascii nil 85.0)
             ward-cands (if dist-m
                          (get-in gaz [:wards-by-prov-dist [prov (:value dist-m)]] #{})
                          (get-in gaz [:wards-by-prov prov] #{}))
             w-exact (into {} (map (fn [w] [w w])) ward-cands)
             w-ascii (into {} (map (fn [w] [(anlp/norm-ascii w) w])) ward-cands)
             w-search-spans (if (seq ward-prefixed-spans)
                              (vec (concat ward-prefixed-spans rem-spans))
                              (vec (remove #(= % (:span dist-m)) rem-spans)))
             ward-m (find-best-in-spans py-env w-search-spans w-exact w-ascii nil 80.0)
             ;; Exact and alias matches keep full score; rapidfuzz matches cap at 0.84 (below default 0.85 auto threshold).
             score->conf (fn [{:keys [score how]}]
                           (let [sc (/ (double score) 100.0)]
                             (if (= :rapidfuzz how)
                               (min 0.84 (* 0.90 sc))
                               sc)))
             address {:province prov
                      :district (when dist-m (:value dist-m))
                      :ward (when ward-m (:value ward-m))}
             explicit-district-missing? (and (nil? dist-m)
                                             (boolean (re-find #"(?iu)(?:\b(?:quận|quan|huyện|huyen|thị xã|thi xa|q|h|tx)(?:\.\s*|\s+|(?=\d)))"
                                                               (Normalizer/normalize (str raw) Normalizer$Form/NFC))))
             raw-conf (cond
                        (and dist-m ward-m) (min (score->conf prov-m) (score->conf dist-m) (score->conf ward-m))
                        ward-m (min (score->conf prov-m) (score->conf ward-m))
                        dist-m (* 0.55 (min (score->conf prov-m) (score->conf dist-m)))
                        :else (* 0.40 (/ p-score 100.0)))
             conf (if explicit-district-missing? (min raw-conf 0.75) raw-conf)
             conf-r (/ (double (Math/round (* (double conf) 1000.0))) 1000.0)]
         {:address address
          :road-access (anlp/detect-road-access (str raw))
          :point (anlp/attach-ward-point (:wards-table gaz) address redacted)
          :confidence conf-r
          :method :python-underthesea-fallback
          :route (if (>= conf-r (double threshold)) :auto :fallback)
          :reason (cond
                    (and dist-m ward-m) :py-recovered-3level
                    ward-m :py-recovered-2level
                    :else :py-partial)
          :redacted-preview redacted})))))

(defn parse-hybrid
  "Returns the parse-result map of `ext.address-nlp/parse-deterministic` for `gaz` and
  `raw` at `threshold` (default `0.85`) when it is `:auto` or a terminal administrative
  conflict. Otherwise calls `parse-python-fallback`, which initialises Python on demand
  (process-global side effect on the first call), and returns its result unless it
  replaces the recognised province, in which case the deterministic result stands."
  ([gaz raw] (parse-hybrid gaz raw 0.85))
  ([gaz raw threshold]
   (let [det (anlp/parse-deterministic gaz raw threshold)]
     (if (or (= :auto (:route det))
             (#{:district-ward-conflict :district-province-conflict :ambiguous-province
                :ambiguous-ward :ambiguous-district :unknown-district} (:reason det)))
       det
       (let [fallback (parse-python-fallback gaz raw threshold)
             province (get-in det [:address :province])]
         (if (and province (not= province (get-in fallback [:address :province])))
           det
           fallback))))))

(defn- addr-match? [pred-addr gold]
  (and (= (:province pred-addr) (:province gold))
       (= (:district pred-addr) (:district gold))
       (= (:ward pred-addr) (:ward gold))))

(defn evaluate-dataset
  "Reads labelled cases from `eval-path` (UTF-8 JSON array of `{:raw :gold :bucket}`, must
  be non-empty), evaluates deterministic-only vs `parse-hybrid` on `gaz` at `threshold`,
  and runs in-process throughput loops (500 deterministic passes, 20 hybrid passes). Calls
  `init-python!` eagerly before evaluation. Returns `{:total :threshold :deterministic
  :hybrid :full-accuracy :auto-precision :python-calls :python-recovered :det-addr-per-s
  :det-us-per-addr :hyb-addr-per-s :hyb-us-per-addr :rows}`."
  [gaz eval-path threshold]
  (init-python!)
  (let [cases (json/read-value (slurp (io/file eval-path) :encoding "UTF-8") read-mapper)
        n (count cases)
        det-results (mapv #(assoc % :pred (anlp/parse-deterministic gaz (:raw %) threshold)) cases)
        hyb-results (mapv #(assoc % :pred (parse-hybrid gaz (:raw %) threshold)) cases)
        score-fn (fn [rows]
                   (let [p-ok (count (filter #(= (get-in % [:pred :address :province]) (get-in % [:gold :province])) rows))
                         d-ok (count (filter #(= (get-in % [:pred :address :district]) (get-in % [:gold :district])) rows))
                         w-ok (count (filter #(= (get-in % [:pred :address :ward]) (get-in % [:gold :ward])) rows))
                         f-ok (count (filter #(addr-match? (get-in % [:pred :address]) (:gold %)) rows))
                         autos (filter #(= :auto (get-in % [:pred :route])) rows)
                         auto-n (count autos)
                         auto-ok (count (filter #(addr-match? (get-in % [:pred :address]) (:gold %)) autos))]
                     {:prov-ok p-ok :dist-ok d-ok :ward-ok w-ok :full-ok f-ok
                      :full-accuracy (/ (double f-ok) (double n))
                      :auto-count auto-n
                      :auto-rate (/ (double auto-n) (double n))
                      :auto-ok auto-ok
                      :auto-precision (if (pos? auto-n) (/ (double auto-ok) (double auto-n)) 1.0)}))
        det-s (score-fn det-results)
        hyb-s (score-fn hyb-results)
        py-calls (count (filter #(= :python-underthesea-fallback (get-in % [:pred :method])) hyb-results))
        py-recovered (count (filter (fn [[d h]]
                                      (and (not (addr-match? (get-in d [:pred :address]) (:gold d)))
                                           (addr-match? (get-in h [:pred :address]) (:gold h))))
                                    (map vector det-results hyb-results)))
        ;; Throughput benchmarks
        n-det-passes 500
        t0 (System/nanoTime)
        _ (dotimes [_ n-det-passes]
            (doseq [c cases] (anlp/parse-deterministic gaz (:raw c) threshold)))
        det-ms (/ (double (- (System/nanoTime) t0)) 1e6)
        det-ops (* n-det-passes n)
        det-rate (/ (double det-ops) (/ det-ms 1000.0))

        n-hyb-passes 20
        t1 (System/nanoTime)
        _ (dotimes [_ n-hyb-passes]
            (doseq [c cases] (parse-hybrid gaz (:raw c) threshold)))
        hyb-ms (/ (double (- (System/nanoTime) t1)) 1e6)
        hyb-ops (* n-hyb-passes n)
        hyb-rate (/ (double hyb-ops) (/ hyb-ms 1000.0))]
    {:total n
     :threshold threshold
     :deterministic det-s
     :hybrid hyb-s
     :full-accuracy (:full-accuracy hyb-s)
     :auto-precision (:auto-precision hyb-s)
     :python-calls py-calls
     :python-recovered py-recovered
     :det-addr-per-s det-rate
     :det-us-per-addr (/ (* det-ms 1000.0) (double det-ops))
     :hyb-addr-per-s hyb-rate
     :hyb-us-per-addr (/ (* hyb-ms 1000.0) (double hyb-ops))
     :rows hyb-results}))

(defn -main
  "CLI entrypoint: loads the gazetteer from `\"../data\"` and `\"data/ext\"`, evaluates
  `\"data/ext/address-eval-set.json\"` at threshold `0.85`, prints PII-redacted per-case
  results, accuracy summary, and throughput to stdout, shuts down agent pools, and exits
  with status 0. Ignores `_args`."
  [& _args]
  (try
    (let [gaz (anlp/load-gazetteer "../data" "data/ext")
          ev (evaluate-dataset gaz "data/ext/address-eval-set.json" 0.85)
          det (:deterministic ev)
          hyb (:hybrid ev)
          n (:total ev)]
      (println "=== CC4 Vietnamese Address Normalisation Evaluation (deterministic + libpython-clj underthesea) ===")
      (println (format "Dataset: %d labelled cases (from data/ext/address-eval-set.json), threshold=%.2f" n (double (:threshold ev))))
      (println "\n--- Per-case results (PII redacted: house and phone numbers stripped) ---")
      (doseq [{:keys [bucket gold pred]} (:rows ev)]
        (let [ok? (addr-match? (:address pred) gold)]
          (println (format "  [%s] [%-27s %-8s conf=%.2f] (%-32s) -> P=%s D=%s W=%s | point=%s | preview=%s"
                           (if ok? "OK  " "MISS")
                           (name (:method pred))
                           (name (:route pred))
                           (double (:confidence pred))
                           bucket
                           (or (get-in pred [:address :province]) "nil")
                           (or (get-in pred [:address :district]) "nil")
                           (or (get-in pred [:address :ward]) "nil")
                           (name (get-in pred [:point :status]))
                           (:redacted-preview pred)))))
      (println "\n--- Summary ---")
      (println (format "  Deterministic only | prov=%d/%d dist=%d/%d ward=%d/%d full=%d/%d (%.1f%%) | auto=%d/%d (%.1f%%) prec=%d/%d (%.1f%%)"
                       (:prov-ok det) n (:dist-ok det) n (:ward-ok det) n (:full-ok det) n (* 100.0 (double (:full-accuracy det)))
                       (:auto-count det) n (* 100.0 (double (:auto-rate det)))
                       (:auto-ok det) (:auto-count det) (* 100.0 (double (:auto-precision det)))))
      (println (format "  Hybrid (+Python)   | prov=%d/%d dist=%d/%d ward=%d/%d full=%d/%d (%.1f%%) | auto=%d/%d (%.1f%%) prec=%d/%d (%.1f%%)"
                       (:prov-ok hyb) n (:dist-ok hyb) n (:ward-ok hyb) n (:full-ok hyb) n (* 100.0 (double (:full-accuracy hyb)))
                       (:auto-count hyb) n (* 100.0 (double (:auto-rate hyb)))
                       (:auto-ok hyb) (:auto-count hyb) (* 100.0 (double (:auto-precision hyb)))))
      (println (format "  Python fallback    | invoked=%d/%d | newly recovered exact matches=%d"
                       (:python-calls ev) n (:python-recovered ev)))
      (println "\n--- Throughput ---")
      (println (format "  Deterministic only: %.0f addresses/s (%.1f us/address)"
                       (double (:det-addr-per-s ev)) (double (:det-us-per-addr ev))))
      (println (format "  Hybrid (+Python):   %.0f addresses/s (%.1f us/address)"
                       (double (:hyb-addr-per-s ev)) (double (:hyb-us-per-addr ev)))))
    (finally
      (shutdown-agents)))
  (System/exit 0))
