(ns last-minute.coding-challenge-4.core.normalize
  "Name normalization (AC-01) and exact whole-number JSON intake (AC-04)."
  (:require [clojure.string :as str]
            [last-minute.coding-challenge-4.core.domain :as domain]
            [malli.core :as m])
  (:import [java.math BigDecimal BigInteger]
           [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util Locale]
           [java.util.regex Pattern]
           [last_minute.coding_challenge_4.core.domain WeightGrams]))

(set! *warn-on-reflection* true)

(def ^:private ^Pattern name-spaces-re #"[\p{javaWhitespace}\p{Zs}]+")

;; Longest prefixes first so "thành phố" / "thị trấn" / "thị xã" match before abbreviations.
;; After space collapse, consume an optional dot even when preceded by a space.
(def ^:private ^Pattern leading-prefix-re
  (Pattern/compile
   "^(?:thành phố|thị trấn|thị xã|phường|huyện|tỉnh|quận|tp|tx|tt|xã|q|h|p|x)(?: ?\\. ?| )"))

;; Intake shape schemas only; administrative membership and rejection precedence live in core.pricing.
(def AddressSchema
  [:map
   [:province [:maybe :string]]
   [:district [:maybe :string]]
   [:ward [:maybe :string]]])

(defn- positive-integer? [v]
  (and (integer? v) (pos? v)))

;; Valid intake may exceed the bounded domain record. Pricing rejects the marker only
;; after earlier checks; accepted capacity boards hold signed-long grams.
(def WeightIntakeSchema
  [:maybe [:or domain/WeightGramsSchema [:= :weight/above-long-range]]])

(def DimensionsSchema
  [:or
   [:= :dims/absent]
   [:= :dims/invalid]
   [:map
    [:length-cm [:fn positive-integer?]]
    [:width-cm [:fn positive-integer?]]
    [:height-cm [:fn positive-integer?]]]])

(def ParsedOrderSchema
  [:map
   [:order-id :string]
   [:created-at [:fn {:error/message "expected LocalDate"} #(instance? LocalDate %)]]
   [:from AddressSchema]
   [:to AddressSchema]
   [:weight WeightIntakeSchema]
   [:dimensions DimensionsSchema]])

(defn- valid-dimensions-value? [v]
  (or (= :dims/absent v)
      (= :dims/invalid v)
      (and (map? v)
           (positive-integer? (:length-cm v))
           (positive-integer? (:width-cm v))
           (positive-integer? (:height-cm v)))))

(defn blank-name?
  "Returns true when name `s` is nil, empty, or contains only name separators (the same
  Java whitespace and Unicode space separators that `normalize-name` collapses). Checks
  `s` as given, before any prefix removal."
  [^String s]
  (or (nil? s) (.isEmpty s) (.matches (.matcher name-spaces-re s))))

(defn normalize-name
  "Normalizes an administrative name in the brief's four steps:
  Unicode NFC, trim and collapse Java whitespace and Unicode space separators,
  lowercase, and strip at most one leading prefix.

  Hot path (2-6 calls per order across 1,000,000 orders): uses Normalizer/isNormalized to
  skip allocation on already-NFC input, Locale/ROOT for locale-independent lowercasing, and
  a precompiled Pattern matcher for prefix stripping; uses clojure.string for trim/collapse."
  ^String [^String s]
  {:post [(or (nil? %) (string? %))]}
  (when (some? s)
    (let [nfc (if (Normalizer/isNormalized s Normalizer$Form/NFC)
                s
                (Normalizer/normalize s Normalizer$Form/NFC))
          collapsed (-> nfc (str/replace name-spaces-re " ") str/trim)
          lowered (.toLowerCase ^String collapsed Locale/ROOT)
          matcher (.matcher leading-prefix-re lowered)]
      (if (.find matcher)
        (str/trim (.substring lowered (.end matcher)))
        lowered))))

(m/=> normalize-name [:=> [:cat [:maybe :string]] [:maybe :string]])

(defn parse-pos-whole
  "Returns a positive Long (1..Long/MAX_VALUE) if v is a JSON whole number > 0
  (including exact .0 decimals), otherwise nil. Values above Long/MAX_VALUE return nil
  (signed 64-bit long domain). Never returns zero, a negative number, or a non-integer."
  [v]
  {:post [(or (nil? %) (and (int? %) (pos? (long %))))]}
  (cond
    (instance? Long v)
    (let [n (long v)] (when (> n 0) n))

    (instance? Integer v)
    (let [n (long v)] (when (> n 0) n))

    (instance? BigDecimal v)
    (let [^BigDecimal bd v
          stripped (.stripTrailingZeros bd)]
      (when (<= (.scale stripped) 0)
        (try
          (let [n (.longValueExact stripped)]
            (when (> n 0) n))
          (catch ArithmeticException _ nil))))

    (instance? BigInteger v)
    (try
      (let [n (.longValueExact ^BigInteger v)]
        (when (> n 0) n))
      (catch ArithmeticException _ nil))

    (instance? clojure.lang.BigInt v)
    (try
      (let [n (.longValueExact (.toBigInteger ^clojure.lang.BigInt v))]
        (when (> n 0) n))
      (catch ArithmeticException _ nil))

    :else nil))

(m/=> parse-pos-whole [:=> [:cat :any] [:maybe [:int {:min 1}]]])

(def ^:private oversized-measurement
  (inc (*' domain/volume-divisor Long/MAX_VALUE)))

(def ^:private measurement-digit-limit (count (str oversized-measurement)))

(defn- decimal-shift
  [exponent fraction-length digit-count]
  ;; Beyond this bound only the sign of the exponent can affect validity or size.
  (let [bound (+ digit-count measurement-digit-limit)
        parsed (when exponent
                 (or (parse-long exponent)
                     (if (str/starts-with? exponent "-") (- bound) bound)))]
    (- (min bound (max (- bound) (or parsed 0))) fraction-length)))

(defn whole-measurement-token
  "Returns the exact positive integer that JSON number text `token` denotes, capped at
  the useful measurement bound, or nil when `token` is zero, negative, fractional or not
  a JSON number. The bound is the smallest dimension that forces volumetric grams above
  Long/MAX_VALUE, so any larger value returns the bound itself. `token` must be non-nil."
  [^String token]
  (when-not (.startsWith token "-")
    (if-let [n (parse-long token)]
      (when (pos? n) n)
      (let [[_ whole fraction exponent] (re-matches #"([0-9]+)(?:\.([0-9]+))?(?:[eE]([+-]?[0-9]+))?" token)
            ^String digits (str/replace-first (str whole fraction) #"^0+" "")]
        (when-not (.isEmpty digits)
          (let [length (.length digits)
                shift (decimal-shift exponent (count fraction) (+ (count whole) (count fraction)))
                integer-length (+ length shift)]
            (when (and (pos? integer-length)
                       (or (not (neg? shift))
                           (loop [i (dec length)]
                             (cond
                               (< i integer-length) true
                               (= (.charAt digits i) \0) (recur (dec i))
                               :else false))))
              (if (> integer-length measurement-digit-limit)
                oversized-measurement
                (let [exact (if (neg? shift)
                              (.substring digits 0 integer-length)
                              (str digits (apply str (repeat shift "0"))))]
                  (or (parse-long exact)
                      (min oversized-measurement (biginteger exact))))))))))))

(defn- parse-measurement
  "Returns a positive whole measurement up to the useful bound, or nil."
  [v]
  (cond
    (int? v) (when (pos? v) (long v))
    (integer? v) (when (pos? v) (min v oversized-measurement))
    (instance? BigDecimal v) (whole-measurement-token (.toString ^BigDecimal v))
    :else nil))

(defn parse-address
  "Raw 3-field projection for structured addresses (extension seam for upstream address-nlp).
  Does not normalize or validate names; normalization and mapping run later in core.pricing.
  Always returns a 3-key map with :province, :district, and :ward (never nil)."
  [raw-addr]
  {:post [(map? %) (contains? % :province) (contains? % :district) (contains? % :ward)]}
  {:province (:province raw-addr)
   :district (:district raw-addr)
   :ward (:ward raw-addr)})

(m/=> parse-address [:=> [:cat [:maybe :map]] AddressSchema])

(defn parse-dimensions
  "Parses optional parcel dimensions into a closed union:
  :dims/absent (all three omitted/nil), :dims/invalid (partial or non-positive/fractional),
   or a map of positive integers (:length-cm, :width-cm, :height-cm).
   Each dimension is exact up to the smallest value that forces an oversized volume."
  [raw]
  {:post [(valid-dimensions-value? %)]}
  (let [l (:length_cm raw)
        w (:width_cm raw)
        h (:height_cm raw)]
    (if (and (nil? l) (nil? w) (nil? h))
      :dims/absent
      (let [pl (parse-measurement l)
            pw (parse-measurement w)
            ph (parse-measurement h)]
        (if (and pl pw ph)
          {:length-cm pl :width-cm pw :height-cm ph}
          :dims/invalid)))))

(m/=> parse-dimensions [:=> [:cat :map] DimensionsSchema])

(defn parse-order
  "Returns a parsed intake map for `raw` matching ParsedOrderSchema.
  Requires string :order_id and parseable ISO :created_at (malformed dates throw; invalid
  IDs fail :post while *assert* is enabled). Invalid weight becomes nil; valid weight above
  signed long becomes :weight/above-long-range. Dimensions follow DimensionsSchema.
  Intake states defer business rejection to the ordered pricing checks."
  [raw]
  {:post [(map? %)
          (string? (:order-id %))
          (instance? LocalDate (:created-at %))
          (or (nil? (:weight %))
              (= :weight/above-long-range (:weight %))
              (instance? WeightGrams (:weight %)))
          (valid-dimensions-value? (:dimensions %))]}
  (let [w (parse-measurement (:weight_g raw))]
    {:order-id (:order_id raw)
     :created-at (LocalDate/parse ^String (:created_at raw))
     :from (parse-address (:from raw))
     :to (parse-address (:to raw))
     :weight (when w
               (if (<= w Long/MAX_VALUE)
                 (domain/weight-grams (long w))
                 :weight/above-long-range))
     :dimensions (parse-dimensions raw)}))

(m/=> parse-order [:=> [:cat :map] ParsedOrderSchema])
