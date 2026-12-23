;; Preflight: verify runtime versions, working directory, and data files on disk.
;; Aliases:      -A:test:ext-http:ext-routing
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.00-preflight), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 2 seconds after the REPL is warm
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.00-preflight
  "Demo preflight scratchpad illustrating ADR 0001 (runtime) and ADR 0005 (data loading)."
  (:require [clojure.java.io :as io]
            [last-minute.coding-challenge-4.shell.data :as sdata]))

(comment
  ;; 1. RECALL: startup contract and why the working directory matters.
  ;; Rule: "The folder data/ holds an example data set." (../README.md:36)
  ;; Rule: capacity-hold loads data/ext/capacity-hold-policy.json on namespace load
  ;; (src/last_minute/coding_challenge_4/ext/capacity_hold.clj:30-34), so the REPL
  ;; must start inside last_minute/.
  {:working-dir "coding-challenge-4/last_minute"
   :aliases     "-A:test:ext-http:ext-routing"
   :expected    {:clojure "1.12.7" :java "25.0.2"}
   :glossary    {:alias "a deps.edn flag that adds extra libraries to the classpath"
                 :rules "the parsed map built from the 7 judge data files in ../data"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:working-dir "coding-challenge-4/last_minute", :aliases "-A:test:ext-http:ext-routing", :expected {:clojure "1.12.7", :java "25.0.2"}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: inspect runtime versions and raw files on disk with clojure.core.
  {:clojure  (clojure-version)
   :java     (System/getProperty "java.version")
   :dir-name (.getName (io/file (System/getProperty "user.dir")))
   :data-7   (count (.listFiles (io/file "../data")))
   :ext-data (count (.listFiles (io/file "data/ext")))
   :load-gz? (.exists (io/file "../load/orders-1m.jsonl.gz"))}
  ;; => (baseline a283444, committed in bf8b2bd) {:clojure "1.12.7", :java "25.0.2", :dir-name "last_minute", :data-7 7, :ext-data 8, :load-gz? true}

  ;; List the 7 judge data files and their byte sizes.
  ;; ->> (thread-last) = pipes each result as the last argument of the next call (collection pipelines).
  ;;   C#: chained LINQ methods (xs.Select(...).OrderBy(...).ToList()).  Go: nested calls or temp vars (no pipe operator).
  (->> (.listFiles (io/file "../data"))
       (map (fn [f] [(.getName f) (.length f)]))
       (sort-by first)
       vec)
  ;; => (baseline a283444, committed in bf8b2bd) [["capacity.json" 595] ["fees.json" 852] ["fuel-prices.json" 456] ["mapping.csv" 942] ["provinces.json" 1054] ["regions.json" 1583] ["roads.json" 1449]]

  ;; 3. PICK ONE ROW: load ../data once and verify the rule table counts.
  ;; same data, same REPL, now the production function
  ;; Why: confirms sdata/load-rules parses all 7 files cleanly from this working dir.
  ;; Prediction: 63 old provinces, 2 capacity boards, 3 fuel boards, merger 2025-07-01, roads 2025-09-01.
  (let [rules (sdata/load-rules "../data")]
    {:provinces       (count (:provinces rules))
     :capacity-boards (count (:boards (:capacity-index rules)))
     :fuel-boards     (count (:boards (:fuel-index rules)))
     :merger-date     (str (:merger-date rules))
     :roads-date      (str (:roads-date rules))})
  ;; => (baseline a283444, committed in bf8b2bd) {:provinces 63, :capacity-boards 2, :fuel-boards 3, :merger-date "2025-07-01", :roads-date "2025-09-01"}

  ;; 4. CHANGE ONE THING: check the local map-file search order used by routing_demo.clj:162-170.
  ;; Prediction: reports which of CC4_OSM_PBF, .map-cache/hanoi-center.osm.pbf, or national map exists.
  (let [env-pbf (System/getenv "CC4_OSM_PBF")]
    {:env-var-set?   (boolean (and env-pbf (.exists (io/file env-pbf))))
     :hanoi-center?  (.exists (io/file ".map-cache/hanoi-center.osm.pbf"))
     :vietnam-full?  (.exists (io/file ".map-cache/vietnam-261209.osm.pbf"))})
  ;; => (baseline a283444, committed in bf8b2bd) {:env-var-set? false, :hanoi-center? false, :vietnam-full? false}

  ;; 5. NOT SHOWN: starting a network port, importing OpenStreetMap graphs, or Python setup.
  )
