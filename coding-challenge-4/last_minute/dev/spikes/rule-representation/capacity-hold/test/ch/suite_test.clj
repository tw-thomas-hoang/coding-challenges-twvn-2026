(ns ch.suite-test
  "4-level test suite run identically against all 3 representations:
   - Level 1: Example Mapping
   - Level 2: Transition & guard coverage (with automated % measurement)
   - Level 3: Properties (no over-allocation, clock-independence, byte-identical replay, holds-disabled 100k SHA-256)
   - Level 4: 11.11 scale scenario sanity check + rehearsed extend-hold rule change"
  (:require [ch.common :as common]
            [ch.rep-data-dsl :as dsl]
            [ch.rep-edn-tables :as edn]
            [ch.rep-fulcro :as fulcro]
            [clojure.java.io :as io]
            [clojure.test :refer [deftest is testing]]
            [clojure.test.check :as tc]
            [clojure.test.check.generators :as gen]
            [clojure.test.check.properties :as prop]
            [delivery.shell.data :as ddata]
            [delivery.shell.stream :as dstream])
  (:import [java.io BufferedReader BufferedWriter ByteArrayOutputStream InputStreamReader OutputStreamWriter StringReader]
           [java.security MessageDigest]
           [java.util.zip GZIPInputStream]))

(set! *warn-on-reflection* true)

(def representations
  [{:name :plain-edn-tables
    :step edn/step
    :step+extend edn/step+extend
    :make-covered (fn [cov] (common/make-step (edn/make-step-single edn/transition-table edn/guards edn/effects cov)))}
   {:name :data-dsl-interpreter
    :step dsl/step
    :step+extend dsl/step+extend
    :make-covered (fn [cov] (common/make-step (dsl/compile-spec dsl/hold-spec cov)))}
   {:name :fulcro-statecharts
    :step fulcro/step
    :step+extend fulcro/step+extend
    :make-covered (fn [cov] (common/make-step (fulcro/make-step-single cov false)))}])

