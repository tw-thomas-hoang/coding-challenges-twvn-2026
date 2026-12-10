# Interrogation of ext/http_server.clj at commit 46cb165 (verified by the coordinator)

Coordinator reran on a fresh server: inputs F1, F1b, F2, F3, F4, F5, F6, F7, F9 (GET creates hold), F11 (HTML 404); lifecycle 2 MiB body accepted, windows-1258 body gives 409, stalled body held 20 s without response; concurrency F1 expiry-seq (confirmed_g 160000 on 80000), F2 dup-hold (acknowledged 160-180 kg on 20 kg), F3 release-race (22 of 50). Not rerun: lifecycle stop-in-flight (needs injected delay) and port reuse (macOS-specific); restart is documented volatility, responses do not say so.

Repro scripts: $TMPDIR/AdversaryInputs-repro/ (P=<port> bash repro.sh), $TMPDIR/AdversaryConcurrency-harness.clj (see its report for the command form). Stack comparison prototype (contract suite, Ring+reitit+Muuntaja on Jetty, http-kit, bench): $TMPDIR/StackPrototyper-wt (detached worktree; reuse its test-ext-http/ contract suite).

## Report: AdversaryInputs
I found 11 verified bad-input findings, plus one lower-severity observation (F12). The worst are two separate inputs that over-allocate a 20 kg hub-day: a caller-supplied clock booked 40 kg, and four spellings of one date booked 80 kg. One malformed preview request never gets a reply.

All findings come from commands I ran against `serve 0 ../data`, started in my own detached worktree at HEAD 46cb165 (port 49295). I re-ran `repro.sh` against a fresh server (port 50592) and it reproduced F1–F7 with the same output. The worktree is removed. The scripts are in `$TMPDIR/AdversaryInputs-repro/` (`lib.sh`, `repro.sh`); run them with `P=<port> bash repro.sh`.

Every POST below is exactly `curl -sS --max-time 5 -X POST -H 'Content-Type: application/json' --data-binary '<BODY>' http://127.0.0.1:49295<PATH>`, so each is listed as `PATH BODY → output`. `QN` stands for `"vehicle":"motorbike","hub":"Quảng Nam"`, whose motorbike capacity is 20 kg in June. GETs are `curl -sS --max-time 5 '<URL>'`.

### F1. The caller-supplied clock over-allocates a hub-day (`remaining_g:-20000`)
**Future clock on a request:**
```
/holds      {"hold_id":"fut-A","account_id":"shop-A",QN,"day":"2025-06-20","weight_g":20000,"now_epoch_s":1751241600} → 201 {"status":"held","hold_id":"fut-A","expires_at":1751242500}
/holds      {"hold_id":"fut-B","account_id":"shop-B",QN,"day":"2025-06-20","weight_g":20000,"now_epoch_s":1751341600} → 201 {"status":"held",...,"expires_at":1751342500}
/holds/book {"hold_id":"fut-A",QN,"day":"2025-06-20","now_epoch_s":1751241610} → 200 booked
/holds/book {"hold_id":"fut-B",QN,"day":"2025-06-20","now_epoch_s":1751341601} → 200 booked
GET /hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam&day=2025-06-20&now_epoch_s=1751341602
→ 200 {"capacity_g":20000,"effective_capacity_g":20000,"confirmed_g":40000,"active_held_g":0,"remaining_g":-20000}
```
**Negative clock on book:** `neg-A` holds 20 kg at t0. `neg-C` holds 20 kg at t0+1000, after `neg-A` expired. `/holds/book {"hold_id":"neg-A",…,"now_epoch_s":-1}` then returns 200 booked, `neg-C` books too, and hub-state for 2025-06-21 shows `"confirmed_g":40000,"remaining_g":-20000`.

**Intent:** the server must never over-allocate a hub-day. It accepts any `now_epoch_s`, including negative and non-monotone values, and the pure logic trusts it.

### F2. Different spellings of the same date over-allocate (80 kg booked on 20 kg)
`LocalDate/parse` accepts `+02025-06-25`, `+002025-06-25` and `+0000002025-06-25` as 2025-06-25. Holds are summed by the raw `day` string, though, so each spelling gets its own 20 kg.
```
for d in 2025-06-25 +02025-06-25 +002025-06-25 +0000002025-06-25:
  /holds {"hold_id":"day-$d",...,QN,"day":"$d","weight_g":20000,"now_epoch_s":1751241600} → 201 held (all four)
  /holds/book ... → 200 booked (all four)
GET ...&day=2025-06-25&...      → {"day":"2025-06-25","capacity_g":20000,"confirmed_g":20000,"remaining_g":0}
GET ...&day=%2B02025-06-25&...  → {"day":"+02025-06-25","capacity_g":20000,"confirmed_g":20000,"remaining_g":0}
(same for +002025 and +0000002025)
```
**Intent:** the same as F1: one hub-day was allocated 80 kg against a 20 kg capacity.

