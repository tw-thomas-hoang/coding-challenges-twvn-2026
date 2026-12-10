(ns delivery.date-library-test
  "Focused tests for the date-library integration in delivery.core.temporal:
   explicit LocalDate parsing, LocalDate arithmetic, LocalDate[] board lookup,
   LocalDate rule predicates, and the clj-kondo gate that forbids zero-argument
   (system-clock) date-library constructors in delivery.core.* while explicit
   parsing stays legal."
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.java.io :as io]
            [clojure.java.shell :as shell]
            [delivery.core.temporal :as temporal])
  (:import [java.time LocalDate]))

(deftest parse-date-parses-explicit-iso-input-test
  (testing "parse-date turns an explicit ISO date string into a LocalDate"
    (let [d (temporal/parse-date "2025-06-30")]
      (is (instance? LocalDate d))
      (is (= (LocalDate/of 2025 6 30) d)))
    (is (= (LocalDate/of 2024 2 29) (temporal/parse-date "2024-02-29")))))

(deftest plus-days-explicit-arithmetic-test
  (testing "plus-days returns a LocalDate (not a string) and rolls over month and year edges"
    (let [d (temporal/parse-date "2025-06-30")]
      (is (= (LocalDate/of 2025 7 2) (temporal/plus-days d 2)))
      (is (= d (temporal/plus-days d 0)))
      (is (instance? LocalDate (temporal/plus-days d 2))))
    (is (= (LocalDate/of 2026 1 1)
           (temporal/plus-days (temporal/parse-date "2025-12-31") 1)))
    (is (= (LocalDate/of 2026 3 1)                    ; 2026 is not a leap year
           (temporal/plus-days (temporal/parse-date "2026-02-28") 1)))))

(deftest board-on-or-before-local-date-index-test
  (testing "the index keeps a LocalDate[] and finds the latest board on or before the day"
    (let [index (temporal/make-board-index
                 [{:effective_from (temporal/parse-date "2025-07-01") :board 2}
                  {:effective_from (temporal/parse-date "2025-01-01") :board 1}
                  {:effective_from (temporal/parse-date "2025-09-01") :board 3}])]
      (is (nil? (temporal/board-on-or-before index (temporal/parse-date "2024-12-31"))))
      (is (= 1 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-01-01")))))
      (is (= 1 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-06-30")))))
      (is (= 2 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-07-01")))))
      (is (= 2 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-08-31")))))
      (is (= 3 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-09-01")))))
      (is (= 3 (:board (temporal/board-on-or-before index (temporal/parse-date "2025-12-31"))))))))

(deftest pre-merger-and-post-roads-accept-local-date-test
  (let [rules {:merger-date (temporal/parse-date "2025-07-01")
               :roads {:effective_from (temporal/parse-date "2025-09-01")}}]
    (testing "pre-merger? is strictly before the merger date"
      (is (true? (temporal/pre-merger? rules (temporal/parse-date "2025-06-30"))))
      (is (not (temporal/pre-merger? rules (temporal/parse-date "2025-07-01")))))
    (testing "post-roads? starts on the roads effective date, not after it"
      (is (not (temporal/post-roads? rules (temporal/parse-date "2025-08-31"))))
      (is (true? (temporal/post-roads? rules (temporal/parse-date "2025-09-01")))))))

;;;; purity gate: zero-argument date-library constructors fail, explicit parsing passes

(defn- delete-recursively [^java.io.File f]
  (when (.isDirectory f)
    (doseq [child (.listFiles f)]
      (delete-recursively child)))
  (.delete f))

(defn- lint-with-team-config
  "Copies the team's .clj-kondo config and hooks into dir and lints dir/src,
   returning {:exit code :output combined stdout+stderr}. check.sh puts the
   pinned clj-kondo on PATH, so the binary is found there."
  [dir]
  (let [dest (io/file dir ".clj-kondo")]
    (io/make-parents (io/file dest "hooks" "purity.clj"))
    (io/copy (io/file ".clj-kondo" "config.edn") (io/file dest "config.edn"))
    (io/copy (io/file ".clj-kondo" "hooks" "purity.clj") (io/file dest "hooks" "purity.clj"))
    (let [{:keys [exit out err]} (shell/sh "clj-kondo" "--lint" "src" :dir dir)]
      {:exit exit :output (str out err)})))

(deftest no-clock-hook-forbids-zero-argument-date-library-calls-test
  (let [dir (io/file (System/getProperty "java.io.tmpdir")
                     (str "date-library-hook-" (gensym)))
        explicit-src (io/file dir "src" "delivery" "core" "explicit.clj")
        mutant-src (io/file dir "src" "delivery" "core" "mutant.clj")]
    (try
      (io/make-parents explicit-src)
      (spit explicit-src
            (str "(ns delivery.core.explicit\n"
                 "  (:require [java-time.api :as jt]))\n\n"
                 "(defn parsed [s] (jt/local-date s))\n"
                 "(defn built [y m d] (jt/local-date y m d))\n"
                 "(defn promised [s n] (jt/plus (jt/local-date s) (jt/days n)))\n"))
      (testing "explicit parsing and explicit arithmetic stay legal in core"
        (let [good (lint-with-team-config dir)]
          (is (zero? (:exit good))
              (str "explicit date-library calls must lint clean, got: " (:output good)))
          (is (not (str/includes? (:output good) "system clock")))))
      (spit mutant-src
            (str "(ns delivery.core.mutant\n"
                 "  (:import [java.time LocalDate])\n"
                 "  (:require [java-time.api :as jt]))\n\n"
                 "(defn clock-date [] (jt/local-date))\n"
                 "(defn static-now [] (LocalDate/now))\n"
                 "(defn zero-zone [] (java-time.api/zone-id))\n"
                 "(defn zero-instant [] (jt/instant))\n"
                 "(defn new-clock [] (java-time.api/system-clock \"UTC\"))\n"))
      (testing "zero-argument constructors and system-clock reads fail the check"
        (let [bad (lint-with-team-config dir)]
          (is (= 3 (:exit bad)) (str "expected clj-kondo errors, got: " (:output bad)))
          (is (= 5 (count (re-seq #"must not read the system clock" (:output bad)))))
          (doseq [sym ["jt/local-date" "LocalDate/now" "zone-id" "instant" "system-clock"]]
            (is (str/includes? (:output bad) sym)
                (str "missing finding for " sym " in: " (:output bad))))))
      (finally
        (delete-recursively dir)))))
