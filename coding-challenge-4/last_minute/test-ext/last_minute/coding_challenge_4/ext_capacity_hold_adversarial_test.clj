(ns last-minute.coding-challenge-4.ext-capacity-hold-adversarial-test
  "Full verification suite for U1 + U2:
  1. Core hold invariants (F1 clock rollback, F2 date aliasing, F5 id reuse, F6/Concurrency F3 release)
  2. All HTTP contract and adversarial cases (Inputs F1-F12, Lifecycle 1-9, Concurrency F1-F6)
  3. Concurrent HTTP test.check stateful property test proving zero over-allocation under parallel clients."
  (:require [clojure.java.io :as io]
            [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.core.normalize :as norm]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net URI URLEncoder]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]
           [java.net.http HttpClient HttpClient$Version HttpRequest HttpRequest$BodyPublishers
            HttpResponse HttpResponse$BodyHandlers]
           [java.time Duration]
           [java.util.concurrent CountDownLatch Executors Future]
           [java.util.concurrent.atomic AtomicLong]))

(set! *warn-on-reflection* true)

(def ^:private rules (data/load-rules "../data"))
(def ^:private mapper (json/object-mapper {:decode-key-fn true}))

(defn- client ^HttpClient []
  (-> (HttpClient/newBuilder)
      (.version HttpClient$Version/HTTP_1_1)
      (.connectTimeout (Duration/ofSeconds 5))
      (.build)))

(defn- send-req
  [^HttpClient c base-url method path body & {:keys [content-type timeout-s]
                                             :or {content-type "application/json" timeout-s 5}}]
  (try
    (let [b (-> (HttpRequest/newBuilder (URI/create (str base-url path)))
                (.timeout (Duration/ofSeconds (long timeout-s)))
                (.method method (if (some? body)
                                  (HttpRequest$BodyPublishers/ofString ^String body)
                                  (HttpRequest$BodyPublishers/noBody))))
          b (if content-type (.header b "Content-Type" ^String content-type) b)
          ^HttpResponse resp (.send c (.build b) (HttpResponse$BodyHandlers/ofString))
          raw (str (.body resp))]
      {:status (.statusCode resp)
       :content-type (.orElse (.firstValue (.headers resp) "Content-Type") "")
       :durability (.orElse (.firstValue (.headers resp) "X-Hold-Durability") "")
       :raw raw
       :body (try (json/read-value raw mapper) (catch Exception _ ::not-json))})
    (catch Exception e
      {:exception (str (.getSimpleName (class e)) ": " (.getMessage e))})))

(defn- post-json [c base path m]
  (send-req c base "POST" path (json/write-value-as-string m)))

(defn- hub-state-url [hub day]
  (str "/hub-state?vehicle=motorbike&hub=" (URLEncoder/encode ^String hub "UTF-8") "&day=" day))