### F3. `/quote-preview` with a missing or non-string `order_id` never answers
```
/quote-preview {"created_at":"2025-06-30","weight_g":1500}
→ curl: (28) Operation timed out after 400005 milliseconds with 0 bytes received   [curl exit 28]
/quote-preview {"order_id":42,"created_at":"2025-06-30"} → curl: (28) ... 0 bytes received
```
- After about 5 minutes, `lsof` on the server still showed the connection open: `127.0.0.1:49295->127.0.0.1:49880 (ESTABLISHED)`.
- The server's stderr has `java.lang.AssertionError: Assert failed: (string? (:order-id %))` at `normalize.clj:148` via `http_server.clj:159`.
- The JDK closes the connection for ordinary exceptions but not for this `Error`, so the client hangs until its own timeout.
- When clients gave up, server-side `CLOSE_WAIT` sockets went from 2 to 8; they were gone about 2 minutes later.

**Intent:** every request must get a clear status and JSON body; this one gets nothing.

### F4. Unhandled exceptions give "Empty reply from server" with nothing logged
Each of these printed `curl: (52) Empty reply from server [HTTP 000] [curl exit 52]`:
- **Malformed JSON:** `/holds {"vehicle":"motorbike",`, `/holds/book not json`, `/holds/release {"vehicle":"motorbike","hold_id":"x"`, `/quote-preview {bad`.
- **Missing `now_epoch_s`:** on `/holds`, `/holds/book` and `/holds/release`.
- **Missing `day`:** on `/holds`, `/holds/book` and `/holds/release`, even though book and release never use `day`.
- **`now_epoch_s` of the wrong type or out of range:**
  - `"1751241600"` (a string)
  - `1e30`
  - `9223372036854775807`
- **`day` of the wrong type or format:** `20250614` (a number), `"14/06/2025"`, `"2025-02-30"`, `"2025-6-25"`, `"+2025-06-25"`, `"2025-06-25T00:00"`.
- **`hub` as a number:** `"hub":42`.
- **`weight_g` overflow:** `9223372036854775807` on a day that already holds 1000 g.
- **`/quote-preview` with no usable body:** `curl …/quote-preview` (a GET with no body), a POST with an empty body, and a POST missing `created_at`.
- **`/hub-state` query problems:** no `day`, no `now_epoch_s`, `now_epoch_s=abc`, `now_epoch_s=` (empty), and `now_epoch_s=1751241602%26hub%3DAtlantis`.
- **Unknown path with a partial body:** `/holds/cancel {"hold_id":"p-1","vehicle":"motorbike"}`.

The server log for all of these contained only the HEAD warning (see F9); none of the exceptions was logged.

**Intent:** a clear 4xx status with a JSON body.

### F5. A missing or reused `hold_id` gets 201 "held" without reserving anything
```
/holds {"account_id":"shop-A",QN,"day":"2025-06-12","weight_g":3000,"now_epoch_s":1751241600} → 201 {"status":"held","hold_id":null,"expires_at":1751242500}
/holds {"account_id":"shop-B",QN,"day":"2025-06-12","weight_g":7000,"now_epoch_s":1751241601} → 201 {"status":"held","hold_id":null,"expires_at":1751242500}
GET ...day=2025-06-12&now_epoch_s=1751241602 → {"active_held_g":3000,"remaining_g":17000}
```
- **Reused id:** shop-A holds `dup` for 3 kg on 06-27. shop-B then requests `dup` for 15 kg on 06-28 and gets 201 held with shop-A's expiry; 06-28 shows `"active_held_g":0`.
- **Missing id on book:** `/holds/book` with no `hold_id` and a different day (06-13) returned `200 {"status":"booked","hold_id":null}`, booking shop-A's hold.

**Intent:** a clear status. shop-B is told its 7 kg (or 15 kg) is held when nothing was reserved.

### F6. Releasing a mistyped `hold_id` or hub returns 200 "released" while the real hold stays held
```
/holds {"hold_id":"rel-abc",QN,"day":"2025-06-26","weight_g":20000,"now_epoch_s":1751241600} → 201 held
/holds/release {"hold_id":"rel-abd",QN,"day":"2025-06-26","now_epoch_s":1751241601} → 200 {"status":"released","hold_id":"rel-abd"}
/holds/release {"hold_id":"rel-abc","vehicle":"motorbike","hub":"Quang Nam",...} → 200 {"status":"released","hold_id":"rel-abc"}
GET ...day=2025-06-26... → {"active_held_g":20000,"remaining_g":0}
```
**Intent:** a clear status. The caller believes 20 kg was freed; none was.

### F7. A raw UTF-8 Vietnamese name in the query is decoded as Latin-1, giving 200 with capacity 0
```
curl -sS --max-time 5 --globoff 'http://127.0.0.1:49295/hub-state?vehicle=motorbike&hub=Quảng%20Nam&day=2025-06-12&now_epoch_s=1751241602'
→ 200 {"hub":"quáº£ng nam","capacity_g":0,"effective_capacity_g":0,"confirmed_g":0,"active_held_g":0,"remaining_g":0}
```
The percent-encoded form of the same request returns `"hub":"quảng nam","capacity_g":20000,"confirmed_g":3000,"remaining_g":17000`.

**Intent:** a clear status. A real hub with free capacity is reported as a 200 with zero capacity.

### F8. An unknown, misspelled or missing hub, or a day before any board, looks like a full hub
- **On `/holds`**, all of these return `409 {"status":"rejected-no-capacity"}`:
  - hub `"Atlantis"`
  - hub `"Quang Nam"` (no diacritics)
  - day `"2025-05-01"`
  - truck with hub `"Quảng Nam"`
  - no `hub` field at all
