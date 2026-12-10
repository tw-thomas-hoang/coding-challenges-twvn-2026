(ns hooks.purity
  (:require [clj-kondo.hooks-api :as api]))

(defn forbid-clock [{:keys [node]}]
  (let [[op] (:children node)
        s (api/sexpr op)]
    (api/reg-finding!
     (assoc (meta op)
            :message (str "Core namespaces must not read the system clock (" s "); use order :created_at.")
            :type :delivery/impure-clock)))
  {:node node})