(deftest core-hold-invariants-block-clock-rollback-date-aliasing-id-reuse-and-phantom-release
  (let [policy hold/default-policy
        cap 20000
        t0 1751241600]
    (testing "F1 / Concurrency F1: non-monotone timestamp cannot revive expired hold or over-allocate"
      (let [s0 (hold/empty-hub-state)
            [s1 r1] (hold/apply-command s0 policy cap
                                        {:op :request-hold :hold-id "h1" :account-id "shop-a"
                                         :day "2025-06-20" :weight-g 20000 :now-epoch-s t0})
            [s2 r2] (hold/apply-command s1 policy cap
                                        {:op :request-hold :hold-id "h2" :account-id "shop-b"
                                         :day "2025-06-20" :weight-g 20000 :now-epoch-s (+ t0 900)})
            [s3 r3] (hold/apply-command s2 policy cap
                                        {:op :book-hold :hold-id "h1" :now-epoch-s (+ t0 899)})
            [s4 r4] (hold/apply-command s3 policy cap
                                        {:op :book-hold :hold-id "h2" :now-epoch-s (+ t0 901)})]
        (is (= :held (:status r1)))
        (is (= :held (:status r2)))
        (is (= :rejected-expired (:status r3)))
        (is (= :booked (:status r4)))
        (is (<= (hold/confirmed-weight-g s4 "2025-06-20") cap))))

    (testing "F2: non-canonical ISO date spellings cannot split one hub-day bucket"
      (let [s0 (hold/empty-hub-state)
            [s1 r1] (hold/apply-command s0 policy cap
                                        {:op :request-hold :hold-id "d1" :account-id "shop-a"
                                         :day "2025-06-25" :weight-g 20000 :now-epoch-s t0})
            [s2 r2] (hold/apply-command s1 policy cap
                                        {:op :request-hold :hold-id "d2" :account-id "shop-b"
                                         :day "+02025-06-25" :weight-g 20000 :now-epoch-s t0})]
        (is (= :held (:status r1)))
        (is (= :rejected-invalid-day (:status r2)))
        (is (<= (+ (hold/confirmed-weight-g s2 "2025-06-25")
                   (hold/active-held-weight-g s2 "2025-06-25" t0))
                cap))))

    (testing "F5 / Concurrency F2: missing hold-id or reused hold-id with mismatched payload is rejected"
      (let [s0 (hold/empty-hub-state)
            [_ r-nil] (hold/apply-command s0 policy cap
                                          {:op :request-hold :hold-id nil :account-id "shop-a"
                                           :day "2025-06-27" :weight-g 3000 :now-epoch-s t0})
            [s1 r1] (hold/apply-command s0 policy cap
                                        {:op :request-hold :hold-id "dup" :account-id "shop-a"
                                         :day "2025-06-27" :weight-g 3000 :now-epoch-s t0})
            [_ r-mismatch] (hold/apply-command s1 policy cap
                                               {:op :request-hold :hold-id "dup" :account-id "shop-b"
                                                :day "2025-06-28" :weight-g 15000 :now-epoch-s (+ t0 1)})]
        (is (= :rejected-invalid-hold-id (:status r-nil)))
        (is (= :held (:status r1)))
        (is (= :rejected-conflict (:status r-mismatch)))))

    (testing "F6 / Concurrency F3: releasing unknown hold-id returns rejected-not-found"
      (let [s0 (hold/empty-hub-state)
            [_ r-rel] (hold/apply-command s0 policy cap
                                          {:op :release-hold :hold-id "ghost-1" :now-epoch-s t0})]
        (is (= :rejected-not-found (:status r-rel)))))))

(deftest http-book-and-release-require-the-stored-hold-day
  (let [srv (http/start-server! rules {:port 0 :clock-fn (constantly 1751241600)})
        base (str "http://127.0.0.1:" (:port srv))
        c (client)]
    (try
      (doseq [[action day wrong-day expected-status confirmed-g]
              [["book" "2025-07-05" "2025-07-06" "booked" 1000]
               ["release" "2025-07-07" "2025-07-08" "released" 0]]]
        (testing action
          (let [payload {:hold_id (str "day-bound-" action) :account_id "shop-day"
                         :vehicle "motorbike" :hub "Hồ Chí Minh" :day day :weight_g 1000}
                endpoint (str "/holds/" action)
                created (post-json c base "/holds" payload)
                before (:body (send-req c base "GET" (hub-state-url "Hồ Chí Minh" day) nil))
                wrong-before (:body (send-req c base "GET" (hub-state-url "Hồ Chí Minh" wrong-day) nil))
                rejected (post-json c base endpoint (assoc payload :day wrong-day))
                after (:body (send-req c base "GET" (hub-state-url "Hồ Chí Minh" day) nil))
                wrong-after (:body (send-req c base "GET" (hub-state-url "Hồ Chí Minh" wrong-day) nil))
                retried (post-json c base "/holds" payload)
                accepted (post-json c base endpoint payload)
                final-state (:body (send-req c base "GET" (hub-state-url "Hồ Chí Minh" day) nil))
                rejected-again (post-json c base endpoint (assoc payload :day wrong-day))]
            (is (= 201 (:status created)))
            (is (= 1000 (:active_held_g before)))
            (is (= 409 (:status rejected)))
            (is (= "rejected-conflict" (get-in rejected [:body :status])))
            (is (= before after))
            (is (= wrong-before wrong-after))
            (is (= 201 (:status retried)))
            (is (= (:body created) (:body retried)))
            (is (= 200 (:status accepted)))
            (is (= expected-status (get-in accepted [:body :status])))
            (is (= 0 (:active_held_g final-state)))
            (is (= confirmed-g (:confirmed_g final-state)))
            (is (= 409 (:status rejected-again)))
            (is (= "rejected-conflict" (get-in rejected-again [:body :status]))))))
      (finally
        (http/stop-server! srv)))))