- **On `/hub-state`:**
  - `hub=Atlantis` → `200 {"hub":"atlantis","capacity_g":0,…,"remaining_g":0}`
  - no hub → `200 {"hub":null,…,"capacity_g":0}`
  - `day=1999-01-01` → `200 … "capacity_g":0`

**Intent:** a clear status. A client error (unknown hub or day) can't be told apart from a hub that has run out of capacity.

### F9. HTTP methods are not enforced (no 405 anywhere)
The docstring states this ("does not enforce HTTP methods"); here is what it means in practice:

| Request | Result |
|---|---|
| GET `/holds` with a JSON body | 201 held (creates a hold) |
| DELETE `/holds/book` with a JSON body | 200 booked; hub-state then shows `"confirmed_g":5000` |
| GET `/holds`, DELETE `/holds/book`, PUT `/holds/release`, OPTIONS `/holds` with no body | 400 `invalid_vehicle` |
| POST and DELETE `/hub-state?...` | 200 with state |
| GET `/quote-preview` | empty reply |
| HEAD `/hub-state` | 200; JDK logs `WARNING: sendResponseHeaders: being invoked with a content length for a HEAD request` |

### F10. Path is checked after the body, and the contexts match by prefix
- **Body checked first:**
  - `/holds/cancel {}` → 400 `invalid_vehicle`
  - `/holds/cancel` with a partial body → empty reply (F4)
  - Only a fully valid body gets `404 {"error":"not_found"}`
- **Prefix matching:** GET `/hub-state/anything?...` and `/hub-stateXYZ?...` both return 200 with real hub-state.
- **Encoded slash:** `/holds%2Fbook` returned 200 booked.

**Intent:** an unknown path should get a clear 404.

### F11. The JDK layer answers in HTML, not JSON
- `hub=%E0%A4%A` and `hub=100%` → `400 <h1>400 Bad Request</h1>URISyntaxException thrown`
- `/nope` → `404 <h1>404 Not Found</h1>No context found for request`

**Intent:** every response has a JSON body.

### F12 (low). Repeated query keys silently use the last value, and the response doesn't echo `vehicle`
- `?vehicle=truck&vehicle=motorbike&hub=…` returned the motorbike figures (20000).
- `…&hub=Atlantis` appended at the end gave capacity 0.
- `…&day=2025-06-13` appended at the end gave the 06-13 numbers.

### Inputs that behaved correctly
- **`weight_g`:** a string `"5000"`, `1000.5`, `-5` or a missing value all return 400 `invalid_weight_g`.
- **Vehicle or body shape:** a missing or numeric vehicle, and bodies of `null`, `[1,2]` or `"motorbike"`, all return 400 `invalid_vehicle`.
- **Hub-name normalization:** NFD `Qua%CC%89ng`, `+` for a space, the `Tỉnh` prefix, uppercase and extra spaces all resolve to the right hub.
- **Encoded day:** `2025%2D06%2D12` works.

Accepted silently but not counted as findings:
- trailing garbage after valid JSON (201);
- a fractional `now_epoch_s` of `1751241600.9`, truncated to 1751241600;
- an object or number as `hold_id`, which is echoed back.
## Report: AdversaryLifecycle
I verified 9 findings against HEAD 46cb165 on OpenJDK 25.0.2. The worst: any assertion failure inside a handler leaves the client waiting forever, and the server holds the socket open after the client gives up.

**Setup:** I ran `mise exec -- clojure -M -m last-minute.coding-challenge-4.ext.http-server serve <port> ../data` in my own worktree. Probes used curl, small Python raw-socket scripts, and one in-process script that called `start-server!` and `stop-server!`. I changed no code, and I have removed the worktree, the temp files and the servers.

**Root cause behind 1–3:** in the JDK's `ServerImpl.Exchange.run` (JDK 25 source, lines 894–901), an `Exception` from a handler closes the connection with no response. A `Throwable` that is not an `Exception` is rethrown without closing anything. Clojure `:pre`/`:post` checks throw `AssertionError`, and `*assert*` is on by default.

### 1. A handler `Error` hangs the client and holds the socket
- **Command:** `curl -sS -i --max-time 8 -X POST http://127.0.0.1:18431/quote-preview -d '{"created_at":"2025-06-30"}'` (also tried with `"order_id":7`).
- **Output:** `curl: (28) Operation timed out after 8011 milliseconds with 0 bytes received`. The server printed `Exception in thread "" java.lang.AssertionError: Assert failed: (string? (:order-id %))` from `normalize.clj:148`, called at `http_server.clj:159`.
- **Raw-socket client that waits 140 s:** `16:25:14 sent` then `16:27:34 no bytes and no close after 140.0s`.
- **Same request with a valid GET pipelined behind it:** `[bytes=0 server_closed=False elapsed=5.0s]`. The GET is never answered.
- **Server sockets:** `lsof -nP -a -p <java pid> -iTCP` showed `127.0.0.1:18431->127.0.0.1:49453 (CLOSE_WAIT)` and one more like it. Running `jcmd GC.run` did not free them. Over a 10-second polling loop they closed about 55–70 s after each client gave up. I did not find what closes them.
- **Java's HttpClient with no timeout** (as `post-json` in `run-demo!` uses): `after 10 s, response realized? false`. It only failed once `stop-server!` ran: `IOException: HTTP/1.1 header parser received no bytes`.
- **Intent:** every request needs a clear status and a JSON body, here a 400 or 500.

