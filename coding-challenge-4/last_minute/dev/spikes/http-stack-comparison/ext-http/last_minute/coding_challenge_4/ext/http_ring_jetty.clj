(ns last-minute.coding-challenge-4.ext.http-ring-jetty
  "Runs the prototype Ring handler on ring-jetty-adapter (Jetty 12) with virtual threads."
  (:require [last-minute.coding-challenge-4.ext.http-ring :as http-ring]
            [ring.adapter.jetty :as jetty])
  (:import [org.eclipse.jetty.server Server ServerConnector]
           [org.eclipse.jetty.util.thread QueuedThreadPool]
           [org.eclipse.jetty.util VirtualThreads]))

(set! *warn-on-reflection* true)

(defn start-server!
  "Starts Jetty on 127.0.0.1:`port` (0 = ephemeral); returns {:server Server :port int}."
  [rules {:keys [port] :or {port 0} :as opts}]
  (let [pool (doto (QueuedThreadPool.)
               (.setVirtualThreadsExecutor (VirtualThreads/getDefaultVirtualThreadsExecutor)))
        ^Server server (jetty/run-jetty (http-ring/make-handler rules opts)
                                        {:host "127.0.0.1" :port port :join? false :thread-pool pool})]
    {:server server
     :port (.getLocalPort ^ServerConnector (first (.getConnectors server)))}))

(defn stop-server! [{:keys [^Server server]}]
  (.stop server))
