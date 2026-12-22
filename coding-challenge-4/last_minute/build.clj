(ns build
  "Builds the standalone uberjar for the coding challenge 4 quote engine."
  (:require [clojure.java.io :as io]
            [clojure.tools.build.api :as b])
  (:import [java.nio.channels FileChannel]
           [java.nio.file Files OpenOption StandardCopyOption StandardOpenOption]
           [java.nio.file.attribute FileAttribute]))

(def ^:private uber-file "target/last-minute-engine.jar")

(defn clean [_]
  (b/delete {:path "target"}))

(defn- stale? []
  (let [jar (io/file uber-file)]
    (or (not (.isFile jar))
        (some #(> (.lastModified ^java.io.File %) (.lastModified jar))
              (concat [(io/file "deps.edn") (io/file "build.clj")]
                      (filter #(.isFile ^java.io.File %) (file-seq (io/file "src"))))))))

(defn uber [{:keys [if-stale]}]
  (.mkdirs (io/file "target"))
  (with-open [channel (FileChannel/open (.toPath (io/file "target/.build.lock"))
                                       (into-array OpenOption [StandardOpenOption/CREATE
                                                               StandardOpenOption/WRITE]))
              lock (.lock channel)]
    (when (or (not if-stale) (stale?))
      (let [work (Files/createTempDirectory (.toPath (io/file "target")) ".build-"
                                             (make-array FileAttribute 0))
            class-dir (str (.resolve work "classes"))
            pending (.resolve work "engine.jar")
            basis (b/create-basis {:project "deps.edn"})]
        (try
          (b/copy-dir {:src-dirs ["src"] :target-dir class-dir})
          (b/compile-clj {:basis basis
                         :ns-compile ['last-minute.coding-challenge-4.shell.cli]
                         :class-dir class-dir})
          (b/uber {:class-dir class-dir
                   :uber-file (str pending)
                   :basis basis
                   :main 'last-minute.coding-challenge-4.shell.cli})
          (Files/move pending (.toPath (io/file uber-file))
                      (into-array java.nio.file.CopyOption [StandardCopyOption/ATOMIC_MOVE
                                                            StandardCopyOption/REPLACE_EXISTING]))
          (finally
            (b/delete {:path (str work)})))))))
