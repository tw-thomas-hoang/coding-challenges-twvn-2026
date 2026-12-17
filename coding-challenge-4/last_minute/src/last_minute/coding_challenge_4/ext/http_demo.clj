(ns last-minute.coding-challenge-4.ext.http-demo
  "Loopback HTTP race demo for the post-baseline capacity-hold extension.

  Races 16 concurrent virtual-thread shops against a fresh Jetty 12 server started
  via `ext.http-ring/start-server!`, prints client request windows and `/hub-state`
  snapshots, books the unique winning hold, and stops the server before returning."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [java.time Duration]
           [java.util.concurrent CountDownLatch Executors Future]))

(set! *warn-on-reflection* true)

(defn- demo-post [base path body]
  (-> (HttpRequest/newBuilder (URI/create (str base path)))
      (.timeout (Duration/ofSeconds 5))
      (.header "Content-Type" "application/json")
      (.POST (HttpRequest$BodyPublishers/ofString (json/write-value-as-string body)))
      (.build)))

(defn- race-shops! [send! base slot weight-g shop-count]
  (with-open [pool (Executors/newVirtualThreadPerTaskExecutor)]
    (let [start (CountDownLatch. 1)
          submit (fn [i]
                   (let [shop (str "shop-" i)
                         req (demo-post base "/holds" (assoc slot :account_id shop
                                                            :hold_id (str "demo-race-" i)
                                                            :weight_g weight-g))]
                     (.submit pool ^Callable
                              (fn []
                                (.await start)
                                (assoc (send! req) :account_id shop)))))
          tasks (try (mapv submit (range shop-count))
                     (finally (.countDown start)))]
      (mapv #(.get ^Future %) tasks))))

(defn- print-race! [shops winner]
  (let [first-start (apply min-key :start-ns shops)
        first-finish (apply min-key :end-ns shops)
        origin (:start-ns first-start)
        span (- (apply max (map :end-ns shops)) origin)
        column (fn [t] (quot (* 24 (- t origin)) span))
        overlap (- (:end-ns first-finish) (apply max (map :start-ns shops)))]
    (println "POST /holds | client request windows (microseconds from first start)")
    (doseq [[label {:keys [account_id status start-ns end-ns] :as shop}]
            [["First start" first-start] ["First finish" first-finish] ["Winner" winner]]
            :when shop]
      (let [left (column start-ns)
            width (max 1 (- (column end-ns) left))
            bar (str (.repeat " " (int left)) (.repeat "=" (int width)))]
        (println (format "  %-12s %-7s HTTP %d [%-24s] %6d .. %6d"
                         label account_id status bar
                         (quot (- start-ns origin) 1000) (quot (- end-ns origin) 1000)))))
    (println (if (pos? overlap)
               (format "All %d client requests overlapped for %.3f ms." (count shops) (/ overlap 1e6))
               "No interval covered all client requests.")
             "Not shown: server commit order.")
    (let [outcomes (for [{:keys [status body]} shops]
                     [status (or (:status body) (:error body))])]
      (doseq [[[code reason] n] (sort (frequencies outcomes))]
        (println (format "  %2d x HTTP %d %s" n code reason))))))

(defn- print-capacity! [phase {:keys [remaining_g active_held_g confirmed_g effective_capacity_g]}]
  (println (format "  %-14s %10d %10d %10d %10d" phase remaining_g active_held_g
                   confirmed_g effective_capacity_g)))

(defn run-demo!
  "Races 16 shops for the last motorbike slot on a fresh loopback Jetty server.
  Prints client timings and hub snapshots, then returns the HTTP evidence for REPL
  inspection. Only a unique winning hold is booked. Stops the server before returning."
  [data-dir]
  (let [rules (data/load-rules data-dir)
        board (first (:boards (:capacity-index rules)))
        [hub weight-g] (first (:motorbike-g board))
        day (str (:effective-from board))
        slot {:vehicle "motorbike" :hub hub :day day}
        shop-count 16
        mapper (json/object-mapper {:decode-key-fn true})
        srv (http/start-server! rules {:port 0})]
    (try
      (with-open [client (-> (HttpClient/newBuilder)
                            (.version HttpClient$Version/HTTP_1_1)
                            (.connectTimeout (Duration/ofSeconds 5))
                            (.build))]
        (let [base (str "http://127.0.0.1:" (:port srv))
              send! (fn [^HttpRequest req]
                      (let [start (System/nanoTime)
                            ^HttpResponse response (.send client req (HttpResponse$BodyHandlers/ofString))
                            end (System/nanoTime)]
                        {:start-ns start :end-ns end :status (.statusCode response)
                         :body (json/read-value (.body response) mapper)}))
              state-req (-> (HttpRequest/newBuilder
                             (URI/create (str base "/hub-state?vehicle=motorbike&hub="
                                              (java.net.URLEncoder/encode ^String hub "UTF-8")
                                              "&day=" day)))
                            (.timeout (Duration/ofSeconds 5))
                            (.build))
              snapshot! (fn []
                          (let [{:keys [status body]} (send! state-req)]
                            (when-not (= 200 status)
                              (throw (ex-info "GET /hub-state failed. Check the demo hub and day."
                                              {:slot slot :status status :body body})))
                            body))
              before (snapshot!)]
          (println (format "Jetty 12 | %s on %s | %d shops each request %d g by motorbike"
                           hub day shop-count weight-g))
          (let [shops (race-shops! send! base slot weight-g shop-count)
                held (snapshot!)
                winners (filterv #(= 201 (:status %)) shops)
                winner (when (= 1 (count winners)) (first winners))
                hold-id (get-in winner [:body :hold_id])
                book (when hold-id
                       (send! (demo-post base "/holds/book" (assoc slot :hold_id hold-id))))
                after (when book (snapshot!))]
            (print-race! shops winner)
            (if book
              (println (format "POST /holds/book | %s (%s) | HTTP %d %s"
                               (:account_id winner) hold-id (:status book)
                               (or (get-in book [:body :status]) (get-in book [:body :error]))))
              (println "Booking skipped: expected one winning hold ID. Check POST /holds."))
            (println "\nGET /hub-state (grams) |" (:durability before))
            (println (format "  %-14s %10s %10s %10s %10s"
                             "Phase" "Remaining" "Held" "Confirmed" "Capacity"))
            (print-capacity! "Before race" before)
            (print-capacity! "After holds" held)
            (when after (print-capacity! "After booking" after))
            {:shops shops :book book :before before :held held :after after})))
      (finally
        (http/stop-server! srv)))))

(defn -main
  "CLI entrypoint for the capacity-hold race demo. Runs `run-demo!` and calls `shutdown-agents`."
  [& [data-dir]]
  (run-demo! (or data-dir "../data"))
  (shutdown-agents))
