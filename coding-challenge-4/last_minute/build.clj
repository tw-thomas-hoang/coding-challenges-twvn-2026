(ns build
  "Builds the standalone uberjar for the coding challenge 4 quote engine."
  (:require [clojure.tools.build.api :as b]))

(def ^:private class-dir "target/classes")
(def ^:private uber-file "target/last-minute-engine.jar")

(defn clean [_]
  (b/delete {:path "target"}))

(defn uber [_]
  (let [basis (b/create-basis {:project "deps.edn"})]
    (clean nil)
    (b/copy-dir {:src-dirs ["src"]
                 :target-dir class-dir})
    (b/compile-clj {:basis basis
                    :ns-compile ['last-minute.coding-challenge-4.shell.cli]
                    :class-dir class-dir})
    (b/uber {:class-dir class-dir
             :uber-file uber-file
             :basis basis
             :main 'last-minute.coding-challenge-4.shell.cli})))
