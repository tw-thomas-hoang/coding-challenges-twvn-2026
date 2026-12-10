(ns delivery.shell.stream
  "Decodes exact JSON values with jsonista. Each stream loop parses its decoded
   orders once before dispatch; read-json-line itself returns raw wire values."
  (:require [clojure.string :as str]
            [delivery.core.dispatch :as dispatch]
            [delivery.core.normalize :as norm]
            [jsonista.core :as jsonista])
  (:import [java.io BufferedReader BufferedWriter]))

(set! *warn-on-reflection* true)

(def ^:private read-mapper
  (jsonista/object-mapper {:decode-key-fn true :bigdecimals true}))

(def ^:private write-mapper
  (jsonista/object-mapper {:encode-key-fn name}))

(defn read-json-line ^Object [^String line]
  (jsonista/read-value line read-mapper))

(defn write-json-line ^String [m]
  (jsonista/write-value-as-string m write-mapper))

(defn process-stream-fast!
  "Streams orders one line at a time from rdr and writes quotes to wtr (trace off)."
  [rules ^BufferedReader rdr ^BufferedWriter wtr]
  (let [state (dispatch/make-stream-state)]
    (loop [n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur n)
          (let [order (norm/parse-order (read-json-line line))
                ^String out-line (dispatch/dispatch-stream-fast! rules state order write-json-line)]
            (.write wtr out-line)
            (.newLine wtr)
            (recur (inc n))))
        (do
          (.flush wtr)
          n)))))

(defn process-stream-traced!
  "Opt-in traced stream: writes byte-identical quotes to wtr and one trace JSON line
   per order to trace-wtr."
  [rules ^BufferedReader rdr ^BufferedWriter wtr ^BufferedWriter trace-wtr]
  (let [state (dispatch/make-stream-state)]
    (loop [phys-line (long 1)
           n (long 0)]
      (if-let [^String line (.readLine rdr)]
        (if (str/blank? line)
          (recur (inc phys-line) n)
          (let [order (norm/parse-order (read-json-line line))
                [out-line tr] (dispatch/dispatch-stream-traced! rules state phys-line order write-json-line)
                ^String out-s out-line
                ^String tr-s (write-json-line tr)]
            (.write wtr out-s)
            (.newLine wtr)
            (.write trace-wtr tr-s)
            (.newLine trace-wtr)
            (recur (inc phys-line) (inc n))))
        (do
          (.flush wtr)
          (.flush trace-wtr)
          n)))))
