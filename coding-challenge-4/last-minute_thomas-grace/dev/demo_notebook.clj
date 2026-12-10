(ns demo-notebook
  "Optional REPL walkthrough for Demo Day (works with Clerk or Portal via tap>)."
  (:require [delivery.core.normalize :as norm]
            [delivery.core.trace :as trace]
            [delivery.shell.data :as data]))

(def rules (data/load-rules "../data"))

(def demo-orders
  "Five non-happy-path scenarios:
   1. Pre-merger order filling Bình Dương motorbike hub
   2. Merger-crossing hub slip (2025-06-30 Bình Dương -> 2025-07-01 Hồ Chí Minh)
   3. Duplicate with changed payload (replays order-0017 with duplicate=true)
   4. Indirect road route (Bình Phước -> Bình Dương -> Đồng Nai = 110 km < direct 120 km)
   5. Rejection (NO_ROUTE from Phú Quốc, An Giang -> Sài Gòn, Hồ Chí Minh)"
  [{:order_id "demo-fill" :created_at "2025-06-30" :weight_g 15000
    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
    :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
   {:order_id "demo-merger-slip" :created_at "2025-06-30" :weight_g 15000
    :from {:ward "Phú Cường" :district "Thủ Dầu Một" :province "Bình Dương"}
    :to {:ward "Lái Thiêu" :district "Thuận An" :province "Bình Dương"}}
   {:order_id "demo-merger-slip" :created_at "2025-06-30" :weight_g 99999
    :from {:ward "Bến Nghé" :district "Quận 1" :province "Hồ Chí Minh"}
    :to {:ward "Hoàn Kiếm" :district "Hoàn Kiếm" :province "Hà Nội"}}
   {:order_id "demo-indirect-route" :created_at "2025-09-08" :weight_g 1000
    :from {:ward "Bình Phước" :province "Đồng Nai"}
    :to {:ward "Trấn Biên" :province "Đồng Nai"}}
   {:order_id "demo-no-route" :created_at "2025-09-08" :weight_g 1000
    :from {:ward "Phú Quốc" :province "An Giang"}
    :to {:ward "Sài Gòn" :province "Hồ Chí Minh"}}])

(def explained
  "The five scenarios above, each crossed through the parse boundary once, then explained."
  (trace/explain-orders rules (mapv norm/parse-order demo-orders)))

(comment
  ;; Portal interactive inspection:
  (require '[portal.api :as p])
  (def p (p/open))
  (add-tap #'p/submit)
  (trace/tap-traces! explained)

  ;; Clerk tap inspector:
  (require '[nextjournal.clerk :as clerk]
           '[nextjournal.clerk.tap :as ctap])
  (clerk/serve! {:browse? true})
  (clerk/show! 'nextjournal.clerk.tap)
  (trace/tap-traces! explained))
