(ns hooks.purity
  (:require [clj-kondo.hooks-api :as api]))

(defn forbid-clock [{:keys [node]}]
  (let [[op] (:children node)
        sym (api/sexpr op)]
    (api/reg-finding!
     (assoc (meta op)
            :message (str "Core namespaces must not read the system clock (" sym "); use order :created_at.")
            :type :delivery/impure-clock)))
  {:node node})

(defn forbid-date-lib-clock
  "Finds zero-argument calls to date-library constructors: clojure.java-time
   reads the system clock exactly in its no-argument arities. Calls with
   explicit input (a parsed string or y/m/d fields) stay legal."
  [{:keys [node]}]
  (let [[op & args] (:children node)]
    (when (empty? args)
      (api/reg-finding!
       (assoc (meta op)
              :message (str "Core namespaces must not read the system clock (" (api/sexpr op) "); pass an explicit date or parse order :created_at.")
              :type :delivery/impure-clock))))
  {:node node})
