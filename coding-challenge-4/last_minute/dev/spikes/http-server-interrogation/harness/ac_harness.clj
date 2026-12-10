(ns ac-harness
  "Concurrency/load harness against a running http_server.clj `serve` process."
  (:require [jsonista.core :as j]
            [clojure.string :as str])
  (:import [java.net URI Socket InetSocketAddress SocketTimeoutException URLEncoder]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse$BodyHandlers]
           [java.time Duration LocalDate]
           [java.util.concurrent Executors CountDownLatch Future Callable]
           [java.io InputStream OutputStream ByteArrayOutputStream]
           [java.nio.charset StandardCharsets]))

(def mapper (j/object-mapper {:decode-key-fn true}))
(def base (atom nil))
(def port (atom nil))

(defn mk-client ^HttpClient []
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds 30))
      (.build)))

(defn- ms-since ^double [^long t0] (/ (- (System/nanoTime) t0) 1e6))

(defn post [^HttpClient c path m]
  (let [t0 (System/nanoTime)]
    (try
      (let [req (-> (HttpRequest/newBuilder (URI/create (str @base path)))
                    (.header "Content-Type" "application/json")
                    (.timeout (Duration/ofSeconds 60))
                    (.POST (HttpRequest$BodyPublishers/ofString (j/write-value-as-string m)))
                    (.build))
            resp (.send c req (HttpResponse$BodyHandlers/ofString))
            b (.body resp)]
        {:status (.statusCode resp)
         :body (try (j/read-value b mapper) (catch Exception _ b))
         :ms (ms-since t0)})
      (catch Exception e
        {:error (str (.getSimpleName (class e)) ": " (.getMessage e)) :ms (ms-since t0)}))))

(defn enc [s] (URLEncoder/encode (str s) StandardCharsets/UTF_8))

(defn hub-state [^HttpClient c vehicle hub day now]
  (let [req (-> (HttpRequest/newBuilder
                 (URI/create (str @base "/hub-state?vehicle=" vehicle "&hub=" (enc hub)
                                  "&day=" day "&now_epoch_s=" now)))
                (.GET) (.build))
        resp (.send c req (HttpResponse$BodyHandlers/ofString))]
    (j/read-value (.body resp) mapper)))

