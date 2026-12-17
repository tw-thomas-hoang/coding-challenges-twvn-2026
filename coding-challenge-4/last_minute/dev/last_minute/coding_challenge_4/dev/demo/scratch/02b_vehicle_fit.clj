;; Scene 2b: dated vehicle-fit gate and city truck-ban windows.
;; Aliases:      -A:test (or -A:test:ext-http:ext-routing)
;; Working dir:  coding-challenge-4/last_minute
;; How to run:   In Cursive, Load File in REPL (or switch to last-minute.coding-challenge-4.dev.demo.scratch.02b-vehicle-fit), then
;;               evaluate each form inside (comment ...) one at a time. The comment
;;               block itself evaluates to nil.
;; Run time:     under 1 second (calculations over committed JSON)
;; Outputs:      recorded against source baseline a283444, committed in bf8b2bd

(ns last-minute.coding-challenge-4.dev.demo.scratch.02b-vehicle-fit
  "Scene 2b vehicle-fit scratchpad illustrating ADR 0003 (dated data and board lookup) and ADR 0009 (where business rules live)."
  (:require [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.data :as ext-data]
            [last-minute.coding-challenge-4.ext.vehicle-fit :as vf]))

(comment
  ;; 1. RECALL: vehicle-fit contract and domain definitions.
  ;; Creative bonus idea (../README.md:273): "a third vehicle type" / vehicle rules from data.
  ;; Extension rule (src/last_minute/coding_challenge_4/ext/vehicle_fit.clj:4-9):
  ;;   "Owns single-leg vehicle eligibility and flag-reason precedence against a dated
  ;;    vehicle-fit board loaded from data/ext/vehicle-fit-boards.json."
  {:fn       'vf/decide-vehicle
   :args     '[board parcel-map]
   :input    '{:city str :chargeable-weight-g int :actual-weight-g int
               :dimensions {:length-cm int :width-cm int :height-cm int}
               :road-access ":main | :alley" :departure-hour-min [h m]
               :in-ban-zone? bool :linehaul-km num}
   :output   '{:decision ":assign | :flag" :vehicle ":vehicle/motorbike | :vehicle/truck"
               :reason keyword-when-flagged}
   :glossary {:chargeable-weight "larger of actual weight and volumetric weight, in grams"
              :ban-window        "start-inclusive, end-exclusive minutes from midnight when trucks cannot enter the zone"
              :road-access       ":alley restricts delivery to vehicles with allowed-in-alley? true"}}
  ;; => (baseline a283444, committed in bf8b2bd) {:fn vf/decide-vehicle, :args [board parcel-map], :input {...}, :output {...}, :glossary {...}}

  ;; 2. LOOK AT THE DATA: inspect raw data/ext/vehicle-fit-boards.json with clojure.core.
  (let [raw   (json/read-value (slurp "data/ext/vehicle-fit-boards.json")
                               (json/object-mapper {:decode-key-fn true}))
        dates (mapv :effective_from raw)
        ;; for = lazy list comprehension (NOT an imperative loop; produces nothing unless realized).
        ;;   C#: LINQ query syntax (from b in raw from w in ... select w).  Go: nested for-range loops appending to a slice (eager).
        wins  (for [b raw, [_ cfg] (:city_truck_bans b), [_ ws] (:windows cfg), w ws] w)]
    {:board-count     (count raw)
     :dates           dates
     :dates-ordered?  (= dates (vec (distinct (sort dates))))
     :caps-positive?  (every? #(pos? (get-in % [:vehicles :motorbike :max_chargeable_g])) raw)
     :windows-valid?  (every? (fn [[s e]] (and (<= 0 s) (< s e) (<= e 1440))) wins)
     :latest-moto-cap (get-in (last raw) [:vehicles :motorbike :max_chargeable_g])})
  ;; => (baseline a283444, committed in bf8b2bd) {:board-count 3, :dates ["2018-08-01" "2019-09-26" "2026-01-15"], :dates-ordered? true, :caps-positive? true, :windows-valid? true, :latest-moto-cap 20000}

  ;; Inspect the 2026-01-15 city truck-ban windows in HH:MM format (start-inclusive, end-exclusive).
  ;; Note boundary: heavy threshold is >= 2,000,000 g in Hà Nội and >= 2,500,000 g in Hồ Chí Minh.
  (let [board (ext-data/vehicle-fit-board-on (ext-data/load-ext-data "data/ext") "2026-07-05")
        fmt-w (fn [[s e]] (format "%02d:%02d-%02d:%02d" (quot s 60) (rem s 60) (quot e 60) (rem e 60)))]
    ;; update-vals = transforms every value in an immutable map while keeping keys intact.
    ;;   C#: dict.ToDictionary(kv => kv.Key, kv => f(kv.Value)).  Go: allocate a new map and loop over k, v := range m.
    (update-vals (:city-truck-bans board)
                 (fn [cfg]
                   {:decision          (:decision-number cfg)
                    :heavy-threshold-g (:heavy-threshold-g cfg)
                    :light-windows     (mapv fmt-w (get-in cfg [:windows :light]))
                    :heavy-windows     (mapv fmt-w (get-in cfg [:windows :heavy]))})))
  ;; => (baseline a283444, committed in bf8b2bd) {"hà nội" {:decision "01/2026/QĐ-UBND", :heavy-threshold-g 2000000, :light-windows ["06:00-09:00" "16:00-19:30"], :heavy-windows ["06:00-21:00"]}, "hồ chí minh" {:decision "23/2019/QĐ-UBND", :heavy-threshold-g 2500000, :light-windows ["06:00-09:00" "16:00-20:00"], :heavy-windows ["06:00-22:00"]}}

  ;; 3. PICK ONE ROW: 60 kg Hà Nội parcel on the 2026-01-15 board at 07:30 inside the ban zone.
  ;; same data, same REPL, now the production function
  ;; Why: 60 kg exceeds the 20 kg motorbike cap, so it needs a truck, and 07:30 sits inside 06:00-09:00.
  ;; Prediction: {:decision :flag, :reason :truck-ban-active}.
  (def board-2026 (ext-data/vehicle-fit-board-on (ext-data/load-ext-data "data/ext") "2026-07-05"))
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02b-vehicle-fit/board-2026

  (def parcel-60kg
    {:city "Hà Nội" :chargeable-weight-g 60000 :actual-weight-g 60000
     :dimensions {:length-cm 80 :width-cm 60 :height-cm 50}
     :road-access :main :departure-hour-min [7 30] :in-ban-zone? true :linehaul-km 6})
  ;; => (baseline a283444, committed in bf8b2bd) #'last-minute.coding-challenge-4.dev.demo.scratch.02b-vehicle-fit/parcel-60kg

  (vf/decide-vehicle board-2026 parcel-60kg)
  ;; => (baseline a283444, committed in bf8b2bd) {:decision :flag, :reason :truck-ban-active}

  ;; 4. CHANGE ONE THING: change ONLY departure time from [7 30] to [11 0] (outside the ban window).
  ;; Prediction: {:decision :assign, :vehicle :vehicle/truck}.
  (select-keys (vf/decide-vehicle board-2026 (assoc parcel-60kg :departure-hour-min [11 0]))
               [:decision :vehicle])
  ;; => (baseline a283444, committed in bf8b2bd) {:decision :assign, :vehicle :vehicle/truck}

  ;; Optional data-only rule change: raise ONLY the motorbike cap from 20 kg to 30 kg for a 25 kg parcel.
  ;; Prediction: flips from :vehicle/truck under 20 kg cap to :vehicle/motorbike under 30 kg cap.
  (let [p25     {:city "Hà Nội" :chargeable-weight-g 25000 :actual-weight-g 25000
                 :dimensions {:length-cm 45 :width-cm 35 :height-cm 35}
                 :road-access :main :departure-hour-min [11 0] :in-ban-zone? false :linehaul-km 5}
        ;; -> (thread-first) + assoc-in = pipes as first arg to build a new nested map without mutating board-2026.
        ;;   C#: fluent builder / nested record with { ... } copy.  Go: deep-copy structs/maps manually before mutating.
        board30 (-> board-2026
                    (assoc-in [:vehicles :vehicle/motorbike :max-chargeable-g] 30000)
                    (assoc-in [:vehicles :vehicle/motorbike :max-actual-g] 30000))]
    {:cap-20kg (:vehicle (vf/decide-vehicle board-2026 p25))
     :cap-30kg (:vehicle (vf/decide-vehicle board30 p25))})
  ;; => (baseline a283444, committed in bf8b2bd) {:cap-20kg :vehicle/truck, :cap-30kg :vehicle/motorbike}

  ;; 5. NOT SHOWN: a third van tier, multi-stop tour planning, or reloading a modified JSON file from disk.
  )
