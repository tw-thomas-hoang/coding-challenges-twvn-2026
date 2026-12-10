(ns build
  (:require [clojure.tools.build.api :as b]))

(def class-dir "target/classes")
(def uber-file "target/engine-e10.jar")
(def basis
  (delay
    (let [m2 (System/getenv "SPIKE_M2")]
      (b/create-basis (cond-> {:project "deps.edn"}
                        m2 (assoc :extra {:mvn/local-repo m2}))))))

(defn uber [_]
  (b/delete {:path "target"})
  (b/copy-dir {:src-dirs ["src"] :target-dir class-dir})
  (b/compile-clj {:basis @basis
                  :ns-compile '[spike.engine-e10]
                  :class-dir class-dir
                  :compiler-options {:direct-linking true}})
  (b/uber {:class-dir class-dir
           :uber-file uber-file
           :basis @basis
           :main 'spike.engine-e10}))
