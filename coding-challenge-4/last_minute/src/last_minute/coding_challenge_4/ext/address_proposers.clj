(ns last-minute.coding-challenge-4.ext.address-proposers
  "Proposers for `ext.address-verify`: each is a function from a `ProposalRequest` to a
  `ProposalResponse`. They suggest; only the verifier decides, so a proposer may be wrong
  without making the extension wrong.

  Boundaries: `ollama-proposer` calls a local ollama server over HTTP and is a prototype
  for the evaluation command; nothing in the judged path or the engine tests calls it.

  Actions: `ollama-proposer`'s function performs network I/O; `logging`'s function calls
  its sink. `rules-proposer`'s function is pure."
  (:require [clojure.string :as str]
            [jsonista.core :as json]
            [last-minute.coding-challenge-4.ext.address-nlp :as anlp])
  (:import [java.net URI]
           [java.net.http HttpClient HttpRequest HttpRequest$BodyPublishers HttpResponse
            HttpResponse$BodyHandlers]
           [java.time Duration]))

(set! *warn-on-reflection* true)

(defn parse-result->response
  "Returns a `ProposalResponse` for proposer `id` from a parse-result map of
  `ext.address-nlp`: one candidate when the result names a province and a ward, else
  none. The parser's confidence becomes the reported score."
  [id {:keys [address confidence]}]
  (let [{:keys [province district ward]} address]
    {:proposer id
     :candidates (if (and (seq province) (seq ward))
                   [(cond-> {:province province :ward ward
                             :score (min 1.0 (max 0.0 (double (or confidence 0.0))))}
                      (seq district) (assoc :district district))]
                   [])}))

(defn rules-proposer
  "Returns a proposer backed by `ext.address-nlp/parse-deterministic` over `gaz`, reading
  the request's `:text`."
  [gaz]
  (fn [request]
    (parse-result->response :rules (anlp/parse-deterministic gaz (:text request)))))

(def ^:private ollama-schema
  {"type" "object"
   "properties" {"province" {"type" ["string" "null"]}
                 "district" {"type" ["string" "null"]}
                 "ward" {"type" ["string" "null"]}}
   "required" ["province" "district" "ward"]})

(def ^:private ollama-instructions
  (str "You read Vietnamese delivery addresses. Return the province or centrally run city "
       "(tỉnh or thành phố), the district (quận, huyện, thị xã, or a provincial city), and "
       "the ward (phường, xã, thị trấn) that the address names. Write each name as in the "
       "address, without the prefix word, with Vietnamese diacritics. Use null for a unit "
       "the address does not name. Never guess a unit that is not written."))

(def ^:private http-client
  (delay (-> (HttpClient/newBuilder) (.connectTimeout (Duration/ofSeconds 5)) (.build))))

(defn ollama-proposer
  "Returns a proposer that asks the ollama server at `base-url` (for example
  `\"http://localhost:11434\"`) to fill a JSON-schema-constrained answer with model
  `model`, at temperature 0 and a fixed seed. Reads the request's `:text`. An HTTP error,
  a timeout (60 s) or unparseable JSON yields no candidates, so the verifier abstains."
  [base-url model]
  (fn [request]
    (let [body (json/write-value-as-string
                {"model" model
                 "stream" false
                 "format" ollama-schema
                 "options" {"temperature" 0 "seed" 1}
                 "messages" [{"role" "system" "content" ollama-instructions}
                             {"role" "user" "content" (:text request)}]})
          http-request (-> (HttpRequest/newBuilder (URI/create (str base-url "/api/chat")))
                           (.timeout (Duration/ofSeconds 60))
                           (.header "Content-Type" "application/json")
                           (.POST (HttpRequest$BodyPublishers/ofString body))
                           (.build))
          answer (try
                   (let [^HttpResponse resp (.send ^HttpClient @http-client http-request
                                                   (HttpResponse$BodyHandlers/ofString))]
                     (when (= 200 (.statusCode resp))
                       (-> (json/read-value (str (.body resp)))
                           (get-in ["message" "content"])
                           (json/read-value))))
                   (catch java.io.IOException _ nil)
                   (catch com.fasterxml.jackson.core.JacksonException _ nil))
          field #(let [v (get answer %)] (when (and (string? v) (not (str/blank? v))) v))]
      {:proposer :ollama
       :candidates (if (and (map? answer) (field "province") (field "ward"))
                     [(cond-> {:province (field "province") :ward (field "ward")}
                        (field "district") (assoc :district (field "district")))]
                     [])})))

(defn logging
  "Returns `proposer` wrapped so each call also passes `{:request :response :elapsed-ms}`
  to `sink` and adds `:elapsed-ms` (a double, from `System/nanoTime`) to the response."
  [proposer sink]
  (fn [request]
    (let [start (System/nanoTime)
          response (proposer request)
          elapsed (/ (double (- (System/nanoTime) start)) 1e6)
          response (cond-> response (map? response) (assoc :elapsed-ms elapsed))]
      (sink {:request request :response response :elapsed-ms elapsed})
      response)))
