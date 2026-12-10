(ns last-minute.coding-challenge-4.ext-capacity-hold-and-http-test
  "Descriptive tests for the post-baseline capacity-hold state machine, standalone WAL replay,
  and embedded HTTP server (concurrent last-room race, read freshness, and input validation).
  Sequential preview/booking workload timing runs separately via `bb ext:demo`."
  (:require [clojure.test :refer [deftest is testing]]
            [jsonista.core :as jsonista]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold]
            [last-minute.coding-challenge-4.ext.http-server :as http]
            [last-minute.coding-challenge-4.shell.data :as data])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse$BodyHandlers]
           [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(def ^:private sample-rules (data/load-rules "../data"))
(def ^:private mapper (jsonista/object-mapper {:decode-key-fn true}))

(deftest capacity-hold-state-machine-enforces-explicit-expiry-idempotent-release-and-wal-replay
  (let [policy hold/default-policy
        hub-cap-g 20000
        t0 1751241600]
    (testing "creating, expiring by explicit request time, booking, and replaying through WAL yield identical state"
      (let [s0 (hold/empty-hub-state)
            [s1 r1] (hold/apply-command s0 policy hub-cap-g
                                        {:op :request-hold :hold-id "h1" :account-id "shop-a"
                                         :day "2025-06-30" :weight-g 15000 :now-epoch-s t0})
            ;; Second 10 kg hold at t0+10 exceeds 20 kg cap -> rejected
            [s2 r2] (hold/apply-command s1 policy hub-cap-g
                                        {:op :request-hold :hold-id "h2" :account-id "shop-b"
                                         :day "2025-06-30" :weight-g 10000 :now-epoch-s (+ t0 10)})
            ;; After hold-duration-s (900s), h1 has expired without any background sweeper -> h2 now succeeds
            t-after (+ t0 (:hold-duration-s policy) 1)
            [s3 r3] (hold/apply-command s2 policy hub-cap-g
                                        {:op :request-hold :hold-id "h2" :account-id "shop-b"
                                         :day "2025-06-30" :weight-g 10000 :now-epoch-s t-after})
            [s4 r4] (hold/apply-command s3 policy hub-cap-g
                                        {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 5)})
            ;; Idempotent repeat booking returns :booked without double-counting weight
            [s5 r5] (hold/apply-command s4 policy hub-cap-g
                                        {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 6)})
            ;; Create and release h3 twice -> idempotent release, and re-requesting h3 reports :released
            [s6 r6] (hold/apply-command s5 policy hub-cap-g
                                        {:op :request-hold :hold-id "h3" :account-id "shop-c"
                                         :day "2025-06-30" :weight-g 5000 :now-epoch-s (+ t-after 7)})
            [s7 r7] (hold/apply-command s6 policy hub-cap-g
                                        {:op :release-hold :hold-id "h3" :now-epoch-s (+ t-after 8)})
            [s8 r8] (hold/apply-command s7 policy hub-cap-g
                                        {:op :release-hold :hold-id "h3" :now-epoch-s (+ t-after 9)})
            [_ r9] (hold/apply-command s8 policy hub-cap-g
                                       {:op :request-hold :hold-id "h3" :account-id "shop-c"
                                        :day "2025-06-30" :weight-g 5000 :now-epoch-s (+ t-after 10)})
            wal-file (.toFile (Files/createTempFile "cc4-wal-test-" ".edn" (make-array FileAttribute 0)))]
        (try
          (is (= :held (:status r1)))
          (is (= :rejected-no-capacity (:status r2)))
          (is (= :held (:status r3)))
          (is (= :booked (:status r4)))
          (is (= :booked (:status r5)))
          (is (= :held (:status r6)))
          (is (= :released (:status r7)))
          (is (= :released (:status r8)))
          (is (= :released (:status r9)))
          (is (= 10000 (hold/confirmed-weight-g s8 "2025-06-30")))
          (is (= 0 (hold/active-held-weight-g s8 "2025-06-30" (+ t-after 10))))
          ;; Replay WAL from disk and verify identical state
          (let [cmds [{:op :request-hold :hold-id "h1" :account-id "shop-a" :day "2025-06-30" :weight-g 15000 :now-epoch-s t0}
                      {:op :request-hold :hold-id "h2" :account-id "shop-b" :day "2025-06-30" :weight-g 10000 :now-epoch-s (+ t0 10)}
                      {:op :request-hold :hold-id "h2" :account-id "shop-b" :day "2025-06-30" :weight-g 10000 :now-epoch-s t-after}
                      {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 5)}
                      {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 6)}
                      {:op :request-hold :hold-id "h3" :account-id "shop-c" :day "2025-06-30" :weight-g 5000 :now-epoch-s (+ t-after 7)}
                      {:op :release-hold :hold-id "h3" :now-epoch-s (+ t-after 8)}
                      {:op :release-hold :hold-id "h3" :now-epoch-s (+ t-after 9)}]]
            (doseq [c cmds]
              (hold/append-wal! wal-file c))
            (let [replayed (hold/replay-wal wal-file policy hub-cap-g)]
              (is (= s8 replayed))))
          (finally
            (.delete wal-file)))))))