### 2. No limit on request body size
`read-body-json` reads the whole body into a String before anything checks it.
- **Server with `-J-Xmx128m`:** a 200 MB body to `/holds` gave `curl: (28) Operation timed out after 30005 milliseconds with 0 bytes received`. The log showed `java.lang.OutOfMemoryError: Java heap space` in `slurp` at `http_server.clj:35`, so it took the same hang path as finding 1. The server still answered a later small request with 200.
- **Default heap (MaxHeapSize 12 GB on this machine):** 500 MB of whitespace plus `{"vehicle":"bicycle"}` was read in full. After 2.0 s it answered `400 {"error":"invalid_vehicle",...}` and the server's memory use was 1412 MB.
- **Default heap, 300 MB JSON string:** `recv 0 bytes after 0.6s: EOF (no status line)`.
- **Intent:** a 413 with a JSON body, sent before reading everything into memory.

### 3. Ordinary exceptions get an empty reply, no log line, and kill the connection
- **Requests:** malformed JSON, missing `now_epoch_s`, `day:"nope"`, `[1,2` to `/quote-preview`, and `/hub-state` without `now_epoch_s`. Each gave `curl: (52) Empty reply from server`.
- **Server log:** nothing for any of these. The JDK logs these exceptions only at TRACE level.
- **Malformed POST with a valid GET pipelined behind it:** `[bytes=0 server_closed=True]`, so the second request is lost.
- **Control:** after a normal `400 invalid_vehicle`, the same connection served the next GET with `200`.
- **Intent:** a 400 with a JSON body, and the connection kept alive.

### 4. `stop-server!` drops in-flight requests, and handlers keep changing state after it returns
- **Handler mid-request:** I slowed `hold/apply-command` by 1500 ms with `with-redefs` in my harness only, sent a POST to `/holds`, and called stop 300 ms later.
  - Output: `stop-server! returned after 3.3 ms`, then the client got `IOException: HTTP/1.1 header parser received no bytes`.
  - Two seconds later the stopped server's `:hub-atoms` held `"inflight-1" {... :weight-g 20000, :status :held ...}`. The hold was stored even though the client was never told.
- **Body still arriving:** `stop-server! returned after 0.2 ms`, and the client read `-1 (EOF, no status line)`.
- **Docs:** the docstring "Stops server immediately (delay 0)" is accurate, but the intent ("answer every request") is not met for requests in flight.
- **Calling stop twice** on the same handle returns normally (not a finding).

### 5. Starting on a port that is already in use
- **Same JVM, same port:** `second start threw java.net.BindException - Address already in use`, and the first server kept answering 200.
- **CLI `serve 18431` while it was running:** `Execution error (BindException) ... Address already in use`, exit 1. Both cases fail cleanly.
- **Finding:** with a Python listener on the dual-stack wildcard `[::]:18450`, `serve 18450` started and printed `listening on http://127.0.0.1:18450`. `lsof` showed both processes listening. Requests to `127.0.0.1` reached this server; `localhost`, `[::1]` and the LAN IP all returned `IMPOSTER` from the other process.
- **Likely cause (not verified):** the JDK sets SO_REUSEADDR on its listener, and macOS allows a specific-address bind next to a wildcard bind.
- **Intent:** a start on an occupied port should fail.

### 6. State after restart
- **Docs are accurate about volatility:** `README.md:50,62`, `capacity-hold.md:47,51`, the `http_server.clj:75` docstring and `capacity_hold.clj:134` all say the state is in memory only.
- **Responses do not say so.**
- **Run A** (20 kg on a 20 kg hub-day): `201 held`, `200 booked`, then hub-state shows `confirmed_g 20000, remaining_g 0`, and a second hold gets `409 rejected-no-capacity`.
- **Run B,** after stop and start on the same port: hub-state shows `confirmed_g 0, remaining_g 20000`. Booking the old hold `h-A` gives `409 rejected-not-found`; releasing it gives `200 released`. A new hold `h-B` gets `201`, then `200 booked`.
- **Result:** 40 kg booked on a 20 kg hub-day across two server lifetimes, both acknowledged as "booked". No body or header says the booking is not durable.

### 7. Content-Type and charset are ignored
- **`Content-Type: text/plain`** with JSON gave `201 Created {"status":"held",...}`.
- **`charset=windows-1258` body for "Hồ Chí Minh":** `409 {"status":"rejected-no-capacity"}`, while hub-state for the real hub showed `remaining_g 78000`. The server decoded the bytes as UTF-8 into the hub key `"h�� chi� minh"`, which has `capacity_g 0`.
- **`charset=utf-16` body, and UTF-8 with a BOM:** `<no bytes; connection closed>`.
- **Intent:** a 415 or 400 with a JSON body, not a false "no capacity".
- **Response side is correct:** `Content-type: application/json; charset=utf-8`, and `Content-length` counts bytes (145 for a Vietnamese body).

### 8. Responses for unknown paths
- **`GET /`:** `404 Not Found`, `Content-Type: text/html`, body `<h1>404 Not Found</h1>No context found for request`. This is the JDK default, not JSON.
- **`GET /hub-state-anything/x?...`:** `200` with real hub-state data, because the JDK matches contexts by prefix and the handler never checks the path.

