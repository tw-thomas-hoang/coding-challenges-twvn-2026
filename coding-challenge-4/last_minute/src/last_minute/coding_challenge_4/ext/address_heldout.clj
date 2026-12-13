(ns last-minute.coding-challenge-4.ext.address-heldout
  "Held-out labelled address set, built by a seeded script from the official mapping and
  never used for tuning, plus the metrics that score a proposer on it.

  The renderings deliberately use other vocabulary than the property tests: other
  distractors, separators (`|`, en dash, newline), English and zero-padded district
  forms, `T.P`, English city codes, unaccented spellings and one-letter diacritic typos. Positives are
  labelled with their mapping address; negatives add one mention the address cannot
  explain and are labelled nil.

  The vocabulary (aliases, distractors, separators, unknown districts) lives in
  `address-heldout-vocab.json` next to the other extension data.

  Actions: `heldout-set` reads that file; `evaluate` calls the proposer and reads
  `System/nanoTime` to time each call."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.address-verify :as av])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale Random]))

(set! *warn-on-reflection* true)

(defn- pick [^Random rng xs] (nth xs (.nextInt rng (count xs))))

(defn- strip-marks [^String s]
  (-> (Normalizer/normalize s Normalizer$Form/NFD)
      (str/replace #"\p{M}+" "")
      (str/replace "đ" "d")
      (str/replace "Đ" "D")))

(def ^:private typo-swaps
  {\ế \ê \ê \ế \ạ \a \à \á \ư \u \ơ \o \ộ \ô \ố \ộ \ờ \ở \í \ì \ủ \u \ò \ó \ả \ã})

(defn- typo
  "Replaces the first letter of `s` that has a listed confusable diacritic."
  [^String s]
  (if-let [i (first (keep-indexed (fn [i c] (when (typo-swaps c) i)) s))]
    (str (subs s 0 i) (typo-swaps (.charAt s i)) (subs s (inc i)))
    s))

(defn- province-forms [vocab p]
  (into [p (str "Tỉnh " p) (str "TP. " p) (str "Thành phố " p) (str "T.P " p) (strip-marks p)]
        (get-in vocab [:province_aliases (keyword p)])))

(defn- district-forms [d]
  (if-let [[_ n] (re-matches #"Quận (\d+)" d)]
    [d (str "Q." n) (str "Q" n) (str "quận 0" n) (str "District " n)]
    [d (str "Quận " d) (str "Q." d) (str "TP " d) (str "Thị xã " d) (str "Huyện " d) (strip-marks d)]))

(defn- ward-forms [w]
  [w (str "Phường " w) (str "P." w) (str "P " w) (str "phường " w) (str "Phuong " (strip-marks w))])

(defn- surface [^Random rng separators parts]
  (let [order (vec (sort-by (fn [_] (.nextDouble rng)) parts))
        ^String text (reduce (fn [acc part] (str acc (pick rng separators) part)) (first order) (rest order))]
    (case (.nextInt rng 5)
      0 (.toUpperCase text Locale/ROOT)
      1 (.toLowerCase text Locale/ROOT)
      2 (Normalizer/normalize text Normalizer$Form/NFD)
      text)))

(defn- render-address [^Random rng vocab {:keys [province district ward]} typo?]
  (let [named (cond-> [(pick rng (ward-forms ward)) (pick rng (province-forms vocab province))]
                district (conj (pick rng (district-forms district))))
        named (if typo? (update named (.nextInt rng (count named)) typo) named)]
    (into named (take (.nextInt rng 3) (sort-by (fn [_] (.nextDouble rng)) (:distractors vocab))))))

(defn- conflict [^Random rng vocab all-addresses {:keys [province] :as address}]
  (let [own (set (remove nil? (vals address)))
        ;; A conflict must name something the address itself does not.
        others (remove #(some own (remove nil? (vals %))) all-addresses)
        other (pick rng others)]
    (case (.nextInt rng 6)
      0 (str "Quận " (pick rng (:unknown_districts vocab)))
      1 (str "P. " (:ward other))
      2 (if (:district other) (str "Q. " (:district other)) (str "Phường " (+ 10 (.nextInt rng 9))))
      3 (str "Phường " (+ 10 (.nextInt rng 9)))
      4 (if (= province (:province other)) "cạnh chợ" (:province other))
      5 (:ward other))))

(defn heldout-set
  "Returns the held-out cases for `ref` and `seed`: for every mapping address in `ref`, 25
  positive renderings (one in seven with a diacritic typo) labelled with the address and
  15 negative renderings labelled nil. Each case is a map of `:raw`, `:label` and `:kind`
  (`:positive`, `:typo` or `:negative`). The same seed and vocabulary file always return
  the same vector. Throws when the vocabulary file is missing."
  [ref seed]
  (let [rng (Random. (long seed))
        vocab (json/read-value (slurp (io/file (:ext-dir ref) "address-heldout-vocab.json") :encoding "UTF-8")
                               json/keyword-keys-object-mapper)
        separators (:separators vocab)
        all (mapv :address (:addresses ref))]
    (vec (for [address all
               i (range 40)
               :let [positive? (< i 25)
                     typo? (and positive? (zero? (mod i 7)))
                     parts (render-address rng vocab address typo?)]]
           (if positive?
             {:raw (surface rng separators parts) :label address :kind (if typo? :typo :positive)}
             {:raw (surface rng separators (conj parts (conflict rng vocab all address))) :label nil :kind :negative})))))

(defn evaluate
  "Returns the metrics of `proposer` (a function from `ProposalRequest` to
  `ProposalResponse`) on `cases` under `ref`: `:n`, `:positives`, `:wrong-sure` (sure
  with an address other than the label, or sure on a negative), `:correct-sure`,
  `:recall` (correct sure over positives), `:not-sure-rate` (over all cases),
  `:ms-per-call` (proposer plus verifier, mean wall time) and up to five
  `:wrong-examples`."
  [ref proposer cases]
  (let [rows (mapv (fn [{:keys [raw label] :as c}]
                     (let [start (System/nanoTime)
                           verdict (av/verify ref raw (proposer (av/proposal-request ref raw)))
                           ms (/ (double (- (System/nanoTime) start)) 1e6)
                           sure? (= :sure (:decision verdict))]
                       (assoc c :verdict verdict :ms ms
                              :wrong? (and sure? (not= label (:address verdict)))
                              :correct? (and sure? (= label (:address verdict))))))
                   cases)
        n (count rows)
        positives (count (filter :label rows))
        correct (count (filter :correct? rows))
        wrong (filter :wrong? rows)]
    {:n n
     :positives positives
     :wrong-sure (count wrong)
     :correct-sure correct
     :recall (if (pos? positives) (/ (double correct) positives) 0.0)
     :not-sure-rate (if (pos? n) (/ (double (count (remove (comp #{:sure} :decision :verdict) rows))) n) 0.0)
     :ms-per-call (if (pos? n) (/ (reduce + (map :ms rows)) n) 0.0)
     :wrong-examples (mapv #(select-keys % [:raw :label :verdict]) (take 5 wrong))
     :rows rows}))
