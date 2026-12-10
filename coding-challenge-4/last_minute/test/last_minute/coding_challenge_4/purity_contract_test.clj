(ns last-minute.coding-challenge-4.purity-contract-test
  "Verifies that the clj-kondo purity hook rejects system-clock calls in core namespaces
  while allowing explicit date parsing."
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(defn- delete-tree! [^java.io.File f]
  (when (.isDirectory f)
    (doseq [c (.listFiles f)]
      (delete-tree! c)))
  (.delete f))

(defn- lint-snippet [code]
  (let [tmp-dir (.toFile (Files/createTempDirectory "cc4-purity-test-" (make-array FileAttribute 0)))
        target (io/file tmp-dir "last_minute" "coding_challenge_4" "core" "sample.clj")]
    (try
      (.mkdirs (.getParentFile target))
      (spit target code)
      (sh/sh "clj-kondo" "--cache" "false" "--config-dir" ".clj-kondo" "--lint" (.getAbsolutePath target))
      (finally
        (delete-tree! tmp-dir)))))

(deftest core-purity-hook-forbids-system-clock-and-allows-explicit-date-parsing
  (testing "calling LocalDate/now in a core namespace fails lint with the impure-clock rule"
    (let [res (lint-snippet "(ns last-minute.coding-challenge-4.core.sample
  (:import [java.time LocalDate]))
(defn today [] (LocalDate/now))")]
      (is (not (zero? (:exit res))) "expected clj-kondo to reject LocalDate/now")
      (is (str/includes? (str (:out res) (:err res)) "must not read the system clock"))))

  (testing "parsing an explicit ISO date string in a core namespace passes lint cleanly"
    (let [res (lint-snippet "(ns last-minute.coding-challenge-4.core.sample
  (:import [java.time LocalDate]))
(defn parse-day [s] (LocalDate/parse s))")]
      (is (zero? (:exit res)) (str "expected clean lint, got: " (:out res) (:err res))))))