(deftest http-adversarial-contract-repros
  (let [clock-s (AtomicLong. 1751241600)
        srv (http/start-server! rules {:port 0 :clock-fn #(.get clock-s)})
        base (str "http://127.0.0.1:" (:port srv))
        c (client)]
    (try
      (testing "F1: caller-supplied future/negative now_epoch_s is ignored by shell clock"
        (let [r1 (post-json c base "/holds"
                            {:hold_id "fut-A" :account_id "shop-A" :vehicle "motorbike"
                             :hub "Quảng Nam" :day "2025-06-20" :weight_g 20000 :now_epoch_s 1751241600})
              r2 (post-json c base "/holds"
                            {:hold_id "fut-B" :account_id "shop-B" :vehicle "motorbike"
                             :hub "Quảng Nam" :day "2025-06-20" :weight_g 20000 :now_epoch_s 1751341600})
              st (send-req c base "GET" (hub-state-url "Quảng Nam" "2025-06-20") nil)]
          (is (= 201 (:status r1)))
          (is (= 409 (:status r2)))
          (is (= 0 (:remaining_g (:body st))))
          (is (= "motorbike" (:vehicle (:body st))))
          (is (= "volatile-in-memory" (:durability st)))))

      (testing "F2: non-canonical date spelling is rejected with 400"
        (let [r (post-json c base "/holds"
                           {:hold_id "bad-date" :account_id "shop-A" :vehicle "motorbike"
                            :hub "Quảng Nam" :day "+02025-06-25" :weight_g 1000})]
          (is (= 400 (:status r)))))

      (testing "F3: /quote-preview with missing order_id returns 400 JSON instead of hanging"
        (let [r (post-json c base "/quote-preview" {:created_at "2025-06-30" :weight_g 1500})]
          (is (= 400 (:status r)))
          (is (map? (:body r)))))

      (testing "F4: malformed JSON returns 400 JSON instead of empty reply"
        (let [r (send-req c base "POST" "/holds" "{\"vehicle\":\"motorbike\",")]
          (is (= 400 (:status r)))
          (is (= "malformed_json" (:error (:body r))))))

      (testing "F5: reused hold_id with different payload returns 409 rejected-conflict"
        (let [r1 (post-json c base "/holds"
                            {:hold_id "dup-http" :account_id "shop-A" :vehicle "motorbike"
                             :hub "Quảng Nam" :day "2025-06-27" :weight_g 3000})
              r2 (post-json c base "/holds"
                            {:hold_id "dup-http" :account_id "shop-B" :vehicle "motorbike"
                             :hub "Quảng Nam" :day "2025-06-28" :weight_g 15000})]
          (is (= 201 (:status r1)))
          (is (= 409 (:status r2)))
          (is (= "rejected-conflict" (:status (:body r2))))))

      (testing "F6: releasing unknown hold_id returns 404 rejected-not-found"
        (let [r (post-json c base "/holds/release"
                           {:hold_id "does-not-exist" :vehicle "motorbike"
                            :hub "Quảng Nam" :day "2025-06-27"})]
          (is (= 404 (:status r)))
          (is (= "rejected-not-found" (:status (:body r))))))

      (testing "F8: unknown hub returns 400 unknown_hub_or_board, not 409 rejected-no-capacity"
        (let [r (post-json c base "/holds"
                           {:hold_id "unk-hub" :account_id "shop-a" :vehicle "motorbike"
                            :hub "Atlantis" :day "2025-06-25" :weight_g 1000})]
          (is (= 400 (:status r)))
          (is (= "unknown_hub_or_board" (:error (:body r))))))

      (testing "F9: GET /holds and POST /hub-state return 405 method_not_allowed JSON"
        (let [r1 (send-req c base "GET" "/holds" nil)
              r2 (send-req c base "POST" (hub-state-url "Hồ Chí Minh" "2025-07-01") "{}")]
          (is (= 405 (:status r1)))
          (is (= "method_not_allowed" (:error (:body r1))))
          (is (= 405 (:status r2)))
          (is (= "method_not_allowed" (:error (:body r2))))))

      (testing "F10 & F11: unknown paths return 404 JSON, no prefix match"
        (let [r1 (send-req c base "GET" "/nope" nil)
              r2 (send-req c base "GET" "/hub-state/extra?vehicle=motorbike&hub=H%E1%BB%93%20Ch%C3%AD%20Minh&day=2025-07-01" nil)]
          (is (= 404 (:status r1)))
          (is (str/starts-with? (str (:content-type r1)) "application/json"))
          (is (= "not_found" (:error (:body r1))))
          (is (= 404 (:status r2)))))

      (testing "F12: duplicate query params return 400"
        (let [r (send-req c base "GET" "/hub-state?vehicle=truck&vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-20" nil)]
          (is (= 400 (:status r)))
          (is (= "duplicate_query_param" (:error (:body r))))))

      (testing "Lifecycle #2: 2 MiB body returns 413 payload_too_large JSON"
        (let [big (json/write-value-as-string
                   {:hold_id "big" :account_id "shop-a" :vehicle "motorbike"
                    :hub "Hồ Chí Minh" :day "2025-07-03" :weight_g 1000
                    :pad (apply str (repeat (* 2 1024 1024) "x"))})
              r (send-req c base "POST" "/holds" big)]
          (is (= 413 (:status r)))
          (is (= "payload_too_large" (:error (:body r))))))

      (testing "Lifecycle #7: non-JSON Content-Type and non-UTF-8 charset return 415"
        (let [body (json/write-value-as-string
                    {:hold_id "ct-1" :account_id "shop-a" :vehicle "motorbike"
                     :hub "Hồ Chí Minh" :day "2025-07-03" :weight_g 1000})
              r1 (send-req c base "POST" "/holds" body :content-type "text/plain")
              r2 (send-req c base "POST" "/holds" body :content-type "application/json; charset=windows-1258")]
          (is (= 415 (:status r1)))
          (is (= 415 (:status r2)))))

      (testing "Happy paths: hold 201, book 200, release 200, expiry via clock advance, quote-preview 200"
        (let [r-hold (post-json c base "/holds"
                                {:hold_id "ok-1" :account_id "shop-1" :vehicle "motorbike"
                                 :hub "Hồ Chí Minh" :day "2025-07-05" :weight_g 1000})
              r-book (post-json c base "/holds/book"
                                {:hold_id "ok-1" :vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-07-05"})
              r-hold2 (post-json c base "/holds"
                                 {:hold_id "ok-2" :account_id "shop-1" :vehicle "motorbike"
                                  :hub "Hồ Chí Minh" :day "2025-07-05" :weight_g 2000})
              r-rel (post-json c base "/holds/release"
                               {:hold_id "ok-2" :vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-07-05"})
              r-prev (post-json c base "/quote-preview"
                                {:order_id "prev-1" :created_at "2025-06-30" :weight_g 1500
                                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                                 :to {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}})]
          (is (= 201 (:status r-hold)))
          (is (= 200 (:status r-book)))
          (is (= 201 (:status r-hold2)))
          (is (= 200 (:status r-rel)))
          (is (= 200 (:status r-prev)))
          (is (= "preview" (:status (:body r-prev))))))

      (testing "Last-room race x64 over Jetty 12: exactly one 201, 63 x 409, remaining_g 0"
        (let [n 64
              st0 (:body (send-req c base "GET" (hub-state-url "Bình Dương" "2025-06-30") nil))
              room (:remaining_g st0)
              latch (CountDownLatch. 1)
              pool (Executors/newVirtualThreadPerTaskExecutor)
              futs (mapv (fn [i]
                           (.submit pool ^Callable
                                    (fn []
                                      (.await latch)
                                      (post-json c base "/holds"
                                                 {:hold_id (str "race-" i) :account_id (str "shop-" i)
                                                  :vehicle "motorbike" :hub "Bình Dương" :day "2025-06-30"
                                                  :weight_g room}))))
                         (range n))
              _ (.countDown latch)
              results (mapv #(.get ^Future %) futs)
              _ (.shutdown pool)
              freq (frequencies (map :status results))
              st1 (:body (send-req c base "GET" (hub-state-url "Bình Dương" "2025-06-30") nil))]
          (is (= {201 1 409 63} freq))
          (is (= 0 (:remaining_g st1)))
          (is (= room (:active_held_g st1)))))
      (finally
        (http/stop-server! srv)))))

(deftest concurrent-http-stateful-property-never-over-allocates
  (let [gen-batch (gen/vector
                   (gen/hash-map
                    :op (gen/elements [:hold :book :release])
                    :id (gen/elements ["p1" "p2" "p3" "p4" "p5" "p6"])
                    :acct (gen/elements ["a1" "a2" "a3"])
                    :weight (gen/elements [5000 10000 15000 20000]))
                   8 16)
        prop-http
        (prop/for-all [batches (gen/vector gen-batch 2 4)]
          (let [clock-s (AtomicLong. 1751241600)
                srv (http/start-server! rules {:port 0 :clock-fn #(.get clock-s)})
                base (str "http://127.0.0.1:" (:port srv))
                c (client)
                pool (Executors/newVirtualThreadPerTaskExecutor)]
            (try
              (every?
               true?
               (for [batch batches]
                 (do
                   (.addAndGet clock-s 450)
                   (let [latch (CountDownLatch. 1)
                         futs (mapv (fn [{:keys [op id acct weight]}]
                                      (.submit pool ^Callable
                                               (fn []
                                                 (.await latch)
                                                 (case op
                                                   :hold (post-json c base "/holds"
                                                                    {:hold_id id :account_id acct
                                                                     :vehicle "motorbike" :hub "Quảng Nam"
                                                                     :day "2025-06-20" :weight_g weight})
                                                   :book (post-json c base "/holds/book"
                                                                    {:hold_id id :vehicle "motorbike"
                                                                     :hub "Quảng Nam" :day "2025-06-20"})
                                                   :release (post-json c base "/holds/release"
                                                                       {:hold_id id :vehicle "motorbike"
                                                                        :hub "Quảng Nam" :day "2025-06-20"})))))
                                    batch)
                         _ (.countDown latch)
                         resps (mapv #(.get ^Future %) futs)
                         st (:body (send-req c base "GET" (hub-state-url "Quảng Nam" "2025-06-20") nil))]
                     (and (every? #(and (int? (:status %)) (map? (:body %))) resps)
                          (>= (:remaining_g st) 0)
                          (<= (+ (:confirmed_g st) (:active_held_g st)) (:effective_capacity_g st)))))))
              (finally
                (.shutdown pool)
                (http/stop-server! srv)))))
        res (tc/quick-check 25 prop-http)]
    (is (:pass? res) (str "Concurrent HTTP property failed: " (pr-str res)))))

(deftest prebuilt-hub-registry-shares-same-hub-atom-and-isolates-independent-hubs
  (let [clock-s (AtomicLong. 1751241600)
        srv (http/start-server! rules {:port 0 :clock-fn #(.get clock-s)})
        base (str "http://127.0.0.1:" (:port srv))
        c (client)
        pool (Executors/newVirtualThreadPerTaskExecutor)]
    (try
      (testing "concurrent first access to a fresh hub shares one atom and enforces exact capacity"
        (let [n 32
              latch (CountDownLatch. 1)
              futs (mapv (fn [i]
                           (.submit pool ^Callable
                                    (fn []
                                      (.await latch)
                                      (post-json c base "/holds"
                                                 {:hold_id (str "first-" i) :account_id (str "acct-" i)
                                                  :vehicle "motorbike" :hub "Quảng Nam" :day "2025-06-20"
                                                  :weight_g 20000}))))
                         (range n))
              _ (.countDown latch)
              results (mapv #(.get ^Future %) futs)
              freq (frequencies (map :status results))
              st-qn (:body (send-req c base "GET" (hub-state-url "Quảng Nam" "2025-06-20") nil))]
          (is (= {201 1 409 31} freq))
          (is (= 20000 (:active_held_g st-qn)))
          (is (= 0 (:remaining_g st-qn)))))

      (testing "independent hubs remain independent after one hub is exhausted"
        (let [r-bd (post-json c base "/holds"
                              {:hold_id "indep-bd-1" :account_id "acct-bd"
                               :vehicle "motorbike" :hub "Bình Dương" :day "2025-06-20"
                               :weight_g 20000})
              st-bd (:body (send-req c base "GET" (hub-state-url "Bình Dương" "2025-06-20") nil))
              st-qn (:body (send-req c base "GET" (hub-state-url "Quảng Nam" "2025-06-20") nil))]
          (is (= 201 (:status r-bd)))
          (is (= 20000 (:active_held_g st-bd)))
          (is (= 0 (:remaining_g st-bd)))
          (is (= 20000 (:active_held_g st-qn)) "Quảng Nam state is untouched by Bình Dương booking")))
      (finally
        (.shutdown pool)
        (http/stop-server! srv)))))

(def ^:private fixed-clock (constantly 1751241600))

(defn- base-url [srv] (str "http://127.0.0.1:" (:port srv)))

(defn- hold-body [id hub weight-g]
  {:hold_id id :account_id (str "acct-" id) :vehicle "motorbike" :hub hub
   :day "2025-11-11" :weight_g weight-g})

(defn- full-assignment
  "Builds the shared table for replicas r1 and r2, assigning every registry hub to
  `replica-of`'s answer."
  [replica-of]
  {:replicas ["r1" "r2"]
   :hubs (mapv (fn [[v hub]] {:vehicle v :hub hub :replica (replica-of v hub)})
               (http/registry-hub-keys rules))})

(deftest health-is-always-served-and-metrics-are-opt-in
  (let [srv (http/start-server! rules {:port 0 :clock-fn fixed-clock})
        c (client)]
    (try
      (let [h (send-req c (base-url srv) "GET" "/health" nil)]
        (is (= 200 (:status h)))
        (is (= {:status "ok"} (:body h))))
      (is (= 404 (:status (send-req c (base-url srv) "GET" "/metrics" nil)))
          "metrics stay off unless :metrics? is true")
      (finally
        (http/stop-server! srv)))))

(deftest metrics-report-route-latency-and-hub-swap-contention
  (let [srv (http/start-server! rules {:port 0 :clock-fn fixed-clock :metrics? true})
        base (base-url srv)
        c (client)
        hub-key (keyword (str "motorbike:" (norm/normalize-name "Hồ Chí Minh")))
        pool (Executors/newVirtualThreadPerTaskExecutor)]
    (try
      (let [n 32
            latch (CountDownLatch. 1)
            futs (mapv (fn [i]
                         (.submit pool ^Callable
                                  (fn []
                                    (.await latch)
                                    (post-json c base "/holds" (hold-body (str "m-" i) "Hồ Chí Minh" 1000)))))
                       (range n))
            _ (.countDown latch)
            results (mapv #(.get ^Future %) futs)
            _ (send-req c base "GET" (hub-state-url "Hồ Chí Minh" "2025-11-11") nil)
            m (:body (send-req c base "GET" "/metrics" nil))
            holds (get-in m [:routes (keyword "POST /holds")])
            hub (get-in m [:hubs hub-key])]
        (is (= n (count (filter #(= 201 (:status %)) results))))
        (is (= n (:count holds)))
        (is (= 1 (get-in m [:routes (keyword "GET /hub-state") :count])))
        (is (<= 0 (:p50_ms holds) (:p99_ms holds) (:p999_ms holds) (:max_ms holds)))
        (is (= n (:commands hub)))
        (is (<= n (:attempts hub)) "every command makes at least one swap attempt")
        (is (= (- (:attempts hub) (:commands hub)) (:retries hub)))
        (is (nil? (get-in m [:routes (keyword "GET /metrics")])) "metrics reads are not recorded")
        (testing "DELETE returns the drained snapshot, then counting restarts from zero"
          (let [drained (:body (send-req c base "DELETE" "/metrics" nil))
                after (:body (send-req c base "GET" "/metrics" nil))]
            (is (= n (get-in drained [:routes (keyword "POST /holds") :count])))
            (is (= 0 (get-in after [:routes (keyword "POST /holds") :count])))
            (is (= 0 (get-in after [:hubs hub-key :commands]))))))
      (finally
        (.shutdown pool)
        (http/stop-server! srv)))))

(deftest assignment-table-must-cover-every-hub-exactly-once
  (let [hcm (norm/normalize-name "Hồ Chí Minh")
        table (full-assignment (fn [_ hub] (if (= hub hcm) "r1" "r2")))
        rows (:hubs table)
        problem (fn [t k] (k (ex-data (try (http/assignment-owned-hubs rules t "r1")
                                           (catch clojure.lang.ExceptionInfo e e)))))]
    (is (= #{[:vehicle/motorbike hcm]} (http/assignment-owned-hubs rules table "r1")))
    (is (= (dec (count rows)) (count (http/assignment-owned-hubs rules table "r2"))))
    (is (= #{} (http/assignment-owned-hubs rules (assoc table :replicas ["r1" "r2" "r3"]) "r3"))
        "a declared replica may own no hub and then serves only quote previews")
    (testing "a duplicated hub is an overlap, even when both rows name one replica"
      (is (seq (problem (update table :hubs conj (first rows)) :overlaps))))
    (testing "a missing hub is a gap"
      (is (seq (problem (update table :hubs (comp vec rest)) :gaps))))
    (testing "an unknown hub or an undeclared replica in a row is unknown"
      (is (seq (problem (update table :hubs conj {:vehicle "motorbike" :hub "Atlantis" :replica "r1"}) :unknown)))
      (is (seq (problem (assoc-in table [:hubs 0 :replica] "r7") :unknown))))
    (testing "a replica id missing from :replicas fails loudly"
      (is (thrown-with-msg? clojure.lang.ExceptionInfo #"not listed"
                            (http/assignment-owned-hubs rules table "r9"))))))

(deftest only-the-assigned-replica-accepts-the-last-capacity-for-a-hub
  (let [hcm (norm/normalize-name "Hồ Chí Minh")
        table (full-assignment (fn [_ hub] (if (= hub hcm) "r1" "r2")))
        srvs (mapv #(http/start-server! rules {:port 0 :clock-fn fixed-clock :assignment table :replica-id %})
                   ["r1" "r2"])
        c (client)]
    (try
      (let [[r1 r2] (map #(post-json c (base-url %2) "/holds" (hold-body (str "last-" %1) "Hồ Chí Minh" 80000))
                         ["r1" "r2"] srvs)
            state (:body (send-req c (base-url (first srvs)) "GET" (hub-state-url "Hồ Chí Minh" "2025-11-11") nil))
            other (send-req c (base-url (second srvs)) "GET" (hub-state-url "Hồ Chí Minh" "2025-11-11") nil)]
        (is (= 201 (:status r1)))
        (is (= 421 (:status r2)))
        (is (= "hub_not_owned" (get-in r2 [:body :error])))
        (is (= 421 (:status other)) "a non-owner does not report hub state it does not hold")
        (is (= 0 (:remaining_g state))))
      (finally
        (run! http/stop-server! srvs)))))

(deftest serve-arguments-keep-positional-defaults-and-parse-flags
  (is (= {:port 8080 :data-dir "../data" :metrics? false :assignment-path nil :replica-id nil :max-in-flight nil}
         (http/parse-serve-args [])))
  (is (= {:port 9001 :data-dir "d" :metrics? true :assignment-path "a.json" :replica-id "r1" :max-in-flight 32}
         (http/parse-serve-args ["9001" "d" "--metrics" "--assignment" "a.json" "--replica-id" "r1" "--max-in-flight" "32"])))
  (is (thrown? clojure.lang.ExceptionInfo (http/parse-serve-args ["--bogus"])))
  (is (thrown? clojure.lang.ExceptionInfo (http/parse-serve-args ["--max-in-flight" "0"])))
  (is (thrown? clojure.lang.ExceptionInfo (http/parse-serve-args ["--max-in-flight" "abc"])))
  (is (thrown? clojure.lang.ExceptionInfo (http/parse-serve-args ["--assignment" "a.json"]))
      "an assignment without a replica id cannot select an owned set"))

(deftest opt-in-max-in-flight-sheds-excess-preserves-health-and-releases-on-error
  (testing "invalid :max-in-flight fails loudly at handler creation"
    (is (thrown? clojure.lang.ExceptionInfo (http/make-handler rules {:max-in-flight 0})))
    (is (thrown? clojure.lang.ExceptionInfo (http/make-handler rules {:max-in-flight -3})))
    (is (thrown? clojure.lang.ExceptionInfo (http/make-handler rules {:max-in-flight 1.5})))
    (is (thrown? clojure.lang.ExceptionInfo (http/make-handler rules {:max-in-flight 2147483648}))))
  (testing "at :max-in-flight 1, a second concurrent request gets 503 while /health stays 200 and /metrics counts shed"
    (let [entered (java.util.concurrent.CountDownLatch. 1)
          release (java.util.concurrent.CountDownLatch. 1)
          blocking-clock (fn []
                           (.countDown entered)
                           (.await release 5 java.util.concurrent.TimeUnit/SECONDS)
                           1762819200)
          srv (http/start-server! rules {:port 0 :clock-fn blocking-clock :metrics? true :max-in-flight 1})
          c (client)]
      (try
        (let [first-fut (future (post-json c (base-url srv) "/holds" (hold-body "slow-1" "Hồ Chí Minh" 1000)))]
          (is (.await entered 5 java.util.concurrent.TimeUnit/SECONDS))
          (let [shed (post-json c (base-url srv) "/holds" (hold-body "shed-2" "Hồ Chí Minh" 1000))
                health (send-req c (base-url srv) "GET" "/health" nil)
                metrics (:body (send-req c (base-url srv) "GET" "/metrics" nil))]
            (is (= 503 (:status shed)))
            (is (= "overloaded" (get-in shed [:body :error])))
            (is (= 1 (get-in shed [:body :max_in_flight])))
            (is (= "volatile-in-memory" (:durability shed)))
            (is (str/starts-with? (:content-type shed) "application/json"))
            (is (= 200 (:status health)) "/health bypasses the in-flight guard")
            (is (= 1 (:shed_count metrics))))
          (.countDown release)
          (is (= 201 (:status (deref first-fut 5000 nil))))
          (is (= 409 (:status (post-json c (base-url srv) "/holds"
                                         (hold-body "over-cap" "Hồ Chí Minh" 80001)))))
          (is (= 1 (:shed_count (:body (send-req c (base-url srv) "GET" "/metrics" nil)))))
          (is (= 1 (:shed_count (:body (send-req c (base-url srv) "DELETE" "/metrics" nil)))))
          (is (= 0 (:shed_count (:body (send-req c (base-url srv) "GET" "/metrics" nil))))))
        (finally
          (.countDown release)
          (http/stop-server! srv)))))
  (testing "permit is released when the handler throws, so the next request succeeds"
    (let [calls (atom 0)
          flaky-clock (fn []
                        (if (= 1 (swap! calls inc))
                          (throw (RuntimeException. "boom"))
                          1762819200))
          srv (http/start-server! rules {:port 0 :clock-fn flaky-clock :max-in-flight 1})
          c (client)]
      (try
        (is (= 500 (:status (post-json c (base-url srv) "/holds" (hold-body "boom-1" "Hồ Chí Minh" 1000)))))
        (is (= 201 (:status (post-json c (base-url srv) "/holds" (hold-body "ok-2" "Hồ Chí Minh" 1000)))))
        (finally
          (http/stop-server! srv))))))

(defn- rules-with-truck-hub-kg
  "Returns rules loaded from a temporary copy of `../data` whose truck hub `Nam` has
  `kg` (JSON number text) on every capacity board."
  [kg]
  (let [dir (Files/createTempDirectory "cc4-hold-cap" (make-array FileAttribute 0))]
    (doseq [^java.io.File f (.listFiles (io/file "../data"))]
      (io/copy f (io/file (str dir) (.getName f))))
    (spit (io/file (str dir) "capacity.json")
          (str/replace (slurp "../data/capacity.json" :encoding "UTF-8") "\"Nam\": 100" (str "\"Nam\": " kg))
          :encoding "UTF-8")
    (data/load-rules (str dir))))

(defn- truck-hub-state [rules]
  (let [r ((http/make-handler rules {})
           {:request-method :get :uri "/hub-state"
            :query-string "vehicle=truck&hub=Nam&day=2025-06-30"
            :headers {"accept" "application/json"}})
        body (:body r)]
    [(:status r) (json/read-value (if (string? body) body (slurp body)) mapper)]))

(deftest hub-state-reports-declared-hubs-at-both-capacity-limits
  (testing "a declared hub below one gram is known and has zero grams left"
    (let [[status body] (truck-hub-state (rules-with-truck-hub-kg "0.0009"))]
      (is (= 200 status))
      (is (= [0 0] ((juxt :capacity_g :remaining_g) body)))))
  (testing "a valid signed-long capacity does not overflow at 0% overbooking"
    (let [[status body] (truck-hub-state (rules-with-truck-hub-kg "92233720368547.759"))]
      (is (= 200 status))
      (is (= 92233720368547759 (:remaining_g body)))))
  (testing "a hub absent from the board stays unknown"
    (let [r ((http/make-handler rules {})
             {:request-method :get :uri "/hub-state"
              :query-string "vehicle=truck&hub=Atlantis&day=2025-06-30"
              :headers {"accept" "application/json"}})]
      (is (= 400 (:status r))))))