(defn- http-post [^HttpClient client ^String url body-map]
  (let [req (-> (HttpRequest/newBuilder (URI/create url))
                (.header "Content-Type" "application/json")
                (.POST (HttpRequest$BodyPublishers/ofString (jsonista/write-value-as-string body-map)))
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body (jsonista/read-value (.body resp) mapper)}))

(defn- http-get [^HttpClient client ^String url]
  (let [req (-> (HttpRequest/newBuilder (URI/create url))
                (.GET)
                (.build))
        resp (.send client req (HttpResponse$BodyHandlers/ofString))]
    {:status (.statusCode resp)
     :body (jsonista/read-value (.body resp) mapper)}))

(deftest http-server-prevents-oversell-in-concurrent-last-room-race-and-serves-fresh-reads
  (let [srv (http/start-server! sample-rules {:port 0})
        base-url (str "http://127.0.0.1:" (:port srv))
        client (HttpClient/newHttpClient)
        t0 1751241600]
    (try
      (testing "sixteen concurrent shops racing for the last 20 kg slot on Binh Duong produce exactly one winner and zero oversell"
        (let [start-latch (java.util.concurrent.CountDownLatch. 1)
              futs (mapv (fn [i]
                           (future
                             (.await start-latch)
                             (http-post client (str base-url "/holds")
                                        {:hold_id (str "race-" i)
                                         :account_id (str "shop-" i)
                                         :vehicle "motorbike"
                                         :hub "Bình Dương"
                                         :day "2025-06-30"
                                         :weight_g 20000
                                         :now_epoch_s t0})))
                         (range 16))
              _ (.countDown start-latch)
              results (mapv deref futs)
              winners (filter #(= 201 (:status %)) results)
              conflicts (filter #(= 409 (:status %)) results)]
          (is (= 1 (count winners)))
          (is (= 15 (count conflicts)))

          (testing "read-after-write freshness immediately observes zero remaining room after the winning hold"
            (let [state-res (http-get client (str base-url "/hub-state?vehicle=motorbike&hub=B%C3%ACnh%20D%C6%B0%C6%A1ng&day=2025-06-30&now_epoch_s=" t0))]
              (is (= 200 (:status state-res)))
              (is (= 20000 (:active_held_g (:body state-res))))
              (is (= 0 (:remaining_g (:body state-res))))))

          (testing "booking the winning hold transfers weight to confirmed_g and keeps remaining_g at zero"
            (let [winner-id (:hold_id (:body (first winners)))
                  book-res (http-post client (str base-url "/holds/book")
                                      {:hold_id winner-id
                                       :vehicle "motorbike"
                                       :hub "Bình Dương"
                                       :day "2025-06-30"
                                       :now_epoch_s (+ t0 5)})
                  state-res (http-get client (str base-url "/hub-state?vehicle=motorbike&hub=B%C3%ACnh%20D%C6%B0%C6%A1ng&day=2025-06-30&now_epoch_s=" (+ t0 5)))]
              (is (= 200 (:status book-res)))
              (is (= 20000 (:confirmed_g (:body state-res))))
              (is (= 0 (:active_held_g (:body state-res))))
              (is (= 0 (:remaining_g (:body state-res))))))

          (testing "invalid weight or unknown vehicle returns 400 Bad Request"
            (let [bad-weight (http-post client (str base-url "/holds")
                                        {:hold_id "bad-w" :account_id "shop-x" :vehicle "motorbike"
                                         :hub "Bình Dương" :day "2025-06-30" :weight_g -500 :now_epoch_s t0})
                  bad-veh (http-post client (str base-url "/holds")
                                     {:hold_id "bad-v" :account_id "shop-x" :vehicle "drone"
                                      :hub "Bình Dương" :day "2025-06-30" :weight_g 1000 :now_epoch_s t0})]
              (is (= 400 (:status bad-weight)))
              (is (= 400 (:status bad-veh)))))))
      (finally
        (http/stop-server! srv)))))
