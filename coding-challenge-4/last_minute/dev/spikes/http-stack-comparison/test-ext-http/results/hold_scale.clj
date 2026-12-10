(require '[last-minute.coding-challenge-4.ext.capacity-hold :as hold])
(defn state-with [n] (reduce (fn [st i] (first (hold/apply-command st hold/default-policy 100000000
  {:op :request-hold :hold-id (str i) :account-id (str "a" i) :day "d" :weight-g 1 :now-epoch-s 0}))) (hold/empty-hub-state) (range n)))
(doseq [n [0 1000 5000 15000]]
  (let [st (state-with n) cmd {:op :request-hold :hold-id "x" :account-id "ax" :day "d" :weight-g 1 :now-epoch-s 0}]
    (dotimes [_ 2000] (hold/apply-command st hold/default-policy 100000000 cmd))
    (let [t (System/nanoTime) k 2000]
      (dotimes [_ k] (hold/apply-command st hold/default-policy 100000000 cmd))
      (println (format "holds=%5d  request-hold %.1f us/op" n (/ (- (System/nanoTime) t) 1e3 k))))))
