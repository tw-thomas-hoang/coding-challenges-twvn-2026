(ns spike.input-test
  (:require [clojure.java.io :as io]
            [clojure.test :refer [deftest is run-tests]]
            [spike.e1-e2-e3 :as spike])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.util.zip GZIPOutputStream]))

(defn check-order-reader [read-lines]
  (let [root (.toFile (Files/createTempDirectory "board-input-" (make-array FileAttribute 0)))
        plain (io/file root "order's slice.jsonl")
        zipped (io/file root "order's slice.jsonl.gz")
        expected ["{\"order_id\":\"first\"}" "{\"order_id\":\"đơn-hàng\"}" "{\"order_id\":\"first\"}"]
        payload (str (clojure.string/join "\n" expected) "\n")]
    (try
      (spit plain payload :encoding "UTF-8")
      (with-open [out (GZIPOutputStream. (io/output-stream zipped))]
        (.write out (.getBytes payload java.nio.charset.StandardCharsets/UTF_8)))
      (is (= expected (read-lines (.getPath plain))))
      (is (= expected (read-lines (.getPath zipped))))
      (finally
        (io/delete-file plain true)
        (io/delete-file zipped true)
        (io/delete-file root true)))))

(deftest explicit-order-slices-preserve-order-unicode-and-duplicates
  (check-order-reader spike/read-order-lines))

(deftest cold-default-is-bounded-to-first-100000-orders
  (is (= 100000 (count (spike/read-order-lines nil)))))

(defn -main [& _]
  (let [{:keys [fail error]} (run-tests 'spike.input-test)]
    (shutdown-agents)
    (System/exit (if (zero? (+ fail error)) 0 1))))