### 9. No request timeout
- **Command:** sent headers plus 11 of 100 body bytes, then nothing.
- **Output:** `after 75s: connection still open, no 408, no close`.
- **Cause:** the JDK default `sun.net.httpserver.maxReqTime` is -1 (`ServerConfig.java:43`). Each stalled request holds a socket and a virtual thread indefinitely.
- **Intent:** a 408 with a JSON body.

**Checked, no finding:** HEAD requests (headers only, the connection was reused; the JDK logs a warning).
## Report: AdversaryConcurrency
I found six problems, three of which over-allocate. The worst: a client that books an expiring hold can lose an arrival race to a later-timestamped request, and the server then confirms twice the hub-day's capacity. With distinct hold_ids, the last-room race itself never over-allocated in 13,000+ requests.

I made no code changes; the harness is saved at `$TMPDIR/AdversaryConcurrency-harness.clj`. The worktree has been removed and all servers are stopped.

**Setup.** Worktree at HEAD 46cb165, `coding-challenge-4/last_minute`, on macOS arm64 with 18 cores and JDK 25.0.2. The server ran as its own JVM:
`mise exec -- clojure -M -m last-minute.coding-challenge-4.ext.http-server serve 18080 ../data`

Every harness command below has this form (`-J-D` options shown where a run used them):
`mise exec -- clojure [-J-Dac.daybase=… -J-Dac.hub=… -J-Dac.truckhub=… -J-Dac.port=…] -Sdeps '{:aliases {:h {:extra-paths ["harness"]}}}' -M:h -m ac-harness <scenario> <args>`

## Verified findings

**F1. A late book can over-allocate a hub-day to 2× capacity.** The book carries an earlier `now_epoch_s` than a competing request but arrives second.
- **Deterministic repro:** `ac-harness expiry-seq`
  ```
  request H1 80kg @T       -> 201 {"status":"held","hold_id":"seq-1","expires_at":1767226500}
  request H2 80kg @T+900   -> 201 {"status":"held","hold_id":"seq-2","expires_at":1767227400}
  book H1 @T+899           -> 200 {"status":"booked","hold_id":"seq-1"}
  book H2 @T+901           -> 200 {"status":"booked","hold_id":"seq-2"}
  hub-state @T+901: {..."capacity_g":80000,..."confirmed_g":160000,"active_held_g":0,"remaining_g":-80000}
  ```
- **Under concurrency:** `-J-Dac.daybase=2031-01-01 expiry-race 300` fires book(H1 @T+899) and request(H2 @T+900) together.
  ```
  {[[200 booked] [409 rejected-no-capacity] [409 rejected-not-found]] 282, [[200 booked] [201 held] [200 booked]] 18}
  EXPIRY-RACE trials=300 over-allocated trials=18 max confirmed_g=160000 cap_g=80000 min remaining_g=-80000
  ```
  - Base 2032-01-01: 7 of 300 over-allocated.
  - First run: 72 of 199 valid trials (one trial was contaminated by the `expiry-seq` day).
- **Why it happens:** honest clients whose clocks read 899 and 900 across a second boundary each meet `apply-command`'s "Requires monotone now-epoch-s timestamps". The server still applies them in arrival order and never clamps `now`.
- **Intent broken:** never over-allocate a hub-day.

**F2. A reused hold_id gets 201/200 acknowledgements for capacity that was never recorded.**
- **Command:** `dup-hold 16` sends 16 shops, all with hold_id `order-1`, 20 kg each, on a 20 kg hub: even shops on day A, odd shops on day B.
  ```
  request statuses: {[201 held] 16}
  book statuses: {[200 booked] 16}
  fresh client per day [request book]: {2025-06-10 [[201 held] [200 booked]], 2025-06-11 [[409 rejected-no-capacity] [409 rejected-not-found]]}
  hub-state 2025-06-10: {..."confirmed_g":20000,...}   hub-state 2025-06-11: {..."confirmed_g":20000,...}
  DUP-HOLD n=16: clients told 'booked' for 20 kg -> dayA=9 (180000 g acknowledged vs cap 20000), dayB=8 (160000 g acknowledged vs cap 20000)
  ```
- **Cause:** for an existing hold, request-hold returns `:held` whatever the account, day or weight. The response only carries hold_id and expires_at, so a client cannot detect the mismatch.
- **It also happened by accident:** my own harness reused ids across days.
  - `keepalive 1000 5 0` printed `201=5000 … server active_held_g=4250`.
  - `keepalive 1000 5 1` printed `201=4997 … server active_held_g=0`.
- **Intent broken:** never over-allocate (acknowledged bookings exceed capacity), and every status must be clear.

**F3. Release followed by request on the same hold_id gives a false "released".**
- **Command:** `release-race 200` fires request(H, 80 kg) and release(H) together.
  ```
  {[[201 held] [200 released] 80000 [409 rejected-no-capacity]] 145, [[201 held] [200 released] 0 [201 held]] 55}
  RELEASE-RACE trials=200 release-acked-but-hold-active=145
  ```
  - A second run on another server gave 142 of 200.
- **Cause:** releasing an unknown id answers 200 "released" and leaves no tombstone. The later request then creates the hold, which blocks the hub-day for 900 s.
- **Related, minor:** `book-release 200` was consistent (0 inconsistent, so no over-allocation). But in 86 of 200 trials, release answered HTTP 200 with `"status":"booked"`, meaning the release never happened.