(defn fire
  "Runs (f i) for i in 0..n-1 on virtual threads released together by a latch."
  [n f]
  (let [latch (CountDownLatch. 1)
        ex (Executors/newVirtualThreadPerTaskExecutor)
        futs (mapv (fn [i] (.submit ex ^Callable (fn [] (.await latch) (f i)))) (range n))]
    (.countDown latch)
    (let [r (mapv #(.get ^Future %) futs)]
      (.shutdown ex)
      r)))

(defn pct [xs p]
  (if (empty? xs)
    Double/NaN
    (let [v (vec (sort xs))]
      (nth v (min (dec (count v)) (int (Math/floor (* p (dec (count v))))))))))

(defn lat [rs]
  (let [ms (map :ms rs)]
    (format "p50=%.1fms p99=%.1fms max=%.1fms" (double (pct ms 0.5)) (double (pct ms 0.99))
            (double (apply max ms)))))

(defn summarize-errors [rs]
  (frequencies (keep :error rs)))

(defn status-freq [rs]
  (frequencies (map (fn [r] (if (:error r) :io-error [(:status r) (get-in r [:body :status])])) rs)))

;; ---------------------------------------------------------------- 1. last-room race
(defn race
  "N distinct clients race for one hub-day (motorbike hub from -Dac.hub, days from -Dac.daybase).
  weights: :full -> every client asks the whole capacity; :mixed -> 1 kg..cap pseudo-random."
  [n rounds weights]
  (let [c (mk-client)
        hub (System/getProperty "ac.hub" "Bình Dương")
        day0 (LocalDate/parse (System/getProperty "ac.daybase" "2025-06-01"))
        t0 1751241600
        rnd (java.util.Random. 42)
        tot (atom {:requests 0 :errors 0 :over 0 :ack-over 0 :winners 0})
        all-lat (atom [])]
    (doseq [r (range rounds)]
      (let [day (str (.plusDays day0 r))
            cap (long (:effective_capacity_g (hub-state c "motorbike" hub day t0)))
            ws (vec (repeatedly n #(if (= weights :full) cap (* 1000 (inc (.nextInt rnd (int (quot cap 1000))))))))
            reqs (fire n (fn [i] (assoc (post c "/holds" {:hold_id (str "race-" r "-" i)
                                                          :account_id (str "acct-" r "-" i)
                                                          :vehicle "motorbike" :hub hub
                                                          :day day :weight_g (ws i) :now_epoch_s t0})
                                        :w (ws i) :i i)))
            winners (filterv #(= 201 (:status %)) reqs)
            books (fire (count winners)
                        (fn [k] (let [i (:i (winners k))]
                                  (assoc (post c "/holds/book" {:hold_id (str "race-" r "-" i)
                                                                :vehicle "motorbike" :hub hub
                                                                :day day :now_epoch_s (inc t0)})
                                         :w (ws i)))))
            st (hub-state c "motorbike" hub day (inc t0))
            ack-held (reduce + 0 (map :w winners))
            ack-booked (reduce + 0 (map :w (filter #(= 200 (:status %)) books)))
            used (+ (long (:confirmed_g st)) (long (:active_held_g st)))
            over (max 0 (- used cap))
            errs (+ (count (filter :error reqs)) (count (filter :error books)))]
        (swap! all-lat into (concat reqs books))
        (swap! tot #(-> % (update :requests + n (count winners))
                        (update :errors + errs)
                        (update :winners + (count winners))
                        (update :over + over)
                        (update :ack-over + (max 0 (- ack-held cap)))))
        (when (or (< r 2) (pos? over) (pos? errs))
          (println (format "round %2d day=%s: 201=%d acked_held_g=%d booked_ok=%d acked_booked_g=%d server confirmed_g=%d held_g=%d cap=%d over_g=%d errors=%d statuses=%s"
                           r day (count winners) ack-held (count (filter #(= 200 (:status %)) books))
                           ack-booked (:confirmed_g st) (:active_held_g st) cap
                           over errs (status-freq reqs)))
          (when (pos? errs) (println "   errors:" (summarize-errors (concat reqs books)))))))
    (println (format "RACE hub=%s n=%d rounds=%d weights=%s => total requests=%d winners=%d over-allocated grams=%d acked-over-cap grams=%d errors=%d latency %s"
                     (System/getProperty "ac.hub" "Bình Dương") n rounds (name weights) (:requests @tot) (:winners @tot)
                     (:over @tot) (:ack-over @tot) (:errors @tot) (lat @all-lat)))))

;; ---------------------------------------------------------------- 2. expiry-edge race
(defn expiry-race
  "Hold H1 for the full 80 kg (HCM motorbike, day 2025-07-01+k, expires T+900). Then fire
  concurrently: book(H1, now=T+899) and request(H2, 80 kg, now=T+900); then book H2."
  [trials]
  (let [c (mk-client)
        res (atom [])]
    (doseq [k (range trials)]
      (let [day (str (.plusDays (LocalDate/parse (System/getProperty "ac.daybase" "2025-07-01")) k))
            t (+ 1751241600 (* k 1000))
            common {:vehicle "motorbike" :hub "Hồ Chí Minh" :day day}
            h1 (str "exp-" day "-1") h2 (str "exp-" day "-2")
            r1 (post c "/holds" (merge common {:hold_id h1 :account_id (str "a-" day "-1") :weight_g 80000 :now_epoch_s t}))
            [b1 r2] (fire 2 (fn [i] (if (zero? i)
                                       (post c "/holds/book" (merge common {:hold_id h1 :now_epoch_s (+ t 899)}))
                                       (post c "/holds" (merge common {:hold_id h2 :account_id (str "a-" day "-2") :weight_g 80000 :now_epoch_s (+ t 900)})))))
            b2 (post c "/holds/book" (merge common {:hold_id h2 :now_epoch_s (+ t 901)}))
            st (hub-state c "motorbike" "Hồ Chí Minh" day (+ t 901))]
        (swap! res conj {:r1 (:status r1) :b1 [(:status b1) (get-in b1 [:body :status])]
                         :r2 [(:status r2) (get-in r2 [:body :status])]
                         :b2 [(:status b2) (get-in b2 [:body :status])]
                         :confirmed (:confirmed_g st) :cap (:effective_capacity_g st)
                         :remaining (:remaining_g st)})))
    (let [rs @res
          over (filter #(> (long (:confirmed %)) (long (:cap %))) rs)]
      (println "first 3 trials:" (vec (take 3 rs)))
      (println "outcome frequencies [book H1 @T+899, request H2 @T+900, book H2]:"
               (frequencies (map (juxt :b1 :r2 :b2) rs)))
      (println (format "EXPIRY-RACE trials=%d over-allocated trials=%d max confirmed_g=%d cap_g=%d min remaining_g=%d"
                       trials (count over) (apply max (map :confirmed rs)) (:cap (first rs))
                       (apply min (map :remaining rs)))))))

(defn expiry-seq
  "Deterministic arrival order: request(H2, now=T+900) arrives before book(H1, now=T+899)."
  []
  (let [c (mk-client)
        day "2026-01-15" t 1767225600
        common {:vehicle "motorbike" :hub "Hồ Chí Minh" :day day}]
    (doseq [[label path m] [["request H1 80kg @T" "/holds" {:hold_id "seq-1" :account_id "shop-a" :weight_g 80000 :now_epoch_s t}]
                            ["request H2 80kg @T+900" "/holds" {:hold_id "seq-2" :account_id "shop-b" :weight_g 80000 :now_epoch_s (+ t 900)}]
                            ["book H1 @T+899" "/holds/book" {:hold_id "seq-1" :now_epoch_s (+ t 899)}]
                            ["book H2 @T+901" "/holds/book" {:hold_id "seq-2" :now_epoch_s (+ t 901)}]]]
      (let [r (post c path (merge common m))]
        (println (format "%-24s -> %d %s" label (:status r) (j/write-value-as-string (:body r))))))
    (println "hub-state @T+901:" (j/write-value-as-string (hub-state c "motorbike" "Hồ Chí Minh" day (+ t 901))))))

;; ---------------------------------------------------------------- 3. duplicate hold_id
(defn dup-hold
  "N clients (different accounts) concurrently request the same hold_id; even i -> day A,
  odd i -> day B; all ask the whole 20 kg of a 20 kg hub-day (-Dac.hub). Then each books,
  then one fresh client per day tries to take that day's 20 kg."
  [n]
  (let [c (mk-client) t 1751241600
        hub (System/getProperty "ac.hub" "Quảng Nam")
        dayA "2025-06-10" dayB "2025-06-11"
        common {:vehicle "motorbike" :hub hub}
        day-of (fn [i] (if (even? i) dayA dayB))
        reqs (fire n (fn [i] (post c "/holds" (merge common {:hold_id "order-1" :account_id (str "shop-" i)
                                                             :day (day-of i) :weight_g 20000 :now_epoch_s t}))))
        books (fire n (fn [i] (post c "/holds/book" (merge common {:hold_id "order-1" :day (day-of i) :now_epoch_s (inc t)}))))
        fresh (into {} (for [d [dayA dayB]]
                         (let [hid (str "fresh-" d)
                               r (post c "/holds" (merge common {:hold_id hid :account_id (str "shop-x-" d) :day d
                                                                 :weight_g 20000 :now_epoch_s (+ t 2)}))
                               b (post c "/holds/book" (merge common {:hold_id hid :day d :now_epoch_s (+ t 3)}))]
                           [d [[(:status r) (get-in r [:body :status])] [(:status b) (get-in b [:body :status])]]])))
        told (fn [pred d] (+ (count (filter (fn [i] (= 200 (:status (books i)))) (filter pred (range n))))
                             (if (= 200 (first (second (fresh d)))) 1 0)))]
    (println "request statuses:" (status-freq reqs))
    (println "sample 201 bodies:" (mapv :body (take 2 reqs)))
    (println "book statuses:" (status-freq books))
    (println "fresh client per day [request book]:" fresh)
    (doseq [d [dayA dayB]]
      (println (str "hub-state " d ":") (j/write-value-as-string (hub-state c "motorbike" hub d (+ t 3)))))
    (println (format "DUP-HOLD n=%d: clients told 'booked' for 20 kg -> dayA=%d (%d g acknowledged vs cap 20000), dayB=%d (%d g acknowledged vs cap 20000)"
                     n (told even? dayA) (* 20000 (told even? dayA)) (told odd? dayB) (* 20000 (told odd? dayB))))))

;; ---------------------------------------------------------------- 4. request/release race
(defn release-race
  "Fire request(H, 80 kg) and release(H) for the same hold_id together; count releases that
  answered 200 released while the hold stays active."
  [trials]
  (let [c (mk-client)
        res (atom [])]
    (doseq [k (range trials)]
      (let [day (str (.plusDays (LocalDate/parse "2027-01-01") k))
            t (+ 1798761600 (* k 1000))
            common {:vehicle "motorbike" :hub "Hồ Chí Minh" :day day}
            h (str "rel-" k)
            [rq rl] (fire 2 (fn [i] (if (zero? i)
                                       (post c "/holds" (merge common {:hold_id h :account_id (str "r-" k) :weight_g 80000 :now_epoch_s t}))
                                       (post c "/holds/release" (merge common {:hold_id h :now_epoch_s t})))))
            st (hub-state c "motorbike" "Hồ Chí Minh" day (inc t))
            other (post c "/holds" (merge common {:hold_id (str "rel-other-" k) :account_id (str "o-" k) :weight_g 1000 :now_epoch_s (inc t)}))]
        (swap! res conj {:req [(:status rq) (get-in rq [:body :status])]
                         :rel [(:status rl) (get-in rl [:body :status])]
                         :held (:active_held_g st)
                         :other [(:status other) (get-in other [:body :status])]})))
    (let [rs @res
          lied (filter #(and (= [200 "released"] (:rel %)) (pos? (long (:held %)))) rs)]
      (println "outcome frequencies [request, release, active_held_g after, next 1kg request]:"
               (frequencies (map (juxt :req :rel :held :other) rs)))
      (println (format "RELEASE-RACE trials=%d release-acked-but-hold-active=%d" trials (count lied))))))

(defn book-release
  "Hold H (80 kg), then fire book(H) and release(H) together; confirmed_g must equal 80 kg
  exactly when book answered 200."
  [trials]
  (let [c (mk-client)
        res (atom [])]
    (doseq [k (range trials)]
      (let [day (str (.plusDays (LocalDate/parse (System/getProperty "ac.daybase" "2033-01-01")) k))
            t (+ 1751241600 (* k 1000))
            common {:vehicle "motorbike" :hub "Hồ Chí Minh" :day day}
            h (str "br-" day)
            _ (post c "/holds" (merge common {:hold_id h :account_id h :weight_g 80000 :now_epoch_s t}))
            [b r] (fire 2 (fn [i] (post c (if (zero? i) "/holds/book" "/holds/release")
                                        (merge common {:hold_id h :now_epoch_s (inc t)}))))
            st (hub-state c "motorbike" "Hồ Chí Minh" day (+ t 2))]
        (swap! res conj [[(:status b) (get-in b [:body :status])] [(:status r) (get-in r [:body :status])]
                         (:confirmed_g st) (:active_held_g st)])))
    (println "outcome frequencies [book, release, confirmed_g, active_held_g]:" (frequencies @res))
    (println (format "BOOK-RELEASE trials=%d inconsistent=%d" trials
                     (count (filter (fn [[b _ conf _]] (not= (= 200 (first b)) (= 80000 conf))) @res))))))

;; ---------------------------------------------------------------- keep-alive under load
(defn keepalive
  "R rounds of N concurrent 1 g holds on truck Nam (cap 100 kg), distinct ids/accounts.
  fresh? 1 -> new HttpClient per round; 0 -> one shared keep-alive client. Compares 201
  answers with the grams the server actually holds afterwards."
  [n rounds fresh?]
  (let [shared (mk-client)
        day (System/getProperty "ac.daybase" "2029-01-01")
        hub (System/getProperty "ac.truckhub" "Nam")
        t 1751241600
        all (atom [])]
    (doseq [r (range rounds)]
      (let [c (if (pos? (long fresh?)) (mk-client) shared)
            rs (fire n (fn [i] (let [hid (str "ka-" day "-" r "-" i)]
                                 (assoc (post c "/holds" {:hold_id hid :account_id hid
                                                          :vehicle "truck" :hub hub :day day :weight_g 1 :now_epoch_s t})
                                        :hid hid))))]
        (swap! all into rs)
        (println (format "round %d: statuses=%s latency %s" r (status-freq rs) (lat rs)))
        (when (seq (summarize-errors rs)) (println "   errors:" (summarize-errors rs)))))
    (let [rs @all
          c (mk-client)
          st (hub-state c "truck" hub day t)
          ok (count (filter #(= 201 (:status %)) rs))
          errs (filter :error rs)
          ;; Re-request each unanswered hold_id at now=t+1: an existing hold answers expires_at=t+900,
          ;; a hold created only now answers t+901.
          probe (mapv (fn [r] (let [p (post c "/holds" {:hold_id (:hid r) :account_id (:hid r) :vehicle "truck"
                                                        :hub hub :day day :weight_g 1 :now_epoch_s (inc t)})]
                                [(first (str/split (:error r) #":")) (case (long (or (get-in p [:body :expires_at]) -1))
                                                                       1751242500 :was-applied
                                                                       1751242501 :was-not-applied
                                                                       [(:status p) (:body p)])]))
                      errs)]
      (println (format "KEEPALIVE hub=%s n=%d rounds=%d fresh-client=%s => requests=%d 201=%d no-answer errors=%d server active_held_g=%d (applied but unanswered=%d) latency %s"
                       hub n rounds (pos? (long fresh?)) (count rs) ok (count errs) (:active_held_g st)
                       (- (long (:active_held_g st)) ok) (lat rs)))
      (println "unanswered requests by [error, server state]:" (frequencies probe)))))

;; ---------------------------------------------------------------- raw sockets
(defn raw-request
  "Opens a socket, sends `req-str`, reads to EOF. Returns timings, failing phase and status line."
  [^String req-str]
  (let [t0 (System/nanoTime)
        phase (atom :connect)
        tc (atom nil)]
    (try
      (with-open [s (Socket.)]
        (.connect s (InetSocketAddress. "127.0.0.1" (int @port)) 60000)
        (reset! tc (ms-since t0))
        (reset! phase :write)
        (.setSoTimeout s 60000)
        (let [os (.getOutputStream s)]
          (.write os (.getBytes req-str StandardCharsets/UTF_8))
          (.flush os))
        (reset! phase :read)
        (let [bytes (.readAllBytes (.getInputStream s))]
          (if (zero? (alength bytes))
            {:connect-ms @tc :ms (ms-since t0) :phase :read :error "EOF before any response byte"}
            {:connect-ms @tc :ms (ms-since t0)
             :raw (String. bytes StandardCharsets/UTF_8)
             :status (first (str/split-lines (String. bytes StandardCharsets/UTF_8)))})))
      (catch Exception e
        {:connect-ms @tc :phase @phase :ms (ms-since t0)
         :error (str (.getSimpleName (class e)) ": " (.getMessage e))}))))

(def hub-state-get
  (str "GET /hub-state?vehicle=motorbike&hub=B%C3%ACnh%20D%C6%B0%C6%A1ng&day=2025-06-30&now_epoch_s=1751241600 HTTP/1.1\r\n"
       "Host: 127.0.0.1\r\nConnection: close\r\n\r\n"))

(defn hold-post [hid hub day]
  (let [body (j/write-value-as-string {:hold_id hid :account_id hid :vehicle "truck" :hub hub :day day
                                       :weight_g 1 :now_epoch_s 1751241600})
        n (alength (.getBytes ^String body StandardCharsets/UTF_8))]
    (str "POST /holds HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nConnection: close\r\n"
         "Content-Length: " n "\r\n\r\n" body)))

;; ---------------------------------------------------------------- 5. burst
(defn burst
  "k raw-socket clients released together, `rounds` times. mode :get -> GET /hub-state;
  :post -> POST /holds 1 g on truck hub -Dac.truckhub (unique ids), then probes every
  unanswered hold_id to see whether the server applied it."
  [k rounds mode]
  (let [hub (System/getProperty "ac.truckhub" "Trung")
        day (System/getProperty "ac.daybase" "2029-05-01")
        all (atom [])]
    (doseq [r (range rounds)]
      (let [t0 (System/nanoTime)
            rs (fire k (fn [i] (let [hid (str "rb-" day "-" r "-" i)]
                                 (assoc (raw-request (if (= mode :post) (hold-post hid hub day) hub-state-get))
                                        :hid hid))))
            wall (ms-since t0)
            cms (keep :connect-ms rs)]
        (swap! all into rs)
        (println (format "BURST %s k=%d round=%d wall=%.0fms answered=%d errors=%d statuses=%s" (name mode) k r wall
                         (count (filter :status rs)) (count (filter :error rs)) (frequencies (keep :status rs))))
        (println (format "  connect: p50=%.1fms p90=%.1fms p99=%.1fms max=%.1fms; connects >=900ms: %d | total %s"
                         (double (pct cms 0.5)) (double (pct cms 0.9)) (double (pct cms 0.99)) (double (apply max 0 cms))
                         (count (filter #(>= (double %) 900.0) cms)) (lat rs)))
        (when (seq (filter :error rs))
          (println "  errors by [phase error]:" (frequencies (map (juxt :phase :error) (filter :error rs)))))))
    (when (= mode :post)
      (let [c (mk-client)
            errs (filter :error @all)
            probe (mapv (fn [r] (let [p (post c "/holds" {:hold_id (:hid r) :account_id (:hid r) :vehicle "truck"
                                                          :hub hub :day day :weight_g 1 :now_epoch_s 1751241601})]
                                  [(:phase r) (case (long (or (get-in p [:body :expires_at]) -1))
                                                1751242500 :was-applied
                                                1751242501 :was-not-applied
                                                (or (:error p) [(:status p) (:body p)]))]))
                        errs)]
        (println (format "BURST post total requests=%d answered=%d unanswered=%d" (count @all)
                         (count (filter :status @all)) (count errs)))
        (println "unanswered by [failing phase, server state]:" (frequencies probe))))))

;; ---------------------------------------------------------------- control: bare JDK HttpServer
(defn control-serve
  "Bare JDK HttpServer, same backlog (256) and virtual-thread executor as http_server.clj.
  POST /holds reads the body, spins `spin-us` microseconds under one lock (a serialized write
  path like swap!), counts, answers 201. GET /count returns the handled count."
  [p spin-us]
  (let [cnt (java.util.concurrent.atomic.AtomicLong.)
        lock (Object.)
        srv (com.sun.net.httpserver.HttpServer/create (InetSocketAddress. "127.0.0.1" (int p)) 256)
        reply (fn [^com.sun.net.httpserver.HttpExchange ex code ^String s]
                (let [b (.getBytes s StandardCharsets/UTF_8)]
                  (.sendResponseHeaders ex (int code) (long (alength b)))
                  (with-open [os (.getResponseBody ex)] (.write os b))))]
    (.setExecutor srv (Executors/newVirtualThreadPerTaskExecutor))
    (.createContext srv "/holds"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ ex]
                        (slurp (.getRequestBody ex))
                        (locking lock
                          (let [end (+ (System/nanoTime) (* 1000 (long spin-us)))]
                            (while (< (System/nanoTime) end))))
                        (.incrementAndGet cnt)
                        (reply ex 201 "{\"status\":\"held\"}"))))
    (.createContext srv "/count"
                    (reify com.sun.net.httpserver.HttpHandler
                      (handle [_ ex] (reply ex 200 (str (.get cnt))))))
    (.start srv)
    (println "control listening on" p "spin-us" spin-us)
    @(promise)))

(defn control-count []
  (let [r (raw-request "GET /count HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")]
    (parse-long (str/trim (last (str/split-lines (:raw r)))))))

(defn control-burst [k rounds]
  (let [before (control-count)
        all (atom [])]
    (doseq [r (range rounds)]
      (let [rs (fire k (fn [i] (raw-request (hold-post (str "c-" r "-" i) "Trung" "2029-01-01"))))]
        (swap! all into rs)
        (println (format "CONTROL k=%d round=%d answered=%d errors by [phase error]=%s | total %s" k r
                         (count (filter :status rs)) (frequencies (map (juxt :phase :error) (filter :error rs))) (lat rs)))))
    (let [handled (- (long (control-count)) (long before))
          answered (count (filter :status @all))]
      (println (format "CONTROL total requests=%d answered=%d unanswered=%d handled-by-server=%d handled-but-unanswered=%d"
                       (count @all) answered (- (count @all) answered) handled (- handled answered))))))

;; ---------------------------------------------------------------- CPU-bound handler flood
(defn preview-flood
  "Baseline 200 sequential GET /hub-state, then the same while n concurrent POST /quote-preview
  (CPU-bound pricing handler) run on the server's virtual-thread executor."
  [n]
  (let [c (mk-client)
        preview {:order_id "prev-1" :created_at "2025-06-30" :weight_g 1500
                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                 :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}}
        gets (fn [] (vec (for [_ (range 200)]
                           (let [t0 (System/nanoTime)]
                             (hub-state c "motorbike" "Bình Dương" "2025-06-30" 1751241600)
                             {:ms (ms-since t0)}))))
        base (gets)
        one (post c "/quote-preview" preview)
        flood (future (fire n (fn [_] (post c "/quote-preview" preview))))
        during (gets)
        fr @flood]
    (println "single preview:" (:status one) (:body one) (format "%.1fms" (double (:ms one))))
    (println (format "PREVIEW-FLOOD n=%d: preview %s statuses=%s | GET /hub-state baseline %s | during flood %s"
                     n (lat fr) (status-freq fr) (lat base) (lat during)))))

;; ---------------------------------------------------------------- keep-alive idle limit
(declare still-open?)

(defn- read-response
  "Reads one HTTP/1.1 response (headers + Content-Length body) from `in`; nil on EOF."
  [^InputStream in]
  (let [hdr (ByteArrayOutputStream.)]
    (loop [last4 0]
      (let [b (.read in)]
        (cond
          (neg? b) nil
          :else (let [_ (.write hdr b)
                      l4 (bit-and 0xFFFFFFFF (bit-or (bit-shift-left last4 8) b))]
                  (if (= l4 0x0D0A0D0A)
                    (let [h (.toString hdr "UTF-8")
                          n (parse-long (or (second (re-find #"(?i)content-length:\s*(\d+)" h)) "0"))]
                      (.readNBytes in (int n))
                      h)
                    (recur l4))))))))

(defn idle-limit
  "n raw keep-alive connections each send one POST /holds concurrently and keep the connection
  (no Connection: close). After `pause-ms`, checks which the server closed, then sends a second
  POST on every connection."
  [n pause-ms]
  (let [day (System/getProperty "ac.daybase" "2029-12-01")
        nonce (System/currentTimeMillis)
        ka-post (fn [hid] (str/replace (hold-post hid "Trung" day) "Connection: close\r\n" ""))
        conns (fire n (fn [i]
                        (let [s (Socket.)]
                          (.connect s (InetSocketAddress. "127.0.0.1" (int @port)) 60000)
                          (.setSoTimeout s 10000)
                          (doto (.getOutputStream s)
                            (.write (.getBytes ^String (ka-post (str "il-" nonce "-1-" i)) StandardCharsets/UTF_8))
                            (.flush))
                          {:s s :h1 (read-response (.getInputStream s))})))
        _ (Thread/sleep (long pause-ms))
        state (frequencies (fire n (fn [i] (still-open? (:s (conns i))))))
        second (fire n (fn [i]
                         (let [^Socket s (:s (conns i))]
                           (try
                             (.setSoTimeout s 10000)
                             (doto (.getOutputStream s)
                               (.write (.getBytes ^String (ka-post (str "il-" nonce "-2-" i)) StandardCharsets/UTF_8))
                               (.flush))
                             (if-let [h (read-response (.getInputStream s))]
                               (first (str/split-lines h))
                               :eof-no-response)
                             (catch Exception e (str (.getSimpleName (class e)) ": " (.getMessage e)))
                             (finally (.close s))))))]
    (println (format "IDLE-LIMIT n=%d: first responses=%s, any 'Connection: close' header=%s"
                     n (frequencies (map #(some-> (:h1 %) str/split-lines first) conns))
                     (boolean (some #(some->> (:h1 %) (re-find #"(?i)connection:\s*close")) conns))))
    (println (format "  after %dms idle: connections %s" pause-ms state))
    (println (format "  second request on the same connections: %s" (frequencies second)))))

;; ---------------------------------------------------------------- 6/7. slow clients + blocking handler
(defn open-slow
  "Opens m sockets. :partial-body sends full headers with Content-Length 200 and 1 body byte;
  :partial-header sends one header line; :idle sends nothing."
  [m kind]
  (let [payload (case kind
                  :partial-body (str "POST /holds HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\n"
                                     "Content-Length: 200\r\n\r\n{")
                  :partial-header "POST /holds HTTP/1.1\r\nHost: 127.0.0.1\r\n"
                  :idle nil)]
    (fire m (fn [_]
              (try
                (let [s (Socket.)]
                  (.connect s (InetSocketAddress. "127.0.0.1" (int @port)) 60000)
                  (when payload
                    (doto (.getOutputStream s) (.write (.getBytes ^String payload StandardCharsets/UTF_8)) (.flush)))
                  s)
                (catch Exception e (str e)))))))

(defn still-open? [^Socket s]
  (try
    (.setSoTimeout s 50)
    (let [b (.read (.getInputStream s))]
      (if (neg? b) :closed-by-server :got-bytes))
    (catch SocketTimeoutException _ :open)
    (catch Exception e (keyword (.getSimpleName (class e))))))

(defn probe-load
  "Measures 500 concurrent POST /holds (distinct ids, roomy hub-day) + 200 sequential GETs."
  [tag day]
  (let [nonce (System/currentTimeMillis)
        c (mk-client)
        conc (fire 500 (fn [i] (post c "/holds" {:hold_id (str tag "-" nonce "-" i) :account_id (str tag "-" nonce "-" i)
                                                 :vehicle "truck" :hub "Trung" :day day :weight_g 1
                                                 :now_epoch_s 1751241600})))
        seqr (vec (for [_ (range 200)]
                    (let [t0 (System/nanoTime)]
                      (hub-state c "motorbike" "Bình Dương" "2025-06-30" 1751241600)
                      {:ms (ms-since t0)})))]
    (println (format "  [%s] 500 concurrent POST /holds: %s statuses=%s errors=%s | 200 sequential GET /hub-state: %s"
                     tag (lat conc) (status-freq conc) (summarize-errors conc) (lat seqr)))))

(defn slow [m wait-s]
  (println "baseline (no slow clients):")
  (probe-load "base" "2025-08-01")
  (let [t0 (System/nanoTime)
        pb (open-slow m :partial-body)
        ph (open-slow m :partial-header)
        idle (open-slow 10 :idle)]
    (println (format "opened %d partial-body + %d partial-header + 10 idle sockets in %.0fms; open failures=%d"
                     m m (ms-since t0) (count (remove #(instance? Socket %) (concat pb ph idle)))))
    (probe-load "with-slow" "2025-08-02")
    (println (format "waiting %ds (server idle interval is 30s)..." wait-s))
    (Thread/sleep (* 1000 (long wait-s)))
    (let [socks (fn [xs] (vec (filter #(instance? Socket %) xs)))
          check (fn [xs] (let [v (socks xs)] (frequencies (fire (count v) (fn [i] (still-open? (v i)))))))]
      (println (format "after %ds: partial-body %s | partial-header %s | idle %s"
                       wait-s (check pb) (check ph) (check idle)))
      (probe-load "after-wait" "2025-08-03")
      (doseq [s (concat (socks pb) (socks ph) (socks idle))] (.close ^Socket s)))))

(defn -main [scenario & args]
  (reset! port (parse-long (System/getProperty "ac.port" "18080")))
  (reset! base (str "http://127.0.0.1:" @port))
  (let [a (mapv parse-long (remove #(re-find #"^:" %) args))
        kw (some #(when (re-find #"^:" %) (keyword (subs % 1))) args)]
    (case scenario
      "race" (race (a 0) (a 1) (or kw :full))
      "expiry-race" (expiry-race (a 0))
      "expiry-seq" (expiry-seq)
      "dup-hold" (dup-hold (a 0))
      "release-race" (release-race (a 0))
      "book-release" (book-release (a 0))
      "burst" (burst (a 0) (a 1) (or kw :get))
      "keepalive" (keepalive (a 0) (a 1) (a 2))
      "control-serve" (control-serve (a 0) (a 1))
      "preview-flood" (preview-flood (a 0))
      "control-burst" (control-burst (a 0) (a 1))
      "idle-limit" (idle-limit (a 0) (a 1))
      "slow" (slow (a 0) (a 1))))
  (shutdown-agents)
  (System/exit 0))
