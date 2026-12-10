(ns last-minute.coding-challenge-4.ext.http-ring-httpkit
  "Runs the prototype Ring handler on http-kit with a virtual-thread worker pool."
  (:require [last-minute.coding-challenge-4.ext.http-ring :as http-ring]
            [org.httpkit.server :as hk])
  (:import [java.util.concurrent Executors]))

(set! *warn-on-reflection* true)

(defn start-server!
  "Starts http-kit on 127.0.0.1:`port` (0 = ephemeral); returns {:server HttpServer :port int}."
  [rules {:keys [port] :or {port 0} :as opts}]
  (let [server (hk/run-server (http-ring/make-handler rules opts)
                              {:ip "127.0.0.1" :port port :legacy-return-value? false
                               :worker-pool (Executors/newVirtualThreadPerTaskExecutor)})]
    {:server server :port (hk/server-port server)}))

(defn stop-server! [{:keys [server]}]
  @(hk/server-stop! server))
