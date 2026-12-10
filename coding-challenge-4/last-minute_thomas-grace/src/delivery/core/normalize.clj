(ns delivery.core.normalize
  "Single normalization and strict whole-number parsing boundary for addresses and
   measurements. parse-order is the one place a decoded raw JSON order map becomes
   the parsed order structure every core entry point requires."
  (:require [clojure.string :as str]
            [delivery.core.domain :as domain]
            [delivery.core.temporal :as temporal]
            [malli.core :as m])
  (:import [java.math BigDecimal]
           [java.text Normalizer Normalizer$Form]
           [java.util Locale]))

(set! *warn-on-reflection* true)

(def ^:private prefix-pattern
  (re-pattern
   (Normalizer/normalize
    "^(?:thành phố|thị trấn|thị xã|phường|huyện|quận|tỉnh|tp|tx|tt|xã|q|h|p|x)(?:\\.\\s*|\\s+)"
    Normalizer$Form/NFC)))

(defn normalize-name
  "Normalizes any province, district, ward, region, or depot name using the 4-step rule:
   1. Unicode NFC
   2. Trim and collapse consecutive spaces to one space
   3. Lower-case with Locale/ROOT
   4. Drop one leading Vietnamese administrative prefix followed by a dot, space, or both."
  ^String [^String s]
  (when (some? s)
    (let [nfc (Normalizer/normalize s Normalizer$Form/NFC)
          trimmed (-> nfc str/trim (str/replace #" +" " "))
          lower (.toLowerCase ^String trimmed Locale/ROOT)]
      (str/replace-first lower prefix-pattern ""))))

(defn parse-pos-whole
  "Returns a positive long if x is a JSON whole number > 0 (e.g. 1500 or 1500.0).
   Returns nil for strings, booleans, nil, zero, negatives, and non-integer decimals
   such as 1.5 or 1500.0000000000000001 (which BigDecimal preserves without rounding)."
  [x]
  (cond
    (instance? Long x)
    (let [v (long x)] (when (pos? v) v))

    (instance? Integer x)
    (let [v (long x)] (when (pos? v) v))

    (instance? BigDecimal x)
    (let [^BigDecimal bd x]
      (when (and (pos? (.signum bd))
                 (<= (.scale (.stripTrailingZeros bd)) 0))
        (try (.longValueExact bd) (catch ArithmeticException _ nil))))

    (instance? clojure.lang.BigInt x)
    (when (pos? x)
      (try (long x) (catch IllegalArgumentException _ nil)))

    (instance? Double x)
    (let [d (double x)]
      (when (and (Double/isFinite d) (> d 0.0) (== d (Math/floor d)))
        (long d)))

    :else nil))

(defn- parse-address
  "Normalizes address names and retains the raw district for missing-field checks
   and rejection trace details."
  [addr]
  (let [raw-district (:district addr)]
    {:province (normalize-name (:province addr))
     :district (normalize-name raw-district)
     :district-raw raw-district
     :ward (normalize-name (:ward addr))}))

(defn parse-order
  "Parses one decoded JSON order. Invalid weight/dimensions remain failure values
   so pricing can select the first rejection in contract order. Retains raw input
   for trace details and changed-payload duplicate detection."
  [raw]
  (let [w (parse-pos-whole (:weight_g raw))
        rl (:length_cm raw)
        rw (:width_cm raw)
        rh (:height_cm raw)
        any-dim? (or (some? rl) (some? rw) (some? rh))
        pl (when any-dim? (parse-pos-whole rl))
        pw (when any-dim? (parse-pos-whole rw))
        ph (when any-dim? (parse-pos-whole rh))]
    {:order-id (:order_id raw)
     :created-at (temporal/parse-date (:created_at raw))
     :from (parse-address (:from raw))
     :to (parse-address (:to raw))
     :weight (when (some? w) (domain/weight-grams w))
     :dims (when any-dim?
             (if (and (some? pl) (some? pw) (some? ph))
               {:length pl :width pw :height ph}
               :dims/invalid))
     :raw raw}))

(m/=> normalize-name [:=> [:cat [:maybe :string]] [:maybe :string]])
(m/=> parse-pos-whole [:=> [:cat :any] [:maybe pos-int?]])
(m/=> parse-order
  [:=> [:cat [:map [:order_id :string] [:created_at :string] [:from :map] [:to :map]]]
   domain/parsed-order-schema])
