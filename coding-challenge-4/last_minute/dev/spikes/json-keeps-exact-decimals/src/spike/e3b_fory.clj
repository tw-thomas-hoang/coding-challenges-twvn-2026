(ns spike.e3b-fory
  (:require [clojure.java.io :as io]
            [spike.engine :as eng])
  (:import [java.io BufferedWriter ByteArrayOutputStream OutputStreamWriter]
           [java.nio.charset StandardCharsets]
           [java.security MessageDigest]
           [java.util HexFormat]
           [org.apache.fory.json ForyJson JsonObject]
           [spike.fory AddressDto OrderExactDto OrderObjDto QuoteDto RawScalar RawScalarCodec]))

(set! *warn-on-reflection* true)

(defn sha256-bytes ^String [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")]
    (.formatHex (HexFormat/of) (.digest md bs))))

(def ^ForyJson fory-default
  (-> (ForyJson/builder)
      (.writeNullFields true)
      (.build)))

(def ^ForyJson fory-exact
  (-> (ForyJson/builder)
      (.writeNullFields true)
      (.registerCodec RawScalar (RawScalarCodec.))
      (.build)))

(defn dto->order [^OrderExactDto o]
  (let [^AddressDto fr (.-from o)
        ^AddressDto to (.-to o)
        unwrap (fn [^RawScalar r] (when r (.-value r)))]
    {:order_id (.-order_id o)
     :created_at (.-created_at o)
     :weight_g (unwrap (.-weight_g o))
     :length_cm (unwrap (.-length_cm o))
     :width_cm (unwrap (.-width_cm o))
     :height_cm (unwrap (.-height_cm o))
     :from (when fr {:province (.-province fr) :district (.-district fr) :ward (.-ward fr)})
     :to (when to {:province (.-province to) :district (.-district to) :ward (.-ward to)})}))

(defn map->quote-dto ^QuoteDto [m]
  (let [q (QuoteDto.)]
    (set! (.-order_id q) (:order_id m))
    (set! (.-status q) (:status m))
    (set! (.-lane q) (:lane m))
    (set! (.-chargeable_g q) (when-let [v (:chargeable_g m)] (Long/valueOf (long v))))
    (set! (.-base q) (when-let [v (:base m)] (Long/valueOf (long v))))
    (set! (.-surcharge q) (when-let [v (:surcharge m)] (Long/valueOf (long v))))
    (set! (.-total q) (when-let [v (:total m)] (Long/valueOf (long v))))
    (set! (.-distance_km q) (when-let [v (:distance_km m)] (Long/valueOf (long v))))
    (set! (.-pickup_date q) (:pickup_date m))
    (set! (.-promised_date q) (:promised_date m))
    (set! (.-duplicate q) (boolean (:duplicate m)))
    (set! (.-reason q) (:reason m))
    q))

(defn step-1-and-2 []
  (println "=== STEP 1 & 2: BINDING & WHOLE-NUMBER CORRECTNESS MATRIX ===")
  (let [base-order (fn [extra]
                     (str "{\"order_id\":\"t1\",\"created_at\":\"2025-06-30\","
                          "\"from\":{\"ward\":\"Bến Nghé\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"},"
                          "\"to\":{\"ward\":\"Bến Thành\",\"district\":\"Quận 1\",\"province\":\"Hồ Chí Minh\"}"
                          (when (seq extra) (str "," extra)) "}"))
        cases [["1500" "\"weight_g\":1500" 1500]
               ["1500.0" "\"weight_g\":1500.0" 1500]
               ["1.5" "\"weight_g\":1.5" nil]
               ["\"1500\"" "\"weight_g\":\"1500\"" nil]
               ["true" "\"weight_g\":true" nil]
               ["null" "\"weight_g\":null" nil]
               ["missing-key" "" nil]
               ["1500.0000000000000001" "\"weight_g\":1500.0000000000000001" nil]
               ["partial-dims (1)" "\"weight_g\":1000,\"length_cm\":10" :bad-dims]
               ["null-dim-as-missing" "\"weight_g\":1000,\"length_cm\":null,\"width_cm\":null,\"height_cm\":null" :ok-no-dims]
               ["partial-with-null" "\"weight_g\":1000,\"length_cm\":10,\"width_cm\":null" :bad-dims]]
        rules (eng/load-rules "../../../../data")]

    (println "\n-- Binding A: OrderObjDto (Object fields, default ForyJson) --")
    (doseq [[label extra exp] cases]
      (let [raw (base-order extra)
            ^OrderObjDto o (.fromJson fory-default raw OrderObjDto)
            w (.-weight_g o)
            parsed (eng/parse-pos-whole w)
            cls (if (some? w) (.getSimpleName (class w)) "nil")]
        (printf "  %-22s exp=%-11s raw-class=%-10s parse-pos-whole=%s\n" label (pr-str exp) cls (pr-str parsed))))

    (println "\n-- Binding B: JsonObject (untyped LinkedHashMap, default ForyJson) --")
    (doseq [[label extra exp] cases]
      (let [raw (base-order extra)
            ^JsonObject m (.fromJson fory-default raw JsonObject)
            w (.get m "weight_g")
            parsed (eng/parse-pos-whole w)
            cls (if (some? w) (.getSimpleName (class w)) "nil")]
        (printf "  %-22s exp=%-11s raw-class=%-10s parse-pos-whole=%s\n" label (pr-str exp) cls (pr-str parsed))))

    (println "\n-- Binding C: OrderExactDto + RawScalarCodec (custom BigDecimal codec) --")
    (let [failures (atom 0)]
      (doseq [[label extra exp] cases]
        (let [raw (base-order extra)
              ^OrderExactDto o (.fromJson fory-exact raw OrderExactDto)
              ord (dto->order o)
              [q] (eng/run-pure-orders rules [ord])
              ok? (cond
                    (= exp :bad-dims) (= "BAD_DIMENSIONS" (:reason q))
                    (= exp :ok-no-dims) (and (= "quoted" (:status q)) (= 1000 (:chargeable_g q)))
                    (nil? exp) (= "BAD_WEIGHT" (:reason q))
                    :else (and (= "quoted" (:status q)) (= exp (:chargeable_g q))))]
          (when-not ok? (swap! failures inc))
          (printf "  %-22s exp=%-11s status=%-8s reason=%-14s cg=%-5s ok=%s\n"
                  label (pr-str exp) (:status q) (pr-str (:reason q)) (pr-str (:chargeable_g q)) ok?)))
      (println "Binding C failures:" @failures)
      (zero? @failures))))

