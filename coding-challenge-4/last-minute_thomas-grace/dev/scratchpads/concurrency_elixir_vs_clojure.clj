(ns scratchpads.concurrency-elixir-vs-clojure
  "Illustrative ownership models, not an alternative production engine.
   Comment forms use synthetic capacity and explicit dates. Requiring this file
   creates no threads, agents, mutable stores, or input/output."
  (:import [java.time LocalDate]
           [java.util.concurrent Executors]))

(defn reserve
  "A toy single-hub transition: returns [state result]. The production allocator
   also handles effective boards, hub mergers, dedup and promised dates."
  [state {:keys [id day grams]} capacity]
  (if (> grams capacity)
    [state {:id id :reason :reason/too-heavy}]
    (loop [^LocalDate pickup day]
      (let [next-g (+ (long (get state pickup 0)) (long grams))]
        (if (<= next-g capacity)
          [(assoc state pickup next-g) {:id id :pickup pickup}]
          (recur (.plusDays pickup 1)))))))

(comment
  ;; One writer owns dedup by order_id and capacity by hub-day in the shipped CLI.
  ;; A payload-changing duplicate can name another hub. Old provinces can also merge
  ;; into one pickup hub. Splitting by the input province alone breaks both cases.
  ;; The loop avoids cross-owner coordination, but dedup grows with distinct ids and
  ;; a process failure loses RAM state. Complete input replay starts from empty state.
  (let [day (LocalDate/of 2026 3 15)
        orders [{:id "first" :day day :grams 2}
                {:id "second" :day day :grams 2}
                {:id "heavy" :day day :grams 4}]
        [state results] (reduce (fn [[state out] order]
                                  (let [[next-state result] (reserve state order 3)]
                                    [next-state (conj out result)]))
                                [{} []] orders)]
    (assert (= [day (.plusDays day 1) nil] (mapv :pickup results)))
    (assert (= :reason/too-heavy (:reason (last results))))
    (assert (= {day 2 (.plusDays day 1) 2} state)))

  ;; An Elixir GenServer and a Clojure agent can each own one hub's serial changes.
  ;; The runtimes differ: Clojure agents use JVM executor threads; GenServer runs
  ;; on the Erlang virtual machine with Open Telecom Platform (OTP) supervision.
  ;; Neither in-memory mailbox is a durable log.
  ;; Independent senders have no total order. A sequencer must restore intake order
  ;; after parallel pricing, even when each mailbox is first-in, first-out (FIFO).
  ;; A hot hub still serializes, and a retry between dedup and allocation needs an
  ;; idempotent allocation id. Supervision alone cannot restore committed counters.
  ;; This explicit example owns and shuts down its executor; it does not change the
  ;; global agent pools or leave a background service running after evaluation.
  (let [executor (Executors/newFixedThreadPool 2)
        day (LocalDate/of 2026 3 15)
        hubs {:alpha (agent {}) :beta (agent {})}
        submit (fn [hub order]
                 (let [reply (promise)]
                   (send-via executor (get hubs hub)
                             (fn [state]
                               (let [[next-state result] (reserve state order 3)]
                                 (deliver reply result)
                                 next-state)))
                   reply))]
    (try
      (let [first-reply (submit :alpha {:id "a1" :day day :grams 2})
            second-reply (submit :alpha {:id "a2" :day day :grams 2})
            other-reply (submit :beta {:id "b1" :day day :grams 2})]
        (assert (= day (:pickup (deref first-reply 2000 ::timeout))))
        (assert (= (.plusDays day 1) (:pickup (deref second-reply 2000 ::timeout))))
        (assert (= day (:pickup (deref other-reply 2000 ::timeout)))))
      (finally (.shutdownNow executor))))

  ;; Partitioned streams put the missing recovery mechanisms into the design.
  ;; A durable intake sequence defines arrival order. A dedup partition reserves
  ;; each id and coalesces pending duplicates. First copies pass to parallel pricing,
  ;; then rekey by the vehicle and post-merger hub. Watermarks must prove no earlier
  ;; order can still reach a hub before its allocator applies the next one.
  ;;
  ;; Each allocator commits its counter, allocation-by-id record, output and input
  ;; position atomically in its own state/log boundary. Dedup finalization has the
  ;; same obligation. Redelivery replays a saved result rather than reserving twice.
  ;; A broker setting alone does not make these two owners one transaction.
  ;;
  ;; The trade is recovery and multi-machine state ownership for operational cost,
  ;; hot-partition limits and watermark waits. No throughput, storage-size or
  ;; exactly-once claim follows from this toy example. The CLI keeps one writer;
  ;; README's 20M design is proposed, not implemented or benchmarked.
  )
