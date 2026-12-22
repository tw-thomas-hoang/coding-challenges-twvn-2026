(ns last-minute.coding-challenge-4.ext.address-nlp
  "Deterministic Vietnamese address gazetteer, prefix-preserving parser, ward-point
  bridge, and PII redactor.

  Boundaries: owns startup gazetteer loading (`load-gazetteer`, action) and pure
  deterministic parsing, normalization, road-access detection, ward-point attachment, and
  PII redaction (calculations). Preserves administrative prefixes (`P.`, `Q.`, etc.) until
  disambiguation completes so post-merger 2-level wards resolve instead of colliding with
  pre-merger districts. Routes low-confidence results to `:fallback` for the optional
  Python NLP fallback (`ext.address-nlp-python`). Contains no hardcoded city names."
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.routing-address :as raddr]
            [malli.core :as m]
            [malli.error :as me])
  (:import [java.text Normalizer Normalizer$Form]
           [java.util.regex Pattern]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper (json/object-mapper {:decode-key-fn false}))

(def ^:private AliasesSchema
  [:map-of [:string {:min 1}] [:string {:min 1}]])

(def ^:private ^Pattern admin-tag-re
  ;; Consume the full tag so a second scan cannot split inside "thị xã".
  #"(?iU)(?:^| )((?<ward>phường|phuong|xã|xa|thị trấn|thi tran|p|x|tt)(?= *\.| |[0-9])|(?<district>quận|quan|huyện|huyen|thị xã|thi xa|q|h|tx)(?= *\.| |[0-9])|(?<province>tỉnh|tinh|thành phố|thanh pho|tp)(?= *\.| )|hcm\b)")

(defn- address-text
  "Returns NFC text with the same separators collapsed as in core name comparison."
  ^String [^String s]
  (-> (Normalizer/normalize s Normalizer$Form/NFC)
      (str/replace #"[\p{javaWhitespace}\p{Zs}]+" " ")
      str/trim))

(defn administrative-role
  "Returns :ward, :district or :province for a leading tag in `token`, or nil."
  [token]
  (let [matcher (.matcher admin-tag-re (address-text (str token)))]
    (when (.lookingAt matcher)
      (cond
        (.group matcher "ward") :ward
        (.group matcher "district") :district
        (.group matcher "province") :province))))

(def ^:private alley-re
  #"(?i)(?:\bngõ\b|\bngo\b|\bngách\b|\bngach\b|\bhẻm\b|\bhem\b|\bkiệt\b|\bkiet\b|\bsẹc\b|\bsec\b|\b\d+/\d+)")

(def ^:private note-re
  #"(?i)(?:giao\s+.*|gọi\s+trước.*|goi\s+truoc.*|gọi\s+0\d{8,10}.*|\+?84\d{9,10}|\b0\d{9,10}\b)")

(def ^:private phone-pii-re
  #"(?:\+?84\d{8,10}|\b0\d{9,10}\b)")

(def ^:private house-alley-pii-re
  #"(?i)(?:\b(?:số|so|ngõ|ngo|ngách|ngach|hẻm|hem|kiệt|kiet)\s+\d+[a-z0-9/\-]*|\b\d+/\d+[a-z0-9/\-]*|\b\d+[a-z]?\b(?=\s+(?:đường|duong|phố|pho|[a-zÀ-ỹ])))")

(defn strip-diacritics
  "Removes Vietnamese diacritics from `s` (mapping `đ`/`Đ` to `d`/`D` and stripping NFD
  combining marks) while preserving letter case. Returns `\"\"` when `s` is `nil` or
  blank."
  ^String [^String s]
  (if (str/blank? s)
    ""
    (let [replaced (-> s
                       (str/replace "đ" "d")
                       (str/replace "Đ" "D"))
          nfd (Normalizer/normalize replaced Normalizer$Form/NFD)]
      (.replaceAll nfd "\\p{InCombiningDiacriticalMarks}+" ""))))

(defn norm-ascii
  "Normalizes administrative unit text `s` to trimmed, single-spaced, lowercase ASCII with
  diacritics removed and a single leading administrative prefix stripped. Returns `\"\"`
  when `s` is `nil` or blank."
  ^String [^String s]
  (if (str/blank? s)
    ""
    (let [cleaned (address-text (str s))
          matcher (.matcher admin-tag-re cleaned)
          name (if (and (.lookingAt matcher) (not= "hcm" (str/lower-case (.group matcher 1))))
                 (str/replace-first (.substring cleaned (.end matcher)) #"^ *\. *|^ +" "")
                 cleaned)]
      (-> name strip-diacritics str/lower-case))))

(defn redact-pii
  "Replaces Vietnamese phone numbers with `\"[PHONE]\"` and street-level house or alley
  numbers with `\"[NUM]\"` in `raw`, collapsing whitespace. Returns `\"\"` when `raw` is
  `nil` or blank. Intended for logs, traces, and deterministic seed keys; does not redact
  personal names or free-form delivery notes."
  ^String [^String raw]
  (if (str/blank? raw)
    ""
    (-> raw
        (str/replace phone-pii-re "[PHONE]")
        (str/replace house-alley-pii-re "[NUM]")
        (str/replace #"\s+" " ")
        str/trim)))

(defn detect-road-access
  "Returns `:alley` when `raw` contains an alley marker (`ngõ`, `ngách`, `hẻm`, `kiệt`,
  `sẹc`, ASCII equivalents, or slash-nested house numbers such as `12/34`), otherwise
  `:main` (including when `raw` is `nil`)."
  [^String raw]
  (if (and (some? raw) (re-find alley-re raw))
    :alley
    :main))

(defn load-gazetteer
  "Reads `provinces.json` and `mapping.csv` from `data-dir`, plus `wards.csv` and
  `address-aliases.json` from `ext-dir`, and returns the gazetteer map shared by
  `parse-deterministic` and `ext.address-nlp-python`:
  - `:prov-exact` `{norm-name -> norm-name}`
  - `:prov-ascii` `{norm-ascii -> norm-name}`
  - `:aliases` `{lowercase-alias -> norm-name}` (validated against `AliasesSchema`)
  - `:districts-by-prov` `{norm-prov -> #{norm-district ...}}`
  - `:wards-by-prov-dist` `{[norm-prov norm-dist] -> #{norm-ward ...}}`
  - `:wards-by-prov` `{norm-prov -> #{norm-ward ...}}`
  - `:mapped-wards-by-prov` the same index before adding demo-only wards
  - `:mapped-old-wards` set of `[norm-prov norm-ward]` pairs with districts in `mapping.csv`
  - `:new-ward-source-districts` source districts keyed by `[new-province new-ward]`
  - `:wards-table` ward lookup table from `ext.data/load-wards-csv`

  Throws `ex-info` on invalid `address-aliases.json` or `wards.csv`, and I/O exceptions
  when required files are missing."
  [data-dir ext-dir]
  (let [prov-raw (json/read-value (slurp (io/file data-dir "provinces.json") :encoding "UTF-8") read-mapper)
        aliases-raw (json/read-value (slurp (io/file ext-dir "address-aliases.json") :encoding "UTF-8") read-mapper)
        _ (when-not (m/validate AliasesSchema aliases-raw)
            (throw (ex-info (str "Invalid address-aliases.json: "
                                 (pr-str (me/humanize (m/explain AliasesSchema aliases-raw))))
                            {:errors (me/humanize (m/explain AliasesSchema aliases-raw))})))
        aliases (into {} (map (fn [[k v]] [(str/lower-case (str/trim k)) (norm/normalize-name v)])) aliases-raw)
        prov-exact (into {} (map (fn [p] [(norm/normalize-name p) (norm/normalize-name p)])) prov-raw)
        prov-ascii (into {} (map (fn [p] [(norm-ascii p) (norm/normalize-name p)])) prov-raw)
        wards-table (ext-data/load-wards-csv ext-dir)
        mapping-rows (with-open [rdr (io/reader (io/file data-dir "mapping.csv") :encoding "UTF-8")]
                       (let [all (doall (csv/read-csv rdr))
                             hdr (mapv keyword (first all))]
                         (mapv #(zipmap hdr %) (rest all))))
        districts-by-prov (atom {})
        wards-by-prov-dist (atom {})
        wards-by-prov (atom {})
        new-ward-source-districts (atom {})
        mapped-old-wards (into #{}
                               (map (fn [{:keys [old_province old_ward]}]
                                      [(norm/normalize-name old_province)
                                       (norm/normalize-name old_ward)]))
                               mapping-rows)]
    (doseq [{:keys [old_province old_district old_ward new_province new_ward]} mapping-rows]
      (let [op (norm/normalize-name old_province)
            od (norm/normalize-name old_district)
            ow (norm/normalize-name old_ward)
            np (norm/normalize-name new_province)
            nw (norm/normalize-name new_ward)]
        (swap! districts-by-prov update op (fnil conj #{}) od)
        (swap! new-ward-source-districts update [np nw] (fnil conj #{}) od)
        (swap! wards-by-prov-dist update [op od] (fnil conj #{}) ow)
        (swap! wards-by-prov update np (fnil conj #{}) nw)
        (swap! wards-by-prov update op (fnil conj #{}) ow)))
    (let [mapped-wards-by-prov @wards-by-prov]
      ;; Ward-only rows may extend the demo catalogue, but cannot override a mapped district.
      (doseq [[[city ward] _] wards-table]
        (swap! wards-by-prov update city (fnil conj #{}) ward)
        (doseq [d (get @districts-by-prov city)
                :when (not (contains? mapped-old-wards [city ward]))]
          (swap! wards-by-prov-dist update [city d] (fnil conj #{}) ward)))
      {:prov-exact prov-exact
       :prov-ascii prov-ascii
       :aliases aliases
       :districts-by-prov @districts-by-prov
       :wards-by-prov-dist @wards-by-prov-dist
       :wards-by-prov @wards-by-prov
       :mapped-wards-by-prov mapped-wards-by-prov
       :mapped-old-wards mapped-old-wards
       :new-ward-source-districts @new-ward-source-districts
       :wards-table wards-table})))

(defn match-token
  "Matches `raw-tok` against `exact-map`, `ascii-map`, and optional `aliases` (may be
  `nil`). Returns `{:value norm-str :confidence double :how kw}`, or `nil` when `raw-tok`
  is `nil`, blank, or unmatched. Precedence: alias on diacritic-stripped raw text (`0.90`,
  `:alias`), exact normalized name (`1.0`, `:exact`), alias on prefix-stripped ASCII
  (`0.90`, `:alias`), then prefix-stripped ASCII (`0.92`, `:ascii`)."
  [raw-tok exact-map ascii-map aliases]
  (when-not (str/blank? raw-tok)
    (let [cleaned (str/lower-case (address-text (str raw-tok)))
          ascii-raw (strip-diacritics cleaned)
          en (norm/normalize-name raw-tok)
          an (norm-ascii raw-tok)]
      (cond
        (and aliases (contains? aliases ascii-raw))
        {:value (get aliases ascii-raw) :confidence 0.90 :how :alias}

        (contains? exact-map en)
        {:value (get exact-map en) :confidence 1.0 :how :exact}

        (and aliases (contains? aliases an))
        {:value (get aliases an) :confidence 0.90 :how :alias}

        (contains? ascii-map an)
        {:value (get ascii-map an) :confidence 0.92 :how :ascii}

        :else nil))))

(defn- split-at-tags [^String part]
  (let [matcher (.matcher admin-tag-re part)]
    (loop [parts [] start 0]
      (if (.find matcher)
        (let [tag-start (.start matcher 1)]
          (recur (cond-> parts
                   (> tag-start start) (conj (.substring part start tag-start)))
                 tag-start))
        (conj parts (.substring part start))))))

(defn split-address-parts
  "Returns trimmed address parts from `raw`, split at commas, parentheses, spaced dashes and administrative tags."
  [^String raw]
  (let [cleaned (-> (address-text raw)
                    (str/replace note-re "")
                    (str/replace #"^[\s,;\-]+|[\s,;\-]+$" ""))]
    (into []
          (comp (mapcat split-at-tags)
                (map str/trim)
                (remove str/blank?))
          (str/split cleaned #"\s*[(),]\s*|\s+-\s+"))))

(defn attach-ward-point
  "Returns a deterministic seeded point map from `ext.routing-address/ward->seeded-point`
  when `address` has non-empty `:province` and `:ward` present in `wards-table` (using
  `seed-key`, defaulting to `\"addr\"` when `nil`), or `{:status :unknown-ward :ward-key
  [province ward]}` otherwise."
  [wards-table address seed-key]
  (let [{:keys [province ward]} address]
    (if (and (seq province) (seq ward))
      (raddr/ward->seeded-point wards-table {:province province :ward ward} (or seed-key "addr"))
      {:status :unknown-ward :ward-key [province ward]})))

(defn- finish-result
  [gaz raw address confidence method threshold reason]
  (let [conf (/ (double (Math/round (* (double confidence) 1000.0))) 1000.0)
        redacted (redact-pii raw)]
    {:address address
     :road-access (detect-road-access raw)
     :point (attach-ward-point (:wards-table gaz) address redacted)
     :confidence conf
     :method method
     :route (if (>= conf (double threshold)) :auto :fallback)
     :reason reason
     :redacted-preview redacted}))

(defn- last-admin-match
  "Prefers the last matching token with the requested prefix, then an unprefixed
  match that cannot also name the other kind of administrative unit."
  [parts hint [exact ascii] [other-exact other-ascii]]
  (let [candidates (rseq parts)
        match #(match-token % exact ascii nil)]
    (or (some #(when (= hint (administrative-role %)) (match %)) candidates)
        (some (fn [part]
                (when-not (administrative-role part)
                  (when-let [candidate (match part)]
                    (when-not (match-token part other-exact other-ascii nil)
                      candidate))))
              candidates))))

(defn- administrative-identity
  "Returns the gazetteer identity of a tagged token, or its normalised unresolved spelling."
  [token exact ascii]
  (if-let [match (match-token token exact ascii nil)]
    [:mapped (:value match)]
    [:unresolved (norm-ascii token)]))

(defn- district-elsewhere?
  "Returns true when `part` names a district of a province other than `prov` in `gaz`."
  [gaz prov part]
  (boolean
   (some (fn [[p districts]]
           (and (not= p prov)
                (match-token part
                             (zipmap districts districts)
                             (into {} (map (fn [d] [(norm-ascii d) d])) districts)
                             nil)))
         (:districts-by-prov gaz))))

(defn- province-selection
  "Selects a recognised province by tag or unambiguous mapping evidence. Returns
  its token index and match, or a reason to abstain."
  [gaz parts]
  (let [last-index (dec (count parts))
        indexes (distinct (concat [last-index 0] (range 1 last-index)))
        candidates (keep (fn [i]
                           (let [part (nth parts i)]
                             (when-let [m (match-token part (:prov-exact gaz) (:prov-ascii gaz) (:aliases gaz))]
                               {:index i :match m
                                :role (administrative-role part)})))
                         indexes)
        explicit (filter #(= :province (:role %)) candidates)
        eligible (remove #(#{:ward :district} (:role %)) candidates)
        province #(get-in % [:match :value])
        first-province (province (first eligible))
        mapped (:mapped-wards-by-prov gaz)
        ambiguous {:reason :ambiguous-province}]
    (cond
      (seq explicit)
      (let [p (province (first explicit))
            competing (remove #(= p (province %)) eligible)]
        (if (and (apply = (map province explicit))
                 (or (empty? competing)
                     (let [wards (get mapped p)
                           exact (zipmap wards wards)
                           ascii (into {} (map (fn [w] [(norm-ascii w) w])) wards)]
                       (every? #(match-token (nth parts (:index %)) exact ascii nil)
                               competing))))
          (first explicit)
          ambiguous))

      (empty? eligible)
      (if (seq candidates) ambiguous {:reason :unknown-province})

      (and (apply = (map province eligible))
           (not-any? (fn [[p wards]]
                       (and (not= p first-province)
                            (contains? wards first-province)))
                     mapped))
      (first eligible)

      :else
      (let [supported
            (filter
             (fn [{:keys [index] :as candidate}]
               (let [p (province candidate)
                     wards (get mapped p)
                     exact (zipmap wards wards)
                     ascii (into {} (map (fn [w] [(norm-ascii w) w])) wards)
                     ward-token? (fn [i]
                                   (let [part (nth parts i)]
                                     (and (not= :district (administrative-role part))
                                          (match-token part exact ascii nil))))]
                 ;; Every competing province name must make sense as a ward here.
                 (and (some ward-token? (remove #{index} indexes))
                      (every? #(or (= p (province %)) (ward-token? (:index %))) eligible))))
             eligible)]
        (if (and (seq supported) (apply = (map province supported)))
          (first supported)
          ambiguous)))))

(defn parse-deterministic
  "Parses Vietnamese address text `raw` against `gaz` (see `load-gazetteer`) with
  confidence `threshold` (default `0.85`). Preserves `P.`/`Q.` administrative prefixes
  until disambiguation finishes so explicitly ward-prefixed tokens resolve as post-merger
  2-level wards before pre-merger district matching. A known district and old ward are
  checked together in any order when tagged or unambiguous. Conflicting administrative
  tokens force `:fallback` at any threshold: two explicit wards, two explicit districts, an
  explicit district of another province, an explicit district the mapping does not list
  for the province, a district that disagrees with its mapped ward,
  or an unresolved province choice.

  Returns the parse-result map shared with `ext.address-nlp-python`:
  - `:address` `{:province str-or-nil :district str-or-nil :ward str-or-nil}`
  - `:road-access` `:alley` or `:main`
  - `:point` seeded ward point map or `{:status :unknown-ward :ward-key [province ward]}`
  - `:confidence` `double` in `[0.0, 1.0]` rounded to 3 decimal places
  - `:method` `:deterministic`
  - `:route` `:auto` when confidence meets the threshold and no district–ward conflict exists
  - `:reason` keyword describing the matched or failed branch
  - `:redacted-preview` PII-redacted text used as the ward-point seed"
  ([gaz raw] (parse-deterministic gaz raw 0.85))
  ([gaz raw threshold]
   (let [parts (split-address-parts (str raw))]
     (if (empty? parts)
       (finish-result gaz raw {:province nil :district nil :ward nil} 0.0 :deterministic threshold :empty)
       (let [{:keys [index match reason]} (province-selection gaz parts)
             prov (:value match)]
         (if reason
           (let [ambiguous? (= :ambiguous-province reason)]
             (cond-> (finish-result gaz raw {:province nil :district nil :ward nil}
                                    (if ambiguous? 0.0 0.20) :deterministic threshold reason)
               ambiguous? (assoc :route :fallback)))
           (let [tail? (= index (dec (count parts)))
                 p-conf (* (if tail? 1.0 0.95) (double (:confidence match)))
                 rest-parts (cond
                              tail? (pop parts)
                              (zero? index) (vec (reverse (subvec parts 1)))
                              :else (into (subvec parts 0 index) (subvec parts (inc index))))
                 last-tok (peek rest-parts)
                 last-hint (when last-tok (administrative-role last-tok))
                 dist-cands (get-in gaz [:districts-by-prov prov] #{})
                 dist-exact (into {} (map (fn [d] [d d])) dist-cands)
                 dist-ascii (into {} (map (fn [d] [(norm-ascii d) d])) dist-cands)
                 ward-cands-2l (get-in gaz [:wards-by-prov prov] #{})
                 w2-exact (into {} (map (fn [w] [w w])) ward-cands-2l)
                 w2-ascii (into {} (map (fn [w] [(norm-ascii w) w])) ward-cands-2l)
                 district-match (last-admin-match rest-parts :district
                                                 [dist-exact dist-ascii] [w2-exact w2-ascii])
                 ward-match (last-admin-match rest-parts :ward
                                              [w2-exact w2-ascii] [dist-exact dist-ascii])
                 ward (:value ward-match)
                 old-ward? (contains? (:mapped-old-wards gaz) [prov ward])
                 ;; A name shared by a district and ward needs the mapped relationship.
                 dual-districts (when (and old-ward? (nil? district-match))
                                  (into {}
                                        (keep (fn [part]
                                                (when-not (administrative-role part)
                                                  (when-let [m (match-token part dist-exact dist-ascii nil)]
                                                    [(:value m) m]))))
                                        rest-parts))
                 mapped-district (when (= 1 (count dual-districts))
                                   (let [[district m] (first dual-districts)]
                                     (when (contains? (get-in gaz [:wards-by-prov-dist [prov district]]) ward)
                                       m)))
                 district-match (or district-match mapped-district)
                 known-old-pair? (and old-ward? district-match)
                 explicit-wards (into #{}
                                      (comp (filter #(= :ward (administrative-role %)))
                                            (map #(administrative-identity % w2-exact w2-ascii)))
                                      rest-parts)
                 district-identities (into {}
                                           (comp (filter #(= :district (administrative-role %)))
                                                 (map (fn [part] [part (administrative-identity part dist-exact dist-ascii)])))
                                           rest-parts)
                 explicit-districts (set (vals district-identities))
                 unknown-districts (keep (fn [[part [match-type _]]]
                                           (when (= :unresolved match-type) part))
                                         district-identities)
                 foreign-district? (some #(district-elsewhere? gaz prov %) unknown-districts)
                 conflict (cond
                            (> (count explicit-wards) 1) :ambiguous-ward
                            (> (count explicit-districts) 1) :ambiguous-district
                            foreign-district? :district-province-conflict
                            ;; The mapping lists few districts; an unlisted tagged one abstains.
                            (seq unknown-districts) :unknown-district
                            (and (seq dual-districts) (nil? mapped-district)) :district-ward-conflict
                            (and (not old-ward?) district-match ward
                                 (seq explicit-districts)
                                 (get-in gaz [:new-ward-source-districts [prov ward]])
                                 (not (contains? (get-in gaz [:new-ward-source-districts [prov ward]])
                                                 (:value district-match)))) :district-ward-conflict)]
             (if conflict
               (assoc (finish-result gaz raw {:province prov :district nil :ward nil}
                                     0.0 :deterministic threshold conflict)
                      :route :fallback)
               ;; A known old ward and district must agree before a ward-only match can win.
               (if-let [w2-explicit (when (and (not known-old-pair?) last-tok (= :ward last-hint))
                                      (match-token last-tok w2-exact w2-ascii nil))]
                 (finish-result gaz raw {:province prov :district nil :ward (:value w2-explicit)}
                                (min (double p-conf) (double (:confidence w2-explicit)))
                                :deterministic threshold :post-merger-2level)
                 (if-let [dist-m (if known-old-pair?
                                   district-match
                                   (when last-tok (match-token last-tok dist-exact dist-ascii nil)))]
                   (let [dist (:value dist-m)
                         d-conf (double (:confidence dist-m))
                         w-cands (get-in gaz [:wards-by-prov-dist [prov dist]] #{})
                         w-exact (into {} (map (fn [w] [w w])) w-cands)
                         w-ascii (into {} (map (fn [w] [(norm-ascii w) w])) w-cands)
                         prev-tok (when (>= (count rest-parts) 2) (nth rest-parts (- (count rest-parts) 2)))
                         w-m (if known-old-pair?
                               (when (contains? w-cands (:value ward-match)) ward-match)
                               (when prev-tok (match-token prev-tok w-exact w-ascii nil)))]
                     (cond
                       w-m
                       (finish-result gaz raw {:province prov :district dist :ward (:value w-m)}
                                      (min (double p-conf) d-conf (double (:confidence w-m)))
                                      :deterministic threshold :pre-merger-3level)

                       (or known-old-pair?
                           (contains? (:mapped-old-wards gaz)
                                      [prov (:value (match-token prev-tok w2-exact w2-ascii nil))]))
                       (assoc (finish-result gaz raw {:province prov :district dist :ward nil}
                                            0.0 :deterministic threshold :district-ward-conflict)
                              :route :fallback)

                       :else
                       (finish-result gaz raw {:province prov :district dist :ward nil}
                                      (* 0.55 (min (double p-conf) d-conf))
                                      :deterministic threshold :old-ward-unmatched)))
                   (if-let [w2-m (when last-tok (match-token last-tok w2-exact w2-ascii nil))]
                     (finish-result gaz raw {:province prov :district nil :ward (:value w2-m)}
                                    (min (double p-conf) (double (:confidence w2-m)))
                                    :deterministic threshold :post-merger-2level)
                     (finish-result gaz raw {:province prov :district nil :ward nil}
                                    (* 0.40 (double p-conf))
                                    :deterministic threshold :ward-and-district-unmatched))))))))))))
