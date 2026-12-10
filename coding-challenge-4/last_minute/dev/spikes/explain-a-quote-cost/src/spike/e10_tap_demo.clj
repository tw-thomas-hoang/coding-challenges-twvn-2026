(ns spike.e10-tap-demo
  (:require [spike.engine-e10 :as eng]))

(defn -main [& [mode]]
  (let [rules (eng/load-rules "../../../../data")
        sample [{:order_id "tap-1" :created_at "2025-06-30" :weight_g 1500
                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                 :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
                {:order_id "tap-1" :created_at "2025-06-30" :weight_g 9999
                 :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
                 :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}]
        explained (eng/explain-orders rules sample)]
    (case mode
      "clerk"
      (do
        (require 'nextjournal.clerk.tap)
        (let [taps-var (resolve 'nextjournal.clerk.tap/taps)]
          (eng/tap-traces! explained)
          (Thread/sleep 200)
          (println "Clerk nextjournal.clerk.tap/taps captured count:" (count @@taps-var))
          (println "First tapped item meta:" (meta (first @@taps-var)))))

      "tap-drop"
      (let [slow-tap (fn [_] (Thread/sleep 2))
            _ (add-tap slow-tap)
            results (mapv (fn [i] (tap> {:i i})) (range 2000))
            accepted (count (filter true? results))
            dropped (count (filter false? results))]
        (remove-tap slow-tap)
        (println "tap> 2000 rapid items with 2ms consumer -> accepted:" accepted "dropped:" dropped))

      "portal-check"
      (do
        (require 'portal.api)
        (println "Portal loaded cleanly: portal.api/submit =" (resolve 'portal.api/submit))
        (let [rec (atom [])]
          (add-tap (fn [x] (swap! rec conj x)))
          (eng/tap-traces! explained)
          (Thread/sleep 100)
          (println "Portal-annotated tap count:" (count @rec)
                   "| viewer metas:" (mapv (comp :portal.viewer/default meta) @rec)))))
    (shutdown-agents)))