(defn step-3-bench [slice-path data-dir]
  (println "\n=== STEP 3: 100K FULL-ENGINE BENCHMARK (FORY-EXACT VS JSONISTA, 5 ALTERNATING RUNS) ===")
  (let [rules (eng/load-rules data-dir)
        lines (with-open [r (io/reader slice-path :encoding "UTF-8")]
                (vec (line-seq r)))
        ;; Note: check canonical output equality! Jsonista emits Clojure map order while QuoteDto emits Java field order.
        ;; We check BOTH raw byte SHA AND parsed-JSON equality AND field-ordered JSONista vs Fory!
        fory-read (fn [^String line]
                    (dto->order (.fromJson fory-exact line OrderExactDto)))
        fory-write (fn [m]
                     (.toJson fory-exact (map->quote-dto m) QuoteDto))
        ;; Align jsonista key order to QuoteDto field order (using array-map with exact 12 keys in QuoteDto order) for byte-identical check!
        quote-field-order [:order_id :status :lane :chargeable_g :base :surcharge :total
                           :distance_km :pickup_date :promised_date :duplicate :reason]
        jsonista-write-ordered (fn [m]
                                 (eng/jsonista-write
                                  (apply array-map (mapcat (fn [k] [k (get m k)]) quote-field-order))))
        run-once (fn [read-fn write-fn]
                   (let [baos (ByteArrayOutputStream. (* 100000 180))
                         t0 (System/nanoTime)]
                     (with-open [wtr (BufferedWriter. (OutputStreamWriter. baos StandardCharsets/UTF_8) 65536)]
                       (let [state (eng/make-fast-state)
                             ^java.util.HashMap seen (:seen state)]
                         (doseq [^String line lines]
                           (let [order (read-fn line)
                                 oid (:order_id order)
                                 ^String out (or (.get seen oid)
                                                 (eng/dispatch-fast! rules state (eng/prepare-order rules order) write-fn))]
                             (.write wtr out)
                             (.newLine wtr)))
                         (.flush wtr)))
                     (let [ms (/ (- (System/nanoTime) t0) 1e6)
                           bs (.toByteArray baos)]
                       {:ms ms :sha (sha256-bytes bs) :sample (String. bs 0 (min 240 (alength bs)) StandardCharsets/UTF_8)})))
        ;; Warmup 2 runs each (lets Janino codegen + JIT settle)
        _ (dotimes [_ 2]
            (run-once eng/jsonista-read jsonista-write-ordered)
            (run-once fory-read fory-write))
        trials (for [i (range 5)]
                 (let [j (run-once eng/jsonista-read jsonista-write-ordered)
                       f (run-once fory-read fory-write)]
                   (when (= i 0)
                     (println "  sample jsonista:" (first (clojure.string/split-lines (:sample j))))
                     (println "  sample fory    :" (first (clojure.string/split-lines (:sample f)))))
                   (assert (= (:sha j) (:sha f))
                           (str "BYTE-IDENTICAL MISMATCH! j=" (:sha j) " f=" (:sha f)))
                   (printf "  trial %d: jsonista=%.1f ms | fory-exact=%.1f ms  [BYTE-IDENTICAL SHA=%s]\n"
                           (inc i) (:ms j) (:ms f) (subs (:sha j) 0 12))
                   (flush)
                   {:j (:ms j) :f (:ms f)}))
        js (sort (map :j trials))
        fs (sort (map :f trials))]
    (printf "  JSONISTA (ordered) 100k: median=%.1f ms  range=[%.1f, %.1f] ms\n" (nth js 2) (first js) (last js))
    (printf "  FORY-EXACT         100k: median=%.1f ms  range=[%.1f, %.1f] ms\n" (nth fs 2) (first fs) (last fs))
    ;; Also compare against unordered jsonista (from E3) so we know whether array-map ordering cost anything
    (let [ju (for [_ (range 5)] (:ms (run-once eng/jsonista-read eng/jsonista-write)))
          jus (sort ju)]
      (printf "  JSONISTA (default) 100k: median=%.1f ms  range=[%.1f, %.1f] ms\n" (nth jus 2) (first jus) (last jus)))))

(defn -main [& _]
  (if (step-1-and-2)
    (step-3-bench (str (System/getenv "TMPDIR") "/cc4-spikes/orders-100k.jsonl")
                  "../../../../load/data")
    (do
      (println "STOPPING AT STEP 2 FAILURE.")
      (System/exit 1))))
