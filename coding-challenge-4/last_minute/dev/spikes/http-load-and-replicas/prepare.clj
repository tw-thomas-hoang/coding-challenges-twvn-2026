;; Builds the inputs every load run reads, from one source of truth:
;;   hubs.json          every registry [vehicle hub], its fixture weight and an ASCII routing key
;;   assignment-N.json  hub -> replica table for N replicas (rendezvous hashing)
;;   Caddyfile-N-random / Caddyfile-N-hub   balancer configs for N replicas
;; Usage (from last_minute/):
;;   bb dev/spikes/http-load-and-replicas/prepare.clj <model.json> ../data/capacity.json <out-dir>
;; The replicas and Caddy read the same assignment file, so ownership has one definition.
;; Hubs come from every board in capacity.json (the server's registry); weights come from
;; the traffic model, and hubs the fixture never dispatches to get weight 0.
(require '[cheshire.core :as json]
         '[clojure.java.io :as io]
         '[clojure.string :as str])
(import '[java.text Normalizer Normalizer$Form]
        '[java.security MessageDigest])

(def base-port 19300)
(def lb-port 19290)

(defn route-key
  "ASCII key for a header value: diacritics stripped, đ -> d, spaces -> '-'."
  [vehicle hub]
  (str vehicle "-"
       (-> (Normalizer/normalize (str/replace hub "đ" "d") Normalizer$Form/NFD)
           (str/replace #"\p{M}" "")
           (str/replace #"\s+" "-"))))

(defn score
  "Rendezvous hashing weight of `replica` for `k`: first 7 bytes of SHA-256(k|replica)."
  [k replica]
  (let [d (.digest (MessageDigest/getInstance "SHA-256") (.getBytes (str k "|" replica) "UTF-8"))]
    (reduce (fn [acc b] (+ (* acc 256) (bit-and b 0xff))) 0 (take 7 d))))

(defn assignment [hubs n]
  (let [replicas (mapv #(str "r" %) (range 1 (inc n)))]
    {:replicas replicas
     :hubs (mapv (fn [{:keys [vehicle hub route_key]}]
                   {:vehicle vehicle :hub hub :route_key route_key
                    :replica (apply max-key #(score route_key %) replicas)})
                 hubs)}))

(defn upstream [replica] (str "127.0.0.1:" (+ base-port (parse-long (subs replica 1)))))

(defn caddyfile [{:keys [replicas hubs]} policy]
  (str "{\n\tadmin off\n\tauto_https off\n\tlog default {\n\t\tlevel ERROR\n\t}\n}\n"
       "http://127.0.0.1:" lb-port " {\n\tbind 127.0.0.1\n"
       (when (= policy :hub)
         (str "\tmap {header.X-Hub-Key} {owner} {\n"
              (str/join (map #(str "\t\t" (:route_key %) " " (upstream (:replica %)) "\n") hubs))
              "\t}\n"
              "\t@keyed header X-Hub-Key *\n"
              "\thandle @keyed {\n\t\treverse_proxy {owner}\n\t}\n"))
       "\thandle {\n\t\treverse_proxy " (str/join " " (map upstream replicas)) " {\n"
       "\t\t\tlb_policy random\n\t\t\thealth_uri /health\n\t\t\thealth_interval 1s\n\t\t}\n\t}\n}\n"))

(let [[model-path capacity-path out] *command-line-args*
      model (json/parse-string (slurp model-path) true)
      weight (into {} (map (fn [h] [[(:vehicle h) (:hub h)] h])) (:hubs model))
      boards (json/parse-string (slurp capacity-path))
      registry (into (sorted-set)
                     (for [b boards
                           [vehicle field] [["motorbike" "motorbike_kg_per_day"] ["truck" "truck_kg_per_day"]]
                           hub (keys (get b field))]
                       [vehicle (str/lower-case hub)]))
      hubs (mapv (fn [[vehicle hub]]
                   (let [m (weight [vehicle hub])]
                     {:vehicle vehicle :hub hub :count (or (:count m) 0) :capacity_g (:capacity_g m)
                      :route_key (route-key vehicle hub)}))
                 registry)]
  (.mkdirs (io/file out))
  (spit (io/file out "hubs.json")
        (json/generate-string {:hubs hubs :quote_samples (:quote_samples model)}))
  (doseq [n [1 2 4 8]]
    (let [table (assignment hubs n)]
      (spit (io/file out (str "assignment-" n ".json")) (json/generate-string table {:pretty true}))
      (spit (io/file out (str "Caddyfile-" n "-random")) (caddyfile table :random))
      (spit (io/file out (str "Caddyfile-" n "-hub")) (caddyfile table :hub))
      (println (str "N=" n " hubs per replica: "
                    (str/join ", " (map (fn [r] (str r "=" (count (filter #(= r (:replica %)) (:hubs table)))))
                                        (:replicas table))))))))
