(ns last-minute.coding-challenge-4.shell.stream
  "Streams JSONL orders from a BufferedReader and writes quotes in brief section 2.7
  key order with per-line flushing (ADR 0006)."
  (:require [clojure.string :as str]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.core.dispatch :as dispatch]
            [last-minute.coding-challenge-4.core.normalize :as norm])
  (:import [java.io BufferedReader BufferedWriter]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private write-mapper
  (jsonista/object-mapper {:encode-key-fn name}))

(defn read-json-line
  "Returns decoded JSON value from `line` with keyword keys and BigDecimal decimals.
  Throws on malformed JSON; does not validate order shape."
  ^Object [^String line]
  (jsonista/read-value line read-mapper))

(defn write-quote-json
  "Returns a JSON string for `quote-map` with the 12 wire keys in brief section 2.7 order.
  Writes missing keys as null, ignores extra keys, and does not append a newline."
  ^String [quote-map]
  (jsonista/write-value-as-string (dispatch/wire-map->ordered-java-map quote-map) write-mapper))

(defn write-trace-json
  "Returns a JSON string for `trace-map` without imposing quote key order or appending a newline."
  ^String [trace-map]
  (jsonista/write-value-as-string trace-map write-mapper))

(defn process-stream-fast!
  "Reads JSONL orders from `rdr` using `rules`, writes and flushes each quote to `wtr`,
  and returns the count of non-blank lines processed. Skips blank lines, creates one
  dispatch state, propagates parse/dispatch/I/O errors, and does not close `rdr` or `wtr`."
  ^long [rules ^BufferedReader rdr ^BufferedWriter wtr]
  (let [state (dispatch/make-stream-state rules)]
    (loop [n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur n)
          (let [order (norm/parse-order (read-json-line line))
                q (dispatch/dispatch-order! rules state order)
                ^String out-s (write-quote-json q)]
            (.write wtr out-s)
            (.newLine wtr)
            (.flush wtr)
            (recur (inc n))))
        (do
          (.flush wtr)
          n)))))

(defn process-stream-traced!
  "Reads JSONL orders from `rdr` using `rules`, writes quotes to `wtr` and traces to
  `trace-wtr`, and returns the count of non-blank lines processed. Skips blank lines and
  flushes each quote before writing its trace (a trace I/O error can occur after the quote
  is visible). Propagates errors and does not close the supplied streams."
  ^long [rules ^BufferedReader rdr ^BufferedWriter wtr ^BufferedWriter trace-wtr]
  (let [state (dispatch/make-stream-state rules)]
    (loop [n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur n)
          (let [order (norm/parse-order (read-json-line line))
                [q tr] (dispatch/dispatch-order-with-trace! rules state order)
                ^String out-s (write-quote-json q)
                ^String tr-s (write-trace-json tr)]
            (.write wtr out-s)
            (.newLine wtr)
            (.flush wtr)
            (.write trace-wtr tr-s)
            (.newLine trace-wtr)
            (.flush trace-wtr)
            (recur (inc n))))
        (do
          (.flush wtr)
          (.flush trace-wtr)
          n)))))