**F4. Keep-alive connections above 200 are closed silently after the server answers, so the next POST gets no response.** The JDK default `sun.net.httpserver.maxIdleConnections` is 200.
- **Command:** `idle-limit 400 500`
  ```
  IDLE-LIMIT n=400: first responses={"HTTP/1.1 201 Created" 400}, any 'Connection: close' header=false
    after 500ms idle: connections {:open 200, :closed-by-server 200}
    second request on the same connections: {"HTTP/1.1 201 Created" 200, :eof-no-response 200}
  ```
  - With `n=150`, all 150 stayed open and all 150 second requests got 201.
- **Effect on a normal JDK HttpClient:** `-J-Dac.daybase=2029-04-01 -J-Dac.truckhub=Nam keepalive 4000 5 0`
  ```
  KEEPALIVE hub=Nam n=4000 rounds=5 fresh-client=false => requests=20000 201=14447 no-answer errors=5553 ... latency p50=425.8ms p99=2427.0ms
  unanswered requests by [error, server state]: {[ConnectException :was-not-applied] 1503, [IOException :was-not-applied] 3944, [IOException :was-applied] 64, ...}
  ```
- **Intent broken:** answer every request with a status.

**F5. A burst beyond the listen backlog drops requests with connection resets, and some of those requests were already applied.**
- **The backlog is lower than configured:** `sysctl kern.ipc.somaxconn` printed `128`. macOS clamps the configured 256 to that.
- **GET bursts** (`burst <k> <rounds> :get`):

  | Burst size | Errors |
  |---|---|
  | 128 or 256 (5 rounds each) | 0 |
  | 512 | 157 in 1 of 5 rounds |
  | 1000 | 123 in 1 of 3 rounds |
  | 4000 | 47, 1317 and 208 across 3 rounds |

  Every error is a connection reset or broken pipe with no HTTP status. Connect p99 stayed at 75 ms or less, so macOS resets the connection rather than delaying it.
- **POST bursts:** `-J-Dac.daybase=2029-09-01 -J-Dac.truckhub=Bắc burst 4000 5 :post`
  ```
  BURST post total requests=20000 answered=18735 unanswered=1265
  unanswered by [failing phase, server state]: {[:connect :was-not-applied] 1158, [:write :was-not-applied] 5, [:read :was-not-applied] 5, [:read :was-applied] 97}
  ```
  - Other runs had 73, 65 and 123 requests applied but unanswered.
- **Where it fails:** I re-ran with the server under `-J-Xlog:exceptions=info`. The trace shows `java/io/IOException: Broken pipe` thrown from `BufferedOutputStream.flush`, propagating through `http_server$send_json_BANG_`. So the `swap!` had already applied the hold when the response write failed.
- **Control: a bare JDK HttpServer** (same backlog and virtual-thread executor, 300 µs serialized handler): `control-burst 4000 5`
  ```
  CONTROL total requests=20000 answered=18729 unanswered=1271 handled-by-server=18729 handled-but-unanswered=0
  ```
  The resets therefore come from the JDK server plus the macOS listen queue, not from the Clojure handler. A client that retries with the same hold_id gets its original hold back, so the case is recoverable.
- **Intent broken:** answer every request with a status.

**F6. Stalled requests are never timed out.** The JDK default `maxReqTime` is −1.
- **Command:** `slow 50 150`
  ```
  after 150s: partial-body {:open 50} | partial-header {:open 50} | idle {:SocketException 10}
  ```
  Idle connections were closed at about 30 s. With `slow 2000 40`, all 2000 partial-body connections were still open at 40 s.
- **No measured impact on other clients** with `slow 5000 5` (about 8,916 stalled connections; 748 opens were reset):
  - 500 concurrent POST: p99 40.3 ms, against a 174.5 ms baseline taken before warm-up.
  - GET: p99 0.6 ms.
- The stalled client never gets a 408 response.

## No problem found
- **Last-room race with distinct hold_ids:** 0 over-allocated grams in every run (table below). The 61 errors at n=4000 were 18 connection resets and 43 "no bytes", which are F4 and F5.

  | Command | Requests | Winners | Errors | p50 | p99 |
  |---|---|---|---|---|---|
  | `race 16 30` | 510 | – | 0 | 1.5 ms | 81.2 ms |
  | `race 256 20 :full` | 5,140 | 20 | 0 | 8.8 ms | 54.7 ms |
  | `race 1000 10 :mixed` | 10,042 | 42 | 0 | 36.3 ms | 121.1 ms |
  | `race 4000 3 :full` | 12,003 | 3 | 61 | 328.4 ms | 580.9 ms |

- **Virtual threads with blocked handlers:** JFR over 391 s, including about 10k handlers blocked in `read-body-json`, recorded `jdk.VirtualThreadPinned 0`. The scheduler reported `parallelism = 18`.
- **CPU-bound flood:** `preview-flood 1000` raised GET /hub-state p99 from 1.1 ms to 14.9 ms (max 69.6 ms). Previews ran at p99 98.5 ms with no errors.

## Measurement, not an intent breach
Latency rises in step with a hub's hold count. `keepalive 150 300 0` on one hub (45,000 requests, 0 errors, 0 over-allocation):

| Holds already on the hub | p99 |
|---|---|
| 3,750 | 28.0 ms |
| 15,000 | 117.0 ms |
| 30,000 | 365.8 ms |
| 44,850 | 593.0 ms |

