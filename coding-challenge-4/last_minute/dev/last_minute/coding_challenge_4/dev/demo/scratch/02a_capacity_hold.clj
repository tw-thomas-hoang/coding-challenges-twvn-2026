;; Scene 2a: capacity-hold HTTP service and 16-shop last-slot race.
;; Aliases:      -A:test:ext-http (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02a-capacity-hold), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 2 seconds (loopback Jetty 12 starts and stops inside run-demo!)
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.02a-capacity-hold
  "Scene 2a capacity-hold scratchpad illustrating ADR 0006 (state ownership vs atomicity) and ADR 0009 (where business rules live)."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.http-demo :as http-demo]
            [last-minute.coding-challenge-4.ext.http-ring :as http]
            [last-minute.coding-challenge-4.shell.data :as sdata])
  (:import [java.io ByteArrayInputStream]))

(comment
  ;; 1. RECALL: hub budget rule and HTTP API contract (http_ring.clj:419-426, capacity_hold.clj:180-245).
  ;; Acceptance Criterion 5 (hub capacity, ../README.md:91):
  ;;   "The pickup day is the first day, from the order date on, when the hub still has
  ;;    room for the chargeable weight. Count per hub and per day, in order of arrival."
  ;; Extension rule (docs/extensions/capacity-hold.md:16):
  ;;   "15-minute (900 s) hold duration, strict zero oversell
  ;;    (confirmed_g + active_held_g <= daily_cap_g), 10 active holds per account."
  ;; Endpoint 1: POST /holds (create or idempotent same-payload replay).
  '{"POST /holds"
    {:req  {:hold_id non-blank-str :vehicle "motorbike|truck" :hub non-blank-str
            :day "YYYY-MM-DD" :weight_g pos-int :account_id "optional str, default anon"}
     :resp {201 {:status "held" :hold_id str :expires_at epoch-s}
            200 {:status "booked|released (same-payload replay)" :hold_id str}
            409 {:status "expired|rejected-no-capacity|rejected-account-cap|rejected-conflict" :hold_id str}
            400 [{:error "invalid_request" :fields map}
                 {:error "invalid_vehicle|invalid_weight_g|unknown_hub_or_board|malformed_json"}]}}}
  ;; => (baseline a283444, committed in bf8b2bd) {"POST /holds" {:req {...}, :resp {201 {...}, 200 {...}, 409 {...}, 400 [...]}}}

  ;; Endpoints 2-3: POST /holds/book and POST /holds/release.
  '{"POST /holds/book"
    {:req  {:hold_id non-blank-str :vehicle "motorbike|truck" :hub non-blank-str :day "YYYY-MM-DD"}
     :resp {200 {:status "booked" :hold_id str} 404 {:status "rejected-not-found" :hold_id str}
            409 {:status "rejected-expired|rejected-released" :hold_id str}
            400 [{:error "invalid_request" :fields map} {:error "invalid_vehicle|unknown_hub_or_board|malformed_json"}]}}
    "POST /holds/release"
    {:req  {:hold_id non-blank-str :vehicle "motorbike|truck" :hub non-blank-str :day "YYYY-MM-DD"}
     :resp {200 {:status "released" :hold_id str} 404 {:status "rejected-not-found" :hold_id str}
            409 {:status "rejected-already-booked|rejected-expired" :hold_id str}
            400 [{:error "invalid_request" :fields map} {:error "invalid_vehicle|unknown_hub_or_board|malformed_json"}]}}}
  ;; => (baseline a283444, committed in bf8b2bd) {"POST /holds/book" {...}, "POST /holds/release" {...}}

  ;; Endpoints 4-6: GET /hub-state, POST /quote-preview, and GET /health.
  '{"GET /hub-state"
    {:query {:vehicle "motorbike|truck" :hub non-blank-str :day "YYYY-MM-DD"}
     :resp  {200 {:vehicle str :hub str :day str :capacity_g int :effective_capacity_g int
                  :confirmed_g int :active_held_g int :remaining_g int :durability "volatile-in-memory"}
             400 [{:error "invalid_request" :fields map} {:error "invalid_vehicle|unknown_hub_or_board|duplicate_query_param"}]}}
    "POST /quote-preview"
    {:req  {:order_id non-blank-str :created_at "YYYY-MM-DD" :from {:province str} :to {:province str}}
     :resp {200 [{:status "preview" :order_id str :lane str :total int} {:status "rejected" :order_id str :reason str}]
            400 [{:error "invalid_request" :fields map} {:error "malformed_json"}]}}
    "GET /health" {:resp {200 {:status "ok"}}}}
  ;; => (baseline a283444, committed in bf8b2bd) {"GET /hub-state" {...}, "POST /quote-preview" {...}, "GET /health" {...}}

  ;; Domain glossary for capacity holds.
  {:hub-day-budget "daily grams a hub can accept on one date (from capacity.json)"
   :held           "temporary reservation for 900 s while checkout is pending"
   :booked         "state after POST /holds/book converts a held reservation"
   :confirmed      "permanent booked grams counted against the hub-day budget"
   :expired        "a hold past expires_at; swept lazily on the next command"
   :volatile       "X-Hold-Durability: volatile-in-memory; state lives in atoms and resets on restart"}
  ;; => (baseline a283444, committed in bf8b2bd) {:hub-day-budget "...", :held "...", :booked "...", :confirmed "...", :expired "...", :volatile "..."}

  ;; 2. LOOK AT THE DATA: inspect raw ../data/capacity.json and data/ext/capacity-hold-policy.json.
  (let [mapper (json/object-mapper {:decode-key-fn true})
        raw    (json/read-value (slurp "../data/capacity.json") mapper)
        pol    (json/read-value (slurp "data/ext/capacity-hold-policy.json") mapper)
        b1     (first raw)
        b2     (second raw)
        m1     (sort (vals (:motorbike_kg_per_day b1)))]
    {:policy            pol
     :boards            (mapv :effective_from raw)
     :board-1-hubs      (count (:motorbike_kg_per_day b1))
     :board-2-hubs      (count (:motorbike_kg_per_day b2))
     :retired-on-merger (vec (sort (remove (set (keys (:motorbike_kg_per_day b2)))
                                           (keys (:motorbike_kg_per_day b1)))))
     :moto-kg-stats     {:min (first m1) :median (nth m1 (quot (count m1) 2)) :max (last m1)}})
  ;; => (baseline a283444, committed in bf8b2bd) {:policy {:hold_duration_s 900, :overbook_percent 0, :backfill_expired false, :max_active_holds_per_account 10}, :boards ["2025-06-01" "2025-07-01"], :board-1-hubs 6, :board-2-hubs 4, :retired-on-merger [:Bình Dương :Quảng Nam], :moto-kg-stats {:min 20, :median 40, :max 60}}

  ;; Inspect the exact hub and day that run-demo! races (first board, first motorbike hub).
  (let [rules (sdata/load-rules "../data")
        board (first (:boards (:capacity-index rules)))
        [hub weight-g] (first (:motorbike-g board))]
    {:effective-from (str (:effective-from board))
     :hub            hub
     :budget-g       weight-g
     :why-chosen     "first board, first motorbike hub; 16 shops each ask for the full 60,000 g"})
  ;; => (baseline a283444, committed in bf8b2bd) {:effective-from "2025-06-01", :hub "hồ chí minh", :budget-g 60000, :why-chosen "first board, first motorbike hub; 16 shops each ask for the full 60,000 g"}

  ;; Same data outside the JVM with Babashka (run from last_minute/):
  ;;   mise exec -- bb -e '(let [b (first (cheshire.core/parse-string (slurp "../data/capacity.json") true)) m (vals (:motorbike_kg_per_day b))] {:effective (:effective_from b) :hubs (count m) :min-kg (apply min m) :max-kg (apply max m)})'
  ;; => (baseline a283444, committed in bf8b2bd) {:effective "2025-06-01", :hubs 6, :min-kg 20, :max-kg 60}

  ;; 3. PICK ONE ROW: race 16 shops for the 60,000 g slot on a fresh loopback Jetty 12 server.
  ;; same data, same REPL, now the production function
  ;; Why: shows one observed 16-shop race with 1 hold, 15 rejections, and 1 booking; stops Jetty before returning.
  ;; Prediction: 1 held 201, 15 rejected-no-capacity 409, booking matches winner hold_id, 60000 -> held -> confirmed.
  (let [race   (http-demo/run-demo! "../data")
        shops  (:shops race)
        winner (first (filter #(= 201 (:status %)) shops))
        ;; juxt = combines N functions into one returning a vector of their results on the same input.
        ;;   C#: x => (x.A, x.B, x.C) tuple projection.  Go: small helper returning multiple values or a struct.
        row    (juxt :remaining_g :active_held_g :confirmed_g)]
    {:outcomes      (frequencies (map (juxt :status #(get-in % [:body :status])) shops))
     :book-matches? (and (= 200 (get-in race [:book :status]))
                         (= "booked" (get-in race [:book :body :status]))
                         (= (get-in winner [:body :hold_id]) (get-in race [:book :body :hold_id])))
     :rows-g        (mapv #(row (get race %)) [:before :held :after])})
  ;; => (baseline a283444, committed in bf8b2bd) {:outcomes {[409 "rejected-no-capacity"] 15, [201 "held"] 1}, :book-matches? true, :rows-g [[60000 0 0] [0 60000 0] [0 0 60000]]}

  ;; 4. CHANGE ONE THING: step through hold -> replay -> book -> replay-after-book -> rival shop in explicit order.
  ;; Helper for deterministic Ring handler calls (no port bind, fixed clock t=1000).
  (def post-json
    (let [mapper (json/object-mapper {:decode-key-fn true})]
      (fn [h uri body]
        (let [bs (.getBytes (json/write-value-as-string body) "UTF-8")
              r  (h {:request-method :post :uri uri
                     :headers {"content-type" "application/json"}
                     :body (ByteArrayInputStream. bs)})]
          [(:status r) (:status (json/read-value (:body r) mapper))]))))
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02a-capacity-hold/post-json

  ;; Safe to resend: creates a fresh handler each time and runs the 5 steps in strict sequential let order.
  ;; Prediction: [201 "held"], [201 "held"], [200 "booked"], [200 "booked"], [409 "rejected-no-capacity"].
  ;; constantly = returns a function that ignores args and always returns one fixed value (deterministic test clock).
  ;;   C#: () => 1000L lambda.  Go: func() int64 { return 1000 } closure.
  (let [h    (http/make-handler (sdata/load-rules "../data") {:clock-fn (constantly 1000)})
        slot {:vehicle "motorbike" :hub "Hồ Chí Minh" :day "2025-06-01"}
        r1   (post-json h "/holds" (assoc slot :hold_id "h1" :weight_g 60000))
        r2   (post-json h "/holds" (assoc slot :hold_id "h1" :weight_g 60000))
        r3   (post-json h "/holds/book" (assoc slot :hold_id "h1"))
        r4   (post-json h "/holds" (assoc slot :hold_id "h1" :weight_g 60000))
        r5   (post-json h "/holds" (assoc slot :hold_id "h2" :weight_g 1000))]
    [[:first-hold r1] [:replay-held r2] [:book r3] [:replay-booked r4] [:rival-shop r5]])
  ;; => (baseline a283444, committed in bf8b2bd) [[:first-hold [201 "held"]] [:replay-held [201 "held"]] [:book [200 "booked"]] [:replay-booked [200 "booked"]] [:rival-shop [409 "rejected-no-capacity"]]]

  ;; 5. NOT SHOWN: server commit order inside the race, optional multi-replica ownership (421), overload shedding (503), and durable disk persistence.
  )
