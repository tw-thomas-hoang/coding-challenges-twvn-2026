(ns build-http
  "Uberjar size probe for the HTTP stack comparison: same recipe as build/uber, plus aliases.
  clojure -T:build build-http/uber :aliases '[:ext-http-ring :ext-http-jetty]' :out '\"target/x.jar\"'"
  (:require [clojure.tools.build.api :as b]))

(defn uber [{:keys [aliases out]}]
  (let [basis (b/create-basis {:project "deps.edn" :aliases (vec aliases)})
        class-dir (str out ".classes")]
    (b/delete {:path class-dir})
    (b/copy-dir {:src-dirs (vec (:paths basis)) :target-dir class-dir})
    (b/compile-clj {:basis basis
                    :ns-compile ['last-minute.coding-challenge-4.shell.cli]
                    :class-dir class-dir})
    (b/uber {:class-dir class-dir :uber-file out :basis basis
             :main 'last-minute.coding-challenge-4.shell.cli})
    (println out (.length (java.io.File. ^String out)))))
