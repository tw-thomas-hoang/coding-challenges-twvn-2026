(ns build
  (:require [clojure.tools.build.api :as b]))

(def class-dir "target/classes")
(def uber-file "target/delivery-engine.jar")

(def basis
  (delay
    (let [m2 (System/getenv "DELIVERY_M2")]
      (b/create-basis (cond-> {:project "deps.edn"}
                        m2 (assoc :extra {:mvn/local-repo m2}))))))

(defn clean [_]
  (b/delete {:path "target"}))

(defn uber [_]
  (clean nil)
  (b/copy-dir {:src-dirs ["src"] :target-dir class-dir})
  (b/compile-clj {:basis @basis
                  :ns-compile '[delivery.shell.cli]
                  :class-dir class-dir
                  :compiler-options {:direct-linking true}})
  (b/uber {:class-dir class-dir
           :uber-file uber-file
           :basis @basis
           :main 'delivery.shell.cli}))