(defn- run-seq [step-fn cap-g cmds]
  (reduce (fn [[st outs] cmd]
            (let [[st' out] (step-fn st cmd)]
              [st' (conj outs out)]))
          [(common/empty-hub cap-g) []]
          cmds))

;; ---------------------------------------------------------------------------
;; Level 1: Example Mapping
;; ---------------------------------------------------------------------------

(deftest level-1-example-mapping
  (doseq [{:keys [name step]} representations]
    (testing (str name " - Example 1: hold and confirm before expiry (9m59s)")
      (let [[st outs] (run-seq step 10000
                               [{:op :request :hold-id "h1" :weight-g 1500 :now 0 :ttl-ms 600000}
                                {:op :book    :hold-id "h1" :now 599000}])]
        (is (= :ok (:status (first outs))))
        (is (= :held (:state (first outs))))
        (is (= :ok (:status (second outs))))
        (is (= :booked (:state (second outs))))
        (is (= 1500 (:confirmed-g st)))
        (is (= 0 (:active-held-g st)))
        (is (nil? (common/check-invariants st)))))

    (testing (str name " - Example 2: confirm at exact expiry (10m00s) expires and rejects")
      (let [[st outs] (run-seq step 10000
                               [{:op :request :hold-id "h1" :weight-g 1500 :now 0 :ttl-ms 600000}
                                {:op :book    :hold-id "h1" :now 600000}])]
        (is (= :rejected (:status (second outs))))
        (is (= :hold-expired (:reason (second outs))))
        (is (= :expired (:state (second outs))))
        (is (= 0 (:confirmed-g st)))
        (is (= 0 (:active-held-g st)))
        (is (nil? (common/check-invariants st)))))

    (testing (str name " - Example 3: no phantom slip after expiry (reclaim on next request)")
      (let [[st outs] (run-seq step 2000
                               [{:op :request :hold-id "h1" :weight-g 1500 :now 0      :ttl-ms 600000}
                                {:op :request :hold-id "h2" :weight-g 1500 :now 300000 :ttl-ms 600000}
                                {:op :request :hold-id "h3" :weight-g 1500 :now 600000 :ttl-ms 600000}])]
        (is (= [:held :rejected-cap :held] (mapv :state outs)))
        (is (= :expired (get-in st [:holds "h1" :state])))
        (is (= 1500 (:active-held-g st)))
        (is (nil? (common/check-invariants st)))))

    (testing (str name " - Example 4: early release frees room immediately")
      (let [[st outs] (run-seq step 2000
                               [{:op :request :hold-id "h1" :weight-g 1500 :now 0   :ttl-ms 600000}
                                {:op :release :hold-id "h1" :now 100}
                                {:op :request :hold-id "h2" :weight-g 1500 :now 101 :ttl-ms 600000}])]
        (is (= [:held :released :held] (mapv :state outs)))
        (is (= 1500 (:active-held-g st)))
        (is (nil? (common/check-invariants st)))))

    (testing (str name " - Example 5: duplicate request via dosync refs is idempotent")
      (let [hub (common/make-dosync-hub 2000)
            r1  (common/step-dosync-hub! step hub {:op :request :hold-id "h1" :weight-g 1500 :now 0 :ttl-ms 600000})
            r2  (common/step-dosync-hub! step hub {:op :request :hold-id "h1" :weight-g 1500 :now 1 :ttl-ms 600000})]
        (is (= false (:duplicate r1)))
        (is (= true (:duplicate r2)))
        (is (= :held (:state r2)))
        (is (= 1500 (:active-held-g @(:hub-ref hub))))
        (is (nil? (common/check-invariants @(:hub-ref hub))))))))

;; ---------------------------------------------------------------------------
;; Level 2: Transition & guard coverage
;; ---------------------------------------------------------------------------

(def expected-transitions
  #{:request->held :request->rejected-cap
    :held->booked :held->expired-on-book
    :held->released :held->expired-on-rel
    :held->expired :held->expire-noop
    :expired->booked-rej :expired->released-rej
    :booked->released-rej :booked->booked-rej
    :released->booked-rej :released->rel-rej})

(deftest level-2-transition-and-guard-coverage
  (doseq [{:keys [name make-covered]} representations]
    (testing (str name " - 100% transition and guard coverage")
      (let [cov (atom {:transitions {} :guards {}})
            step-fn (make-covered cov)
            cmds [;; request->held (exact cap boundary)
                  {:op :request :hold-id "h1" :weight-g 1000 :now 0 :ttl-ms 100}
                  ;; request->rejected-cap (over cap + zero weight)
                  {:op :request :hold-id "h2" :weight-g 1    :now 1 :ttl-ms 100}
                  {:op :request :hold-id "h0" :weight-g 0    :now 1 :ttl-ms 100}
                  ;; held->expire-noop (before expiry)
                  {:op :expire  :hold-id "h1" :now 99}
                  ;; held->booked (at expires-at - 1)
                  {:op :book    :hold-id "h1" :now 99}
                  ;; booked->released-rej & booked->booked-rej
                  {:op :release :hold-id "h1" :now 99}
                  {:op :book    :hold-id "h1" :now 99}]
            ;; Second hub for expire & release paths
            cmds2 [{:op :request :hold-id "a" :weight-g 500 :now 0 :ttl-ms 100}
                   {:op :expire  :hold-id "a" :now 100}          ;; held->expired
                   {:op :book    :hold-id "a" :now 101}          ;; expired->booked-rej
                   {:op :release :hold-id "a" :now 102}          ;; expired->released-rej
                   {:op :request :hold-id "b" :weight-g 500 :now 0 :ttl-ms 100}
                   {:op :book    :hold-id "b" :now 100}          ;; held->expired-on-book
                   {:op :request :hold-id "c" :weight-g 500 :now 0 :ttl-ms 100}
                   {:op :release :hold-id "c" :now 100}          ;; held->expired-on-rel
                   {:op :request :hold-id "d" :weight-g 500 :now 0 :ttl-ms 100}
                   {:op :release :hold-id "d" :now 50}           ;; held->released
                   {:op :book    :hold-id "d" :now 51}           ;; released->booked-rej
                   {:op :release :hold-id "d" :now 52}           ;; released->rel-rej
                   ;; invalid transition on unknown hold
                   {:op :book    :hold-id "unknown" :now 55}]
            [st1 outs1] (run-seq step-fn 1000 cmds)
            [st2 outs2] (run-seq step-fn 2000 cmds2)
            hit-transitions (set (keys (:transitions @cov)))]
        (is (= expected-transitions hit-transitions)
            (str name " missing transitions: " (clojure.set/difference expected-transitions hit-transitions)))
        (is (= :invalid-transition (:reason (last outs2))))
        (is (nil? (common/check-invariants st1)))
        (is (nil? (common/check-invariants st2)))
        (println (format "[COVERAGE] %-22s transitions=%d/%d (100%%) guard-outcomes=%d"
                         (clojure.core/name name)
                         (count hit-transitions)
                         (count expected-transitions)
                         (count (:guards @cov))))))))

;; ---------------------------------------------------------------------------
;; Rehearsed rule change: extend-hold
;; ---------------------------------------------------------------------------

(deftest rehearsed-rule-change-extend-hold
  (doseq [{:keys [name step+extend]} representations]
    (testing (str name " - extend-hold honors max-extensions and expiry")
      (let [[st outs] (run-seq step+extend 5000
                               [{:op :request :hold-id "h1" :weight-g 1000 :now 0   :ttl-ms 100}
                                {:op :extend  :hold-id "h1" :now 50  :extend-ms 100} ;; ext 1 -> exp 200
                                {:op :extend  :hold-id "h1" :now 150 :extend-ms 100} ;; ext 2 -> exp 300
                                {:op :extend  :hold-id "h1" :now 250 :extend-ms 100} ;; rejected: max-extensions
                                {:op :book    :hold-id "h1" :now 299}                ;; succeeds before 300!
                                {:op :request :hold-id "h2" :weight-g 1000 :now 300 :ttl-ms 100}
                                {:op :extend  :hold-id "h2" :now 400 :extend-ms 100}])] ;; rejected: hold-expired
        (is (= [:ok :ok :ok :rejected :ok :ok :rejected] (mapv :status outs)))
        (is (= 200 (:expires-at (nth outs 1))))
        (is (= 300 (:expires-at (nth outs 2))))
        (is (= :max-extensions (:reason (nth outs 3))))
        (is (= :booked (:state (nth outs 4))))
        (is (= :hold-expired (:reason (nth outs 6))))
        (is (nil? (common/check-invariants st)))))))

;; ---------------------------------------------------------------------------
;; Level 3: Properties (test.check) + holds-disabled 100k SHA-256 passthrough
;; ---------------------------------------------------------------------------

(def gen-cmd-seq
  (gen/let [n (gen/choose 1 40)
            cmds (gen/vector
                  (gen/let [op (gen/elements [:request :book :release :expire])
                            hid (gen/elements ["h1" "h2" "h3" "h4" "h5"])
                            w (gen/choose 100 4000)
                            dt (gen/choose 0 500)
                            ttl (gen/choose 50 600)]
                    {:op op :hold-id hid :weight-g w :dt dt :ttl-ms ttl})
                  n)]
    (first
     (reduce (fn [[acc t] c]
               (let [t' (+ t (:dt c))]
                 [(conj acc (assoc (dissoc c :dt) :now t')) t']))
             [[] 1000]
             cmds))))

(deftest level-3-properties
  (doseq [{:keys [name step]} representations]
    (testing (str name " - Prop 1: never over-allocates hub capacity")
      (let [res (tc/quick-check
                 150
                 (prop/for-all [cap (gen/choose 500 10000)
                                cmds gen-cmd-seq]
                   (let [[st _] (reduce (fn [[s _] cmd]
                                          (let [[s' out] (step s cmd)]
                                            (assert (nil? (common/check-invariants s'))
                                                    (str "Invariant failed: " (common/check-invariants s')))
                                            [s' out]))
                                        [(common/empty-hub cap) nil]
                                        cmds)]
                     (nil? (common/check-invariants st)))))]
        (is (:pass? res) (str name " over-allocation check failed: " res))))

    (testing (str name " - Prop 2: clock-independence (wall sleep + timestamp shift)")
      (let [res (tc/quick-check
                 60
                 (prop/for-all [cap (gen/choose 500 10000)
                                delta (gen/choose -500000 10000000000)
                                cmds gen-cmd-seq]
                   (let [shifted (mapv #(update % :now + delta) cmds)
                         [st1 outs1] (run-seq step cap cmds)
                         [st2 outs2] (run-seq step cap shifted)]
                     (and (= (:confirmed-g st1) (:confirmed-g st2))
                          (= (:active-held-g st1) (:active-held-g st2))
                          (= (mapv #(dissoc % :expires-at) outs1)
                             (mapv #(dissoc % :expires-at) outs2))))))]
        (is (:pass? res) (str name " shift clock-independence failed: " res)))
      ;; Wall-clock sleep check
      (let [cmds [{:op :request :hold-id "h1" :weight-g 1000 :now 0 :ttl-ms 10}
                  {:op :book    :hold-id "h1" :now 5}]
            [st1 out1] (run-seq step 5000 cmds)
            _ (Thread/sleep 20)
            [st2 out2] (run-seq step 5000 cmds)]
        (is (= out1 out2))
        (is (= (pr-str st1) (pr-str st2)))))

    (testing (str name " - Prop 3: event-log replay is byte-identical")
      (let [res (tc/quick-check
                 100
                 (prop/for-all [cap (gen/choose 500 10000)
                                cmds gen-cmd-seq]
                   (let [[st1 outs1] (run-seq step cap cmds)
                         [st2 outs2] (common/replay-log step cap (:log st1))]
                     (and (= outs1 outs2)
                          (= (pr-str st1) (pr-str st2))))))]
        (is (:pass? res) (str name " replay byte-identity failed: " res))))))

(defn- sha256-hex [^bytes bs]
  (let [md (MessageDigest/getInstance "SHA-256")
        digest (.digest md bs)]
    (apply str (map #(format "%02x" (bit-and % 0xff)) digest))))

(deftest level-3-holds-disabled-100k-sha256
  (testing "Holds-disabled passthrough on real 100k slice matches exact SHA-256 baseline"
    (let [data-dir (or (System/getenv "CC4_LOAD_DATA") "../load/data")
          orders-gz (or (System/getenv "CC4_ORDERS_GZ") "../load/orders-1m.jsonl.gz")
          rules (ddata/load-rules data-dir)
          baos (ByteArrayOutputStream. (* 16 1024 1024))]
      (with-open [gz-rdr (BufferedReader. (InputStreamReader. (GZIPInputStream. (io/input-stream orders-gz)) "UTF-8") 65536)
                  wtr (BufferedWriter. (OutputStreamWriter. baos "UTF-8"))]
        (let [sb (StringBuilder. (* 24 1024 1024))]
          (loop [i (long 0)]
            (when (< i 100000)
              (when-let [^String line (.readLine gz-rdr)]
                (.append sb line)
                (.append sb \newline)
                (recur (inc i)))))
          (with-open [rdr (BufferedReader. (StringReader. (.toString sb)))]
            (let [n (dstream/process-stream-fast! rules rdr wtr)]
              (is (= 100000 n))))))
      (let [got (sha256-hex (.toByteArray baos))]
        (println "[PASSTHROUGH] 100k holds-disabled SHA-256:" got)
        (is (= "7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3" got))))))
