(ns threeway.common
  (:require [clojure.data.csv :as csv]
            [clojure.java.io :as io]
            [clojure.string :as str]
            [jsonista.core :as jsonista])
  (:import [java.math BigDecimal]
           [java.security MessageDigest]
           [java.text Normalizer Normalizer$Form]
           [java.time LocalDate]
           [java.util Arrays Comparator HashMap HexFormat Locale PriorityQueue]))

(set! *warn-on-reflection* true)

(def ^:private prefix-pattern
  (re-pattern
   (Normalizer/normalize
    "^(?:thành phố|thị trấn|thị xã|phường|huyện|quận|tỉnh|tp|tx|tt|xã|q|h|p|x)(?:\\.\\s*|\\s+)"
    Normalizer$Form/NFC)))

(defn normalize-name ^String [^String s]
  (when (some? s)
    (let [nfc (Normalizer/normalize s Normalizer$Form/NFC)
          trimmed (-> nfc str/trim (str/replace #" +" " "))
          lower (.toLowerCase ^String trimmed Locale/ROOT)]
      (str/replace-first lower prefix-pattern ""))))

(defn parse-pos-whole [x]
  (cond
    (instance? Long x) (let [v (long x)] (when (pos? v) v))
    (instance? Integer x) (let [v (long x)] (when (pos? v) v))
    (instance? BigDecimal x)
    (let [^BigDecimal bd x]
      (when (and (pos? (.signum bd)) (<= (.scale (.stripTrailingZeros bd)) 0))
        (try (.longValueExact bd) (catch ArithmeticException _ nil))))
    (instance? clojure.lang.BigInt x)
    (when (pos? x) (try (long x) (catch IllegalArgumentException _ nil)))
    (instance? Double x)
    (let [d (double x)] (when (and (Double/isFinite d) (> d 0.0) (== d (Math/floor d))) (long d)))
    :else nil))

(defn parse-date ^LocalDate [^String s]
  (LocalDate/parse s))

(defn make-board-index [boards]
  (let [sorted (vec (sort-by :effective_from boards))
        dates (into-array LocalDate (map :effective_from sorted))]
    {:dates dates :boards sorted}))

(defn board-on-or-before [{:keys [^"[Ljava.time.LocalDate;" dates boards]} ^LocalDate day]
  (let [idx (Arrays/binarySearch dates day)]
    (if (>= idx 0)
      (nth boards idx)
      (let [prev (dec (- (- idx) 1))]
        (when (>= prev 0) (nth boards prev))))))

(defn- dijkstra [adj ^String src ^String dst]
  (let [dist (HashMap.)
        pq (PriorityQueue. 16 (reify Comparator
                                (compare [_ a b]
                                  (Long/compare (long (nth a 0)) (long (nth b 0))))))]
    (.put dist src (long 0))
    (.add pq [(long 0) src])
    (loop []
      (if (.isEmpty pq)
        nil
        (let [cur (.poll pq)
              d (long (nth cur 0))
              u ^String (nth cur 1)]
          (cond
            (= u dst) d
            (> d (long (.getOrDefault dist u Long/MAX_VALUE))) (recur)
            :else
            (do
              (doseq [[v w] (get adj u)]
                (let [nd (+ d (long w))]
                  (when (< nd (long (.getOrDefault dist v Long/MAX_VALUE)))
                    (.put dist v nd)
                    (.add pq [nd v]))))
              (recur))))))))

(defn build-road-graph [roads-raw]
  (let [adj (reduce (fn [g {:keys [from to km]}]
                      (let [nf (normalize-name from) nt (normalize-name to) w (long km)]
                        (-> g (update nf (fnil conj []) [nt w]) (update nt (fnil conj []) [nf w]))))
                    {} (:roads roads-raw))
        nodes (vec (sort (keys adj)))
        pairs (HashMap.)]
    (doseq [a nodes b nodes]
      (let [d (if (= a b) (long 0) (dijkstra adj a b))]
        (when d (.put pairs [a b] d))))
    {:effective_from (parse-date (:effective_from roads-raw))
     :motorbike_max_km (long (:motorbike_max_km roads-raw))
     :extra_day_km (long (:extra_day_km roads-raw))
     :nodes (set nodes)
     :pairs pairs}))

(defn shortest-route-km [{:keys [^HashMap pairs]} ^String a ^String b]
  (if (= a b) (long 0) (.get pairs [a b])))

(def read-mapper (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))
(def write-mapper (jsonista/object-mapper {:encode-key-fn name}))
(defn read-json-line ^Object [^String line] (jsonista/read-value line read-mapper))
(defn write-json-line ^String [m] (jsonista/write-value-as-string m write-mapper))

(defn sha256-bytes ^String [^bytes bs]
  (.formatHex (HexFormat/of) (.digest (MessageDigest/getInstance "SHA-256") bs)))

(defn load-raw-rules [^String data-dir]
  (let [kw-r #(jsonista/read-value (io/file (str data-dir "/" %)) read-mapper)
        str-m (jsonista/object-mapper {:decode-key-fn false :bigdecimals true})
        str-r #(jsonista/read-value (io/file (str data-dir "/" %)) str-m)
        fees-raw (kw-r "fees.json")
        provs-raw (str-r "provinces.json")
        regions-raw (str-r "regions.json")
        fuel-raw (kw-r "fuel-prices.json")
        cap-raw (str-r "capacity.json")
        roads-raw (kw-r "roads.json")
        rows (with-open [r (io/reader (str data-dir "/mapping.csv") :encoding "UTF-8")]
               (vec (rest (doall (csv/read-csv r)))))
        merger-date (parse-date (nth (first rows) 5))
        old->new (HashMap.)
        new->info (HashMap.)
        old-prov->new-prov (HashMap.)
        _ (doseq [[op od ow np nw _] rows]
            (let [nop (normalize-name op) nod (normalize-name od) now (normalize-name ow)
                  nnp (normalize-name np) nnw (normalize-name nw)
                  info {:province nnp :ward nnw :depot nop}]
              (.put old->new [nop nod now] info)
              (.put new->info [nnp nnw] info)
              (.put old-prov->new-prov nop nnp)))
        provinces (set (map normalize-name provs-raw))
        regions (into {} (map (fn [[p reg]] [(normalize-name p) (normalize-name reg)]) regions-raw))
        fuel-boards (make-board-index
                     (mapv (fn [b] {:effective_from (parse-date (:effective_from b))
                                    :petrol (long (:petrol b))
                                    :diesel (long (:diesel b))}) fuel-raw))
        cap-boards (make-board-index
                    (mapv (fn [b]
                            {:effective_from (parse-date (get b "effective_from"))
                             :motorbike (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                                      (get b "motorbike_kg_per_day")))
                             :truck (into {} (map (fn [[k v]] [(normalize-name k) (* (long v) 1000)])
                                                  (get b "truck_kg_per_day")))})
                          cap-raw))
        roads (build-road-graph roads-raw)
        lanes (into {} (map (fn [[k v]]
                              [(name k) {:first_block (long (:first_block v))
                                         :per_extra_block (long (:per_extra_block v))
                                         :vehicle (:vehicle v)
                                         :transit_days (long (:transit_days v))}])
                            (:lanes fees-raw)))
        fuel-cfg (into {} (map (fn [[k v]]
                                 [(name k) {:type (keyword (:type v))
                                            :ref (long (:reference_price v))}])
                               (:fuel fees-raw)))]
    {:fees {:first_block_g (long (:first_block_g fees-raw))
            :extra_block_g (long (:extra_block_g fees-raw))
            :lanes lanes
            :fuel fuel-cfg
            :surcharge_percent_per_step (long (:surcharge_percent_per_step fees-raw))
            :cap_percent (long (:cap_percent fees-raw))}
     :provinces provinces :regions regions
     :fuel-boards fuel-boards :cap-boards cap-boards
     :merger-date merger-date
     :old->new old->new :new->info new->info :old-prov->new-prov old-prov->new-prov
     :roads roads}))
