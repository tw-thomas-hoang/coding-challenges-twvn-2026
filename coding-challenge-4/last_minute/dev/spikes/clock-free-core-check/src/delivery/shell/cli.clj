(ns delivery.shell.cli
  (:require [clojure.java.io :as io]))

(defn read-first [path]
  (with-open [r (io/reader path)]
    (println (.readLine r))))
