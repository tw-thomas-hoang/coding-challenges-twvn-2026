(require '[clojure.java.io :as io]
         '[clojure.string :as str]
         '[delivery.shell.data :as data]
         '[delivery.shell.stream :as stream]
         '[delivery.core.dispatch :as dispatch]
         '[delivery.core.normalize :as norm]
         '[proto.plain-edn :as pe])
(import '[java.io BufferedReader InputStreamReader]
        '[java.util.zip GZIPInputStream]
        '[java.security MessageDigest])

(def data-dir (or (System/getenv "CC4_LOAD_DATA") "../load/data"))
(def orders-gz (or (System/getenv "CC4_ORDERS_GZ") "../load/orders-1m.jsonl.gz"))
(def rules (data/load-rules data-dir))

(defn bytes->hex [^bytes bs]
  (let [sb (StringBuilder. (* 2 (alength bs)))]
    (dotimes [i (alength bs)]
      (.append sb (format "%02x" (bit-and 0xff (aget bs i)))))
    (.toString sb)))

(defn run-1m [label hook-fn]
  (let [md (MessageDigest/getInstance "SHA-256")
        nl (.getBytes "\n" "UTF-8")
        state (dispatch/make-stream-state)
        t0 (System/nanoTime)
        cnt (with-open [rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (io/input-stream orders-gz)) "UTF-8") 65536)]
              (loop [n (long 0)]
                (if-let [^String line (.readLine rdr)]
                  (if (str/blank? line)
                    (recur n)
                    (let [order (norm/parse-order (stream/read-json-line line))
                          _ (hook-fn order)
                          ^String out-line (dispatch/dispatch-stream-fast! rules state order stream/write-json-line)]
                      (.update md (.getBytes out-line "UTF-8"))
                      (.update md nl)
                      (recur (inc n))))
                  n)))
        ms (/ (- (System/nanoTime) t0) 1e6)
        sha (bytes->hex (.digest md))]
    (println (format "%-36s | n=%d | %.1f ms | sha256=%s" label cnt ms sha))))

(def pl-disabled (assoc pe/price-lock-table :enabled? false))
(def co-disabled (assoc pe/pickup-cutoff-table :enabled? false))
(def cal-disabled (assoc pe/capacity-calendar-table :enabled? false))

(run-1m "capacity-hold (holds disabled)" (fn [_] nil))
(run-1m "price-lock-window (disabled)" (fn [_] (pe/eval-price-lock pl-disabled {})))
(run-1m "pickup-cutoff+calendar (disabled)" (fn [_] (pe/eval-pickup-cutoff co-disabled {}) (pe/eval-capacity-calendar cal-disabled {:base-cap-g 0})))
(run-1m "late-board (no late revisions)" (fn [_] nil))