Cause: there is one atom per [vehicle hub], and each request-hold scans every hold that hub has ever had (all days, including finished ones) twice inside `swap!`.
## Report: StackPrototyper
I built the prototype and ran the comparison. **Ring + reitit + Muuntaja on Jetty 12 is the only stack that passed all 18 contract cases and had zero errors in every burst.** Ring on http-kit also passed all 18 cases but dropped connections under bursts. The current JDK server passed 10 of 18. All three gave zero over-allocation in the last-room race.

The prototype is in `$TMPDIR/StackPrototyper-wt` (team folder `coding-challenge-4/last_minute/`). It is uncommitted on a detached HEAD at commit 46cb165, and I left it in place as asked. `capacity_hold.clj` and everything under `src/` are unchanged. The only change to tracked files is 11 new alias lines in `deps.edn`, so the base deps and the `./run.sh` path are untouched.

## 1. Consensus from primary sources (all opened 2026-12-10)
- **JUXT Clojure Radar 2021** (https://www.juxt.pro/radar/): "Ring remains the dominant HTTP abstraction for Clojure"; "Ring has been battletested on many large projects". reitit "enter[s] Adopt"; Muuntaja and Jsonista are "Trial". It has no entry for http-kit or Jetty.
- **State of Clojure 2025** (https://clojure.org/news/2026/02/18/state-of-clojure-2025, 18 Feb 2026) has no web-stack question. The 2024 post (https://clojure.org/news/2024/12/02/state-of-clojure-2024) says web questions were open-ended and would become options the next year. The full 2025 results on SurveyMonkey are behind "REQUEST ACCESS". **No usage percentages are published.**
- **clojure-doc.org web development guide** (https://clojure-doc.org/articles/ecosystem/web_development/, 2023 rewrite): Ring on Jetty is the default; "http-kit - simple, high-performance, Ring-compatible web server" is listed as an alternative. Compojure is "most well-established"; reitit is mentioned for people who want something more data-oriented. Its "Jetty 11.x" wording is out of date.
- **Ring SPEC 1.5.1** (https://github.com/ring-clojure/ring/blob/master/SPEC.md): a synchronous handler takes a request map and returns a response map, and the request `:body` is an `InputStream`. There is no Ring 2 spec on master.
- **reitit docs** (0.11.0): `ring/create-default-handler` separates `:not-found`, `:method-not-allowed` and `:not-acceptable`. The exception middleware turns `:muuntaja/decode` into 400 and request-coercion errors into 400.
- **Muuntaja README** (README shows 0.6.11; Clojars has 0.6.12): it negotiates JSON through Jsonista and throws a typed `:muuntaja/decode` exception that "you should handle elsewhere". It does not return 400 itself.
- **ring-jetty-adapter**: 1.14.0 (2025-03-25) "Updated Jetty to 12.0.18"; 1.15.6 (2026-10-19) uses Jetty 12.1.14. **It has no virtual-threads option and no maximum body size option**, only `:thread-pool` and `:max-threads` (default 50).
  - I checked virtual threads myself: with the default pool the handler thread reported `isVirtual false` (`qtp…`). With `:thread-pool` set to a `QueuedThreadPool` using `setVirtualThreadsExecutor`, it reported `true`.
- **http-kit 2.9.0** (released 2026-12-09): `:max-body` defaults to 8 MB and returns 413. It has used virtual threads by default on JVM 21+ since 2.8.0. Its wiki "strongly recommend[s]" running behind a reverse proxy in production.

## 2–4. Results
**The contract suite** is one file, `test-ext-http/.../http_contract.clj`. Every server is started with `start-server! rules {:port 0}` and checked over loopback. I chose the error codes: `invalid_request` (for missing fields), `malformed_json`, `payload_too_large` (body limit 64 KiB), `method_not_allowed`, `not_found`.

| Case | JDK (control) | Jetty | http-kit |
|---|---|---|---|
| 405 GET /holds | FAIL: 400 `invalid_vehicle` | PASS | PASS |
| 405 POST /hub-state | FAIL: 200, returns state | PASS | PASS |
| 400 malformed JSON | FAIL: no response ("header parser received no bytes") | PASS | PASS |
| 400 missing `now_epoch_s` (POST /holds) | FAIL: no response | PASS | PASS |
| 400 missing `day` (POST /holds/book) | FAIL: no response | PASS | PASS |
| 400 missing `now_epoch_s` (GET /hub-state) | FAIL: no response | PASS | PASS |
| 413 for a 2 MiB body | FAIL: 201 `held` | PASS | PASS |
| 404 GET /nope | FAIL: HTML `<h1>404 Not Found</h1>` | PASS | PASS |
| 404 POST /holds/unknown | PASS | PASS | PASS |
| Happy paths: hold 201, book 200, release 200, hub-state arithmetic, quote-preview, 400 invalid vehicle, 400 invalid weight, 409 over capacity | PASS (8/8) | PASS | PASS |
| Last-room race, 64 shops: one 201, 63×409, `remaining_g` 0 | PASS | PASS | PASS |
| **Total** | **10/18** | **18/18** | **18/18** |

Run from `coding-challenge-4/last_minute`: `mise exec -- clojure -M:ext-http-ring:ext-http-jetty:ext-http-httpkit:ext-http-contract -m last-minute.coding-challenge-4.http-contract jdk jetty httpkit`

**Measurements:**

| Measure | JDK | Jetty | http-kit |
|---|---|---|---|
| Preview burst, 64 in flight: p50 / p99 ms | 1.7–2.3 / 3.8–10.4 | 1.6–2.5 / 5.5–13.0 | 1.7–2.2 / 6.6–9.1 |
| Preview burst, 64 in flight: errors | 0 / 15,000 | 0 / 15,000 | **182 / 15,000 (1.2%)**, connection reset |
| Preview burst, 256 in flight: p50 / p99 ms | 9.4–17.8 / 21.6–76.3 | 4.2–12.3 / 14.6–54.7 | 7.7–13.3 / 16.9–55.5 |
| Preview burst, 256 in flight: errors | 262 / 30,000 (0.87%) | **0** | 613 / 30,000 (2.0%) |
| Holds burst, 256 in flight: errors | **5,671 / 30,000 (18.9%)** | **0** | 16 / 30,000 (0.05%) |
| Holds burst, 64 in flight: errors | 0 | 0 | 54 / 15,000 (0.36%) |
| Server code lines (non-blank, non-comment) | 158 (`http_server.clj` lines 1–178, demo client excluded) | 162 shared handler + 19 adapter | 162 shared handler + 15 adapter |
| Uberjar bytes (same recipe as `build/uber`) | 9,896,311 (base) | 16,119,909 (**+6.2 MB**) | 11,811,570 (**+1.9 MB**) |
| Cold start to first 200, median of 7 interleaved launches | ~1.01 s | ~1.82 s | ~1.65 s |

How the measurements were taken:
- **Bursts:** `test-ext-http/compare.sh` (with `BURST_CONC=64` for the 64 column). Each run warms up with 2,000 requests, then makes 3 measured bursts of 5,000 requests per workload. The load generator runs in a separate JVM from the server, over HTTP/1.1. Raw output is saved in `test-ext-http/results/*.log`.
- **Jar sizes:** `clojure -T:build build-http/uber :aliases '[:ext-http-ring :ext-http-jetty]' :out '"target/sizes/jetty.jar"'`. reitit, Muuntaja and Ring alone add 1.65 MB; Jetty 12 and its servlet/websocket jars add the rest.
- **Machine load:** load average was 10–13 during these runs, so latencies are noisy and I report ranges. Cold start doubled for every stack in one batch.

**Explaining the errors:**
- **JDK:** the dropped connections are the JDK's idle-connection limit. `javap` shows `DEFAULT_MAX_IDLE_CONNECTIONS = 200`. Re-running with `-Dsun.net.httpserver.maxIdleConnections=1000` cut holds errors from 18.9% to 1.06% and preview errors from 0.87% to 0.01%.
- **http-kit:** its `HttpServer` calls `ServerSocket.bind(SocketAddress)` without a backlog, and there is no backlog option. That the default queue is 50 and causes the resets is my inference, not measured. macOS `kern.ipc.somaxconn` is 128.
- **Holds slow-down (all three stacks):** holds latency grows run over run on every stack, because `capacity_hold/apply-command` scans every hold on each request. Measured: 1.1 µs/op with 0 holds, 31.9 with 1,000, 142.8 with 5,000, 414.1 with 15,000 (`test-ext-http/results/hold_scale.clj`). Changing the HTTP stack does not fix this.

## Recommendation
- **Use Ring + reitit + Muuntaja on ring-jetty-adapter** with a virtual-thread `:thread-pool`. It covers every contract case with about the same amount of code as the current server, and had no errors in any of the 90,000 burst requests. The costs are +6.2 MB of jar (kept in an alias) and about +0.8 s of cold start.
- **http-kit is the lighter alternative** (+1.9 MB, slightly faster start, built-in 413). It reset 1–2% of connections in bursts of 64 or more new connections, and I found no setting to change that.
- **Keeping the JDK server is untested.** It would need method checks, error handling, a body limit, a JSON 404 and a higher idle-connection limit. I did not build that version, so I can't say how many lines it would take.

## Questions only the team can answer
1. Does the demo need HTTP at all? The races and holds come from `capacity_hold.clj`; an in-process demo would avoid the extra jar and start-up cost entirely.
2. If HTTP stays: is +6.2 MB and +0.8 s start-up acceptable to get zero burst errors (Jetty)? Or is the smaller http-kit, with its 1–2% connection resets, good enough for a loopback demo? That is a matter of taste once both pass the contract.
3. Are the error codes I chose (`invalid_request`, `malformed_json`, `payload_too_large`, `method_not_allowed`, `not_found`) and the 64 KiB body limit the contract you want?
4. Is reitit's data-driven routing preferred over Compojure? clojure-doc calls Compojure the most established; I did not prototype it.

## Files in the worktree
- `deps.edn`: new aliases `:ext-http-ring`, `:ext-http-jetty`, `:ext-http-httpkit`, `:ext-http-contract`.
- `ext-http/.../ext/http_ring.clj`: the shared Ring handler.
- `http_ring_jetty.clj` and `http_ring_httpkit.clj`: the two adapters.
- `test-ext-http/.../http_contract.clj`: the contract suite.
- `test-ext-http/.../http_bench.clj` and `test-ext-http/compare.sh`: burst runner and cold-start script.
- `test-ext-http/results/`: saved run output.
- `build_http.clj`: builds the uberjars for the size comparison.
- `target/sizes/*.jar`: the four uberjars built for the size measurement.