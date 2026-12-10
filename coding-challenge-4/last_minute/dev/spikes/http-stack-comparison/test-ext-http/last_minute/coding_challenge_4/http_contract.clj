(ns last-minute.coding-challenge-4.http-contract
  "One HTTP contract suite for every capacity-hold adapter. Each case hits a live server over
  loopback and checks status, JSON content type and JSON error shape {\"error\": <code>}.
  Usage: clojure -M:ext-http-ring:ext-http-jetty:ext-http-httpkit:ext-http-contract \\
           -m last-minute.coding-challenge-4.http-contract [jdk|jetty|httpkit ...]"
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net URI]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [java.time Duration]
           [java.util.concurrent CountDownLatch Executors Future]))

(set! *warn-on-reflection* true)

(def adapters
  "Adapter key -> namespace exposing start-server! [rules opts] and stop-server! [handle]."
  {"jdk" 'last-minute.coding-challenge-4.ext.http-server
   "jetty" 'last-minute.coding-challenge-4.ext.http-ring-jetty
   "httpkit" 'last-minute.coding-challenge-4.ext.http-ring-httpkit})

(defn start! [adapter rules port]
  ((requiring-resolve (symbol (name (adapters adapter)) "start-server!")) rules {:port port}))

(defn stop! [adapter handle]
  ((requiring-resolve (symbol (name (adapters adapter)) "stop-server!")) handle))

(def ^:private mapper (json/object-mapper {:decode-key-fn true}))

(defn client ^HttpClient []
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds 5))
      (.build)))

(defn request
  "Sends `method` `path` with raw string `body` (nil = no body); returns
  {:status :content-type :raw :body} or {:exception msg}. Never throws."
  [^HttpClient c base-url method path body]
  (try
    (let [req (-> (HttpRequest/newBuilder (URI/create (str base-url path)))
                  (.timeout (Duration/ofSeconds 10))
                  (.header "Content-Type" "application/json")
                  (.method method (if body
                                    (HttpRequest$BodyPublishers/ofString body)
                                    (HttpRequest$BodyPublishers/noBody)))
                  (.build))
          ^HttpResponse resp (.send c req (HttpResponse$BodyHandlers/ofString))
          raw (str (.body resp))]
      {:status (.statusCode resp)
       :content-type (.orElse (.firstValue (.headers resp) "Content-Type") "")
       :raw raw
       :body (try (json/read-value raw mapper) (catch Exception _ ::not-json))})
    (catch Exception e
      {:exception (str (.getSimpleName (class e)) ": " (.getMessage e))})))

(defn- post [c base path m] (request c base "POST" path (json/write-value-as-string m)))

(defn- json-error?
  "True when `r` has `status`, a JSON content type and body {:error `code`}; `mention` (optional)
  must appear in the raw body."
  [r status code & [mention]]
  (and (= status (:status r))
       (str/starts-with? (str (:content-type r)) "application/json")
       (map? (:body r))
       (= code (:error (:body r)))
       (or (nil? mention) (str/includes? (:raw r) mention))))

(def ^:private t0 1751241600)

(defn- hold [id day & {:as more}]
  (merge {:hold_id id :account_id "acct-c" :vehicle "motorbike" :hub "Hồ Chí Minh"
          :day day :weight_g 1000 :now_epoch_s t0}
         more))

(defn- hub-state-path [hub day now]
  (str "/hub-state?vehicle=motorbike&hub=" (java.net.URLEncoder/encode ^String hub "UTF-8")
       "&day=" day "&now_epoch_s=" now))

