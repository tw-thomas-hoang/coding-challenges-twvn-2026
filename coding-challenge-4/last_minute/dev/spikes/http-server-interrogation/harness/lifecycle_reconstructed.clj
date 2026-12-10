;; Reconstructed from the historical report, not an original harness or run log.
;; Run against archived 46cb165 deps: clojure -M <this-file> <scenario> [../data]
(require '[jsonista.core :as json]
         '[last-minute.coding-challenge-4.ext.http-server :as http]
         '[last-minute.coding-challenge-4.ext.capacity-hold :as hold]
         '[last-minute.coding-challenge-4.shell.data :as data])
(import '[java.net URI Socket]
        '[java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
        '[java.time Duration]
        '[java.util.concurrent TimeUnit])

(def client (HttpClient/newHttpClient))
(def common {:vehicle "motorbike" :hub "Quảng Nam" :day "2025-06-30" :now_epoch_s 1751241600})
(def state-path "/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-30&now_epoch_s=1751241602")
(defn req [port path body]
  (let [builder (-> (HttpRequest/newBuilder (URI/create (str "http://127.0.0.1:" port path)))
                    (.timeout (Duration/ofSeconds 4)))]
    (if body
      (-> builder (.header "Content-Type" "application/json")
          (.POST (HttpRequest$BodyPublishers/ofString (json/write-value-as-string body))) .build)
      (-> builder .GET .build))))
(defn send! [port path body]
  (let [response (.send client (req port path body) (HttpResponse$BodyHandlers/ofString))]
    (println path (.statusCode response) (.body response))))
(defn state-snapshot [server]
  (into {} (map (fn [[key value]] [key @value]) (:hub-atoms server))))

(defn stop-inflight [rules]
  (let [server (http/start-server! rules {:port 0})
        entered (promise) completed (promise) original hold/apply-command]
    (try
      (with-redefs [hold/apply-command
                    (fn [& args]
                      (deliver entered true)
                      (Thread/sleep 1500)
                      (try (apply original args) (finally (deliver completed true))))]
        (let [pending (.sendAsync client (req (:port server) "/holds"
                                             (merge common {:hold_id "inflight-1" :account_id "shop"
                                                            :weight_g 20000}))
                                  (HttpResponse$BodyHandlers/ofString))]
          (when-not (= true (deref entered 4000 :not-entered))
            (throw (ex-info "Handler did not reach injected delay" {})))
          (let [start (System/nanoTime)]
            (http/stop-server! server)
            (println "stop-server! milliseconds" (/ (- (System/nanoTime) start) 1e6)))
          (try
            (let [response (.get pending 4 TimeUnit/SECONDS)]
              (println "client response" (.statusCode response) (.body response)))
            (catch Exception error (println "client error" (str error))))
          (println "domain call finished after stop?" (deref completed 4000 :not-completed))
          ;; The swap! publishes after apply-command returns.
          (loop [remaining 200]
            (when (and (pos? remaining)
                       (not-any? #(not= (hold/empty-hub-state) %)
                                 (vals (state-snapshot server))))
              (Thread/sleep 10)
              (recur (dec remaining))))
          (println "state after stop" (state-snapshot server))))
      (finally (http/stop-server! server)))))

(defn stop-body [rules]
  (let [server (http/start-server! rules {:port 0})]
    (try
      (with-open [socket (Socket. "127.0.0.1" (int (:port server)))]
        (.setSoTimeout socket 2000)
        (doto (.getOutputStream socket)
          (.write (.getBytes "POST /holds HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 100\r\n\r\n{" "UTF-8"))
          (.flush))
        (let [start (System/nanoTime)]
          (http/stop-server! server)
          (println "stop-server! milliseconds" (/ (- (System/nanoTime) start) 1e6)))
        (try (println "first response byte (-1 is EOF)" (.read (.getInputStream socket)))
             (catch Exception error (println "client error" (str error)))))
      (finally (http/stop-server! server)))))

(defn restart [rules]
  (let [first-server (http/start-server! rules {:port 0})
        port (:port first-server)
        old (merge common {:hold_id "restart-A" :account_id "shop-A" :weight_g 20000})
        fresh (assoc old :hold_id "restart-B" :account_id "shop-B")]
    (try
      (println "first lifetime")
      (send! port "/holds" old)
      (send! port "/holds/book" old)
      (send! port state-path nil)
      (send! port "/holds" fresh)
      (finally (http/stop-server! first-server)))
    (let [second-server (http/start-server! rules {:port port})]
      (try
        (println "second lifetime on same port")
        (send! port state-path nil)
        (send! port "/holds/book" old)
        (send! port "/holds/release" old)
        (send! port "/holds" fresh)
        (send! port "/holds/book" fresh)
        (send! port state-path nil)
        (finally (http/stop-server! second-server))))))

(defn occupied [rules]
  (let [server (http/start-server! rules {:port 0})]
    (try
      (try
        (let [unexpected (http/start-server! rules {:port (:port server)})]
          (http/stop-server! unexpected)
          (println "second start unexpectedly succeeded"))
        (catch java.net.BindException error (println "second start" (str error))))
      (send! (:port server) state-path nil)
      (finally (http/stop-server! server)))))

(let [[scenario data-dir] *command-line-args*
      rules (data/load-rules (or data-dir "../data"))]
  (case scenario
    "stop-inflight" (stop-inflight rules)
    "stop-body" (stop-body rules)
    "restart" (restart rules)
    "occupied" (occupied rules)
    (throw (ex-info "Choose stop-inflight, stop-body, restart, or occupied" {:scenario scenario}))))
(shutdown-agents)
(System/exit 0)
