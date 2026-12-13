(ns last-minute.coding-challenge-4.ext.address-verify
  "Optional address verifier: any proposer suggests a province, district and ward, and
  this namespace alone decides `:sure` or `:not-sure` against the official mapping.

  The verifier reads a canonical token sequence: NFC, lower case, every punctuation mark
  as a separator, and a tag glued to a number (`Q7`) split in two. It finds each
  administrative mention in that sequence and says `:sure` only when exactly one mapping
  address explains every mention, grounds each of its own names in the text, and is
  among the proposer's candidates. Separators, case, Unicode form and part order never
  reach the decision, so rewriting them cannot change it.

  Boundaries: the proposal request and response cross the proposer boundary as the Malli
  schemas `ProposalRequest` and `ProposalResponse`. A proposer's score never decides.
  Never on the judged `./run.sh` path; nothing here reads the clock.

  Actions: `load-reference` reads files. Every other public function is pure."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [malli.core :as m])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(set! *warn-on-reflection* true)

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

;; ---------------------------------------------------------------------------
;; Canonical tokens

(defn- fold ^String [^String s]
  (-> (Normalizer/normalize s Normalizer$Form/NFD)
      (str/replace #"\p{M}+" "")
      (str/replace "đ" "d")))

(defn- token-strings [s]
  (let [lower (.toLowerCase (Normalizer/normalize (str s) Normalizer$Form/NFC) Locale/ROOT)]
    (into []
          (comp (remove str/blank?)
                (mapcat #(if-let [[_ tag n] (re-matches #"(p|q|h|x|tt|tx)(\d+)" %)]
                           [tag n]
                           [%])))
          (str/split lower #"[^\p{L}\p{N}]+"))))

(defn- tokens [s]
  (mapv (fn [t] (let [a (fold t)] {:t t :a a :plain? (= t a)})) (token-strings s)))

(def ^:private tag-roles
  (let [province+district #{:province :district}]
    (into {}
          (map (fn [[words roles]] [(str/split words #" ") roles]))
          [["thành phố" province+district] ["thanh pho" province+district] ["tp" province+district]
           ["tỉnh" #{:province}] ["tinh" #{:province}]
           ["quận" #{:district}] ["quan" #{:district}] ["q" #{:district}]
           ["huyện" #{:district}] ["huyen" #{:district}] ["h" #{:district}]
           ["thị xã" #{:district}] ["thi xa" #{:district}] ["tx" #{:district}]
           ["phường" #{:ward}] ["phuong" #{:ward}] ["p" #{:ward}]
           ["xã" #{:ward}] ["xa" #{:ward}] ["x" #{:ward}]
           ["thị trấn" #{:ward}] ["thi tran" #{:ward}] ["tt" #{:ward}]
           ;; English labels: an unread `District 1` would hide a district.
           ["province" #{:province}] ["city" province+district]
           ["district" #{:district}] ["ward" #{:ward}] ["commune" #{:ward}]])))

(def ^:private landmark-words
  "Words that place the address near something rather than at it."
  [["gần"] ["gan"] ["cạnh"] ["canh"] ["chợ"] ["cho"] ["đối" "diện"] ["doi" "dien"]])

(defn- exact-at? [toks i words]
  (and (<= (+ i (count words)) (count toks))
       (every? true? (map-indexed (fn [k w] (= w (:t (nth toks (+ i k))))) words))))

(def ^:private tags-longest-first (sort-by (comp - count key) tag-roles))

(defn- tag-at
  "Returns `[length roles]` of the longest tag starting at token `i`, or nil."
  [toks i]
  (some (fn [[words roles]] (when (exact-at? toks i words) [(count words) roles]))
        tags-longest-first))

(defn- name-key
  "Returns the comparison key of an administrative name: canonical tokens joined by a
  space, without a leading tag such as `Quận` in `Quận 1`."
  [s]
  (let [ts (token-strings s)
        n (or (some (fn [[words]] (when (and (< (count words) (count ts))
                                             (= words (subvec ts 0 (count words))))
                                    (count words)))
                    tags-longest-first)
              0)]
    (str/join " " (subvec ts n))))

;; ---------------------------------------------------------------------------
;; Reference

(defn- read-csv [file]
  (with-open [rdr (io/reader file :encoding "UTF-8")]
    (let [[header & rows] (doall (csv/read-csv rdr))
          ks (mapv keyword header)]
      (mapv #(zipmap ks %) rows))))

(defn- entry [words pairs alias?]
  (let [toks (tokens words)]
    {:toks (mapv :t toks)
     :asc (mapv :a toks)
     :pairs pairs
     :alias? alias?
     :numeric? (every? #(re-matches #"\d+" (:t %)) toks)}))

(defn load-reference
  "Returns the verifier reference built from `mapping.csv` and `provinces.json` in
  `data-dir` and `wards.csv` and `address-aliases.json` in `ext-dir`: the mapping
  addresses that `:sure` may return, the gazetteer of names the mention scan knows, and
  `ext-dir` itself for extension tools that read more files there.
  Throws on missing or unreadable files."
  [data-dir ext-dir]
  (let [rows (read-csv (io/file data-dir "mapping.csv"))
        provinces (json/read-value (slurp (io/file data-dir "provinces.json") :encoding "UTF-8"))
        demo-wards (read-csv (io/file ext-dir "wards.csv"))
        aliases (json/read-value (slurp (io/file ext-dir "address-aliases.json") :encoding "UTF-8"))
        addresses (distinct
                   (concat (for [r rows]
                             {:format :old
                              :address {:province (:old_province r) :district (:old_district r) :ward (:old_ward r)}})
                           (for [r rows]
                             {:format :new
                              :address {:province (:new_province r) :district nil :ward (:new_ward r)}})))
        names (concat (for [p (concat provinces (map :old_province rows) (map :new_province rows))]
                        [p :province])
                      (for [d (map :old_district rows)] [d :district])
                      (for [w (concat (map :old_ward rows) (map :new_ward rows) (map :ward demo-wards))]
                        [w :ward]))
        by-words (reduce (fn [acc [n role]]
                           (update acc (name-key n) (fnil conj #{}) [role (name-key n)]))
                         {} names)
        alias-entries (for [[a target] aliases
                            :let [k (name-key a)]
                            :when (seq k)]
                        (entry k #{[:province (name-key target)]} true))]
    {:ext-dir ext-dir
     :addresses (mapv (fn [{:keys [address] :as a}]
                        (assoc a :keys (update-vals address #(when % (name-key %)))))
                      addresses)
     :entries (into (mapv (fn [[words pairs]] (entry words pairs false)) by-words)
                    alias-entries)}))

;; ---------------------------------------------------------------------------
;; Mentions

(defn- entry-at? [text i {:keys [toks asc alias?]}]
  (let [n (count toks)]
    (and (<= (+ i n) (count text))
         (let [span (subvec text i (+ i n))]
           (or (= (mapv :t span) toks)
               ;; Unaccented text may match by its folded form; accented text must match exactly.
               (and (or alias? (every? :plain? span))
                    (= (mapv :a span) asc)))))))

(defn- longest-entry [entries toks i numeric-ok?]
  (let [hits (filter #(and (or numeric-ok? (not (:numeric? %))) (entry-at? toks i %)) entries)]
    (when (seq hits)
      (let [n (apply max (map (comp count :toks) hits))]
        [n (into #{} (comp (filter #(= n (count (:toks %)))) (mapcat :pairs)) hits)]))))

(defn- scan
  "Returns `{:mentions [{:pairs #{[role key]}}] :unknown-tagged? bool :landmark? bool}`
  for canonical tokens `toks`."
  [entries toks]
  (loop [i 0 acc {:mentions [] :unknown-tagged? false :landmark? false}]
    (if (>= i (count toks))
      acc
      (let [landmark (some #(when (exact-at? toks i %) (count %)) landmark-words)]
        (if-let [[tag-len roles] (tag-at toks i)]
          (let [j (+ i tag-len)
                [n pairs] (longest-entry entries toks j true)
                kept (into #{} (filter (comp roles first)) pairs)]
            (cond
              (>= j (count toks)) (recur (long j) acc)
              (seq kept) (recur (long (+ j n)) (update acc :mentions conj {:pairs kept}))
              :else (recur (long (inc j)) (assoc acc :unknown-tagged? true))))
          (if-let [[n pairs] (longest-entry entries toks i false)]
            (recur (long (+ i n)) (update acc :mentions conj {:pairs pairs}))
            (recur (long (+ i (long (or landmark 1)))) (cond-> acc landmark (assoc :landmark? true)))))))))

(defn- explains? [keys {:keys [pairs]}]
  (some (fn [[role k]] (= k (get keys role))) pairs))

(defn- grounded? [keys mentions]
  (every? (fn [[role k]] (or (nil? k) (some #(contains? (:pairs %) [role k]) mentions)))
          keys))

(defn- readings [ref mentions]
  (filterv (fn [{:keys [keys]}]
             (and (grounded? keys mentions)
                  (every? #(explains? keys %) mentions)))
           (:addresses ref)))

;; ---------------------------------------------------------------------------
;; Boundary

(def ^:private phone-re #"\+?84\d{8,10}|\b0\d{9,10}\b")

(defn proposal-request
  "Returns the `ProposalRequest` for raw address text `raw`: the text without phone
  numbers, its canonical token form, and room for three candidates. `ref` is unused
  today and keeps the signature of a reference-aware request."
  [_ref raw]
  (let [text (str/trim (str/replace (str raw) phone-re ""))]
    {:text text
     :canonical (str/join " " (token-strings text))
     :max-candidates 3}))

(defn propose-mentions
  "Returns a `ProposalResponse` whose candidates are the mapping addresses that explain
  every mention in the canonical text of `request` under `ref`."
  [ref request]
  (let [{:keys [mentions]} (scan (:entries ref) (tokens (:canonical request)))]
    {:proposer :mentions
     :candidates (into []
                       (comp (take (:max-candidates request))
                             (map (fn [{:keys [address]}] (into {} (remove (comp nil? val)) address))))
                       (readings ref mentions))}))

(defn- resolve-key
  "Returns the gazetteer key for proposed name `s` in `role`, matching the exact key or,
  failing that, a unique folded key among the mapping addresses of `ref`."
  [ref role s]
  (when s
    (let [k (name-key s)
          known (into #{} (keep #(get-in % [:keys role])) (:addresses ref))]
      (if (contains? known k)
        k
        (let [folded (filter #(= (fold %) (fold k)) known)]
          (when (= 1 (count folded)) (first folded)))))))

(defn verify
  "Returns a `Verdict` for raw address text `raw` and proposer output `response` under
  `ref`. `:sure` needs all of: a `ProposalResponse` that passes its schema, no tag in front
  of an unknown name, no landmark word, exactly one mapping address that grounds its
  names in the text and explains every mention, and that address among the candidates.
  Otherwise returns `:not-sure` with the reasons in a fixed order."
  [ref raw response]
  (if-not (m/validate ProposalResponse response)
    {:decision :not-sure :reasons [:malformed-response]}
    (let [{:keys [mentions unknown-tagged? landmark?]} (scan (:entries ref) (tokens raw))
          found (readings ref mentions)
          proposed (into #{}
                         (map (fn [c] {:province (resolve-key ref :province (:province c))
                                       :district (resolve-key ref :district (:district c))
                                       :ward (resolve-key ref :ward (:ward c))}))
                         (:candidates response))
          [reading] found
          reasons (cond-> []
                    unknown-tagged? (conj :unknown-tagged-name)
                    landmark? (conj :landmark)
                    (empty? found) (conj :no-mapping-reading)
                    (< 1 (count found)) (conj :ambiguous-reading)
                    (and (= 1 (count found)) (not (contains? proposed (:keys reading))))
                    (conj :proposal-not-confirmed))]
      (if (empty? reasons)
        {:decision :sure :format (:format reading) :address (:address reading)}
        {:decision :not-sure :reasons reasons}))))