(defn- last-room-race
  "64 shops race for the whole remaining room of one hub-day: exactly one 201, the rest 409,
  remaining_g 0 and active_held_g equal to the room before the race."
  [c base]
  (let [n 64
        path (hub-state-path "Bình Dương" "2025-06-30" t0)
        room (:remaining_g (:body (request c base "GET" path nil)))
        latch (CountDownLatch. 1)
        pool (Executors/newVirtualThreadPerTaskExecutor)
        futs (mapv (fn [i]
                     (.submit pool ^Callable
                              (fn []
                                (.await latch)
                                (post c base "/holds"
                                      {:hold_id (str "race-" i) :account_id (str "shop-" i)
                                       :vehicle "motorbike" :hub "Bình Dương" :day "2025-06-30"
                                       :weight_g room :now_epoch_s t0}))))
                   (range n))
        _ (.countDown latch)
        results (mapv #(.get ^Future %) futs)
        after (:body (request c base "GET" path nil))
        freq (frequencies (map #(or (:status %) :exception) results))]
    (.shutdown pool)
    {:pass? (and (pos-int? room) (= {201 1 409 (dec n)} freq)
                 (= 0 (:remaining_g after)) (= room (:active_held_g after)))
     :got {:room room :statuses freq :after (select-keys after [:active_held_g :remaining_g])}}))

(defn cases
  "Ordered [case-name check-fn] pairs; each check-fn takes client and base URL and returns
  {:pass? bool :got response-summary}."
  []
  (let [chk (fn [r ok?] {:pass? (boolean ok?) :got (select-keys r [:status :raw :exception])})]
    [["405 GET /holds"
      (fn [c b] (let [r (request c b "GET" "/holds" nil)] (chk r (json-error? r 405 "method_not_allowed"))))]
     ["405 POST /hub-state"
      (fn [c b] (let [r (request c b "POST" (hub-state-path "Hồ Chí Minh" "2025-07-01" t0) "{}")]
                  (chk r (json-error? r 405 "method_not_allowed"))))]
     ["400 malformed JSON POST /holds"
      (fn [c b] (let [r (request c b "POST" "/holds" "{\"hold_id\": ")] (chk r (json-error? r 400 "malformed_json"))))]
     ["400 missing now_epoch_s POST /holds"
      (fn [c b] (let [r (post c b "/holds" (dissoc (hold "miss-now" "2025-07-02") :now_epoch_s))]
                  (chk r (json-error? r 400 "invalid_request" "now_epoch_s"))))]
     ["400 missing day POST /holds/book"
      (fn [c b] (let [r (post c b "/holds/book" (dissoc (hold "miss-day" "2025-07-02") :day))]
                  (chk r (json-error? r 400 "invalid_request" "day"))))]
     ["400 missing now_epoch_s GET /hub-state"
      (fn [c b] (let [r (request c b "GET" "/hub-state?vehicle=motorbike&hub=x&day=2025-07-02" nil)]
                  (chk r (json-error? r 400 "invalid_request" "now_epoch_s"))))]
     ["413 2 MiB body POST /holds"
      (fn [c b] (let [r (post c b "/holds" (hold "big" "2025-07-03" :pad (apply str (repeat (* 2 1024 1024) "x"))))]
                  (chk r (json-error? r 413 "payload_too_large"))))]
     ["404 GET /nope"
      (fn [c b] (let [r (request c b "GET" "/nope" nil)] (chk r (json-error? r 404 "not_found"))))]
     ["404 POST /holds/unknown (valid body)"
      (fn [c b] (let [r (post c b "/holds/unknown" (hold "unk" "2025-07-04"))] (chk r (json-error? r 404 "not_found"))))]
     ["201 hold"
      (fn [c b] (let [r (post c b "/holds" (hold "h1" "2025-07-05"))]
                  (chk r (and (= 201 (:status r)) (= {:status "held" :hold_id "h1" :expires_at (+ t0 900)} (:body r))))))]
     ["200 book"
      (fn [c b] (post c b "/holds" (hold "h2" "2025-07-05"))
        (let [r (post c b "/holds/book" (hold "h2" "2025-07-05" :now_epoch_s (+ t0 1)))]
          (chk r (and (= 200 (:status r)) (= {:status "booked" :hold_id "h2"} (:body r))))))]
     ["200 release"
      (fn [c b] (post c b "/holds" (hold "h3" "2025-07-05"))
        (let [r (post c b "/holds/release" (hold "h3" "2025-07-05" :now_epoch_s (+ t0 1)))]
          (chk r (and (= 200 (:status r)) (= {:status "released" :hold_id "h3"} (:body r))))))]
     ["200 hub-state arithmetic"
      (fn [c b] (let [r (request c b "GET" (hub-state-path "Hồ Chí Minh" "2025-07-05" (+ t0 2)) nil)
                      {:keys [effective_capacity_g confirmed_g active_held_g remaining_g]} (:body r)]
                  (chk r (and (= 200 (:status r)) (= 1000 confirmed_g) (= 1000 active_held_g)
                              (= remaining_g (- effective_capacity_g 2000))))))]
     ["200 quote-preview"
      (fn [c b] (let [r (post c b "/quote-preview"
                              {:order_id "prev-1" :created_at "2025-06-30" :weight_g 1500
                               :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                               :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}})]
                  (chk r (and (= 200 (:status r)) (= "preview" (:status (:body r)))
                              (pos-int? (:total (:body r))) (string? (:lane (:body r)))))))]
     ["400 invalid vehicle"
      (fn [c b] (let [r (post c b "/holds" (hold "v" "2025-07-06" :vehicle "drone"))]
                  (chk r (json-error? r 400 "invalid_vehicle"))))]
     ["400 invalid weight"
      (fn [c b] (let [r (post c b "/holds" (hold "w" "2025-07-06" :weight_g -5))]
                  (chk r (json-error? r 400 "invalid_weight_g"))))]
     ["409 over capacity"
      (fn [c b] (let [r (post c b "/holds" (hold "huge" "2025-07-07" :weight_g 999999999999))]
                  (chk r (and (= 409 (:status r)) (= "rejected-no-capacity" (:status (:body r)))))))]
     ["last-room race x64, zero over-allocation" last-room-race]]))

(defn run-contract
  "Runs every case against `base-url`; returns [{:case :pass? :got}] in order."
  [base-url]
  (let [c (client)]
    (mapv (fn [[nm f]] (assoc (f c base-url) :case nm)) (cases))))

(defn -main [& adapter-keys]
  (let [rules (data/load-rules "../data")
        ks (or (seq adapter-keys) ["jdk" "jetty" "httpkit"])
        results (into {} (for [k ks]
                           (let [h (start! k rules 0)]
                             (try [k (run-contract (str "http://127.0.0.1:" (:port h)))]
                                  (finally (stop! k h))))))]
    (println (str "| case | " (str/join " | " ks) " |"))
    (println (str "|---|" (str/join "|" (repeat (count ks) "---")) "|"))
    (doseq [i (range (count (cases)))]
      (println (str "| " (:case (get-in results [(first ks) i])) " | "
                    (str/join " | " (for [k ks] (if (:pass? (get-in results [k i])) "PASS" "FAIL"))) " |")))
    (println (str "| **total pass** | "
                  (str/join " | " (for [k ks] (str (count (filter :pass? (results k))) "/" (count (cases))))) " |"))
    (println)
    (println "Failure detail (status / body / exception, truncated):")
    (doseq [k ks, r (results k) :when (not (:pass? r))]
      (let [g (:got r)]
        (println (str "  [" k "] " (:case r) " -> "
                      (pr-str (cond-> g (:raw g) (update :raw #(subs % 0 (min 120 (count %))))))))))
    (shutdown-agents)
    (System/exit (if (every? #(every? :pass? %) (vals results)) 0 1))))
