(ns last-minute.coding-challenge-4.ext-capacity-hold-and-http-test
  "Pure tests and test.check stateful property tests for the post-baseline capacity-hold
  state machine and standalone WAL replay. Live Jetty 12 HTTP contract, adversarial, and
  concurrent property tests run via `mise exec -- bb test:http`."
  (:require [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [last-minute.coding-challenge-4.ext.capacity-hold :as hold])
  (:import [java.nio.file Files]
           [java.nio.file.attribute FileAttribute]))

(deftest capacity-hold-state-machine-enforces-explicit-expiry-idempotent-release-and-wal-replay
  (let [policy hold/default-policy
        hub-cap-g 20000
        t0 1751241600]
    (testing "creating, expiring by explicit request time, booking, and replaying through WAL yield identical state"
      (let [s0 (hold/empty-hub-state)
            [s1 r1] (hold/apply-command s0 policy hub-cap-g
                                        {:op :request-hold :hold-id "h1" :account-id "shop-a"
                                         :day "2025-06-30" :weight-g 15000 :now-epoch-s t0})
            [s2 r2] (hold/apply-command s1 policy hub-cap-g
                                        {:op :request-hold :hold-id "h2" :account-id "shop-b"
                                         :day "2025-06-30" :weight-g 10000 :now-epoch-s (+ t0 10)})
            t-after (+ t0 (:hold-duration-s policy) 1)
            [s3 r3] (hold/apply-command s2 policy hub-cap-g
                                        {:op :request-hold :hold-id "h2" :account-id "shop-b"
                                         :day "2025-06-30" :weight-g 10000 :now-epoch-s t-after})
            [s4 r4] (hold/apply-command s3 policy hub-cap-g
                                        {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 5)})
            [s5 r5] (hold/apply-command s4 policy hub-cap-g
                                        {:op :book-hold :hold-id "h2" :now-epoch-s (+ t-after 6)})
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

(def ^:private gen-hold-cmd
  (gen/hash-map
   :op (gen/elements [:request-hold :book-hold :release-hold])
   :hold-id (gen/elements ["h1" "h2" "h3" "h4" "h5" "" nil])
   :account-id (gen/elements ["shop-a" "shop-b" "shop-c"])
   :day (gen/elements ["2025-06-20" "2025-06-21" "+02025-06-20" "2025-02-30"])
   :weight-g (gen/elements [5000 10000 20000 -100 Long/MAX_VALUE])
   :now-epoch-s (gen/choose 1751241000 1751244000)))

(deftest capacity-hold-property-invariants-hold-under-adversarial-command-traces
  (let [policy hold/default-policy
        cap 20000
        prop-check
        (prop/for-all [cmds (gen/vector gen-hold-cmd 1 40)]
          (let [run-once (fn []
                           (reduce
                            (fn [{:keys [st ok?]} cmd]
                              (let [[st' _] (hold/apply-command st policy cap cmd)
                                    hw (or (:high-water-s st') 0)
                                    days (into (set (keys (:confirmed st'))) (keys (:active-by-day st')))
                                    no-over? (every? (fn [d]
                                                       (<= (+ (hold/confirmed-weight-g st' d)
                                                              (hold/active-held-weight-g st' d hw))
                                                           cap))
                                                     days)
                                    brute-by-day (reduce-kv
                                                  (fn [m _ h]
                                                    (if (= :held (:status h))
                                                      (update m (:day h) (fnil + 0) (long (:weight-g h)))
                                                      m))
                                                  {}
                                                  (:holds st'))]
                                {:st st'
                                 :ok? (and ok? no-over? (= brute-by-day (:active-by-day st')))}))
                            {:st (hold/empty-hub-state) :ok? true}
                            cmds))
                r1 (run-once)
                r2 (run-once)]
            (and (:ok? r1) (= (:st r1) (:st r2)))))
        res (tc/quick-check 150 prop-check)]
    (is (:pass? res) (str "Property failed: " (pr-str res)))))

(deftest effective-capacity-keeps-every-signed-long-capacity
  ;; 92233720368547.759 kg is a valid board value; times 100 it exceeds Long/MAX_VALUE.
  (let [cap-g 92233720368547759]
    (is (= cap-g (hold/effective-cap-g {} cap-g)))
    (is (= cap-g (hold/effective-cap-g {:overbook-percent 0} cap-g)))
    (is (= Long/MAX_VALUE (hold/effective-cap-g {:overbook-percent 10} Long/MAX_VALUE))))
  (is (= 1100 (hold/effective-cap-g {:overbook-percent 10} 1000)))
  (is (= 1098 (hold/effective-cap-g {:overbook-percent 10} 999))))
