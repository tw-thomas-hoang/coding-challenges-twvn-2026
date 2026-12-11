# Reproduce the HTTP interrogation at 46cb165

The historical adapter can acknowledge 160,000 g of bookings on an 80,000 g hub-day. The shortest probe uses five HTTP requests and no race. Start with `expiry-seq` before trying load or lifecycle scenarios.

The [experiment](../../../docs/experiments/http-server-interrogation.md) explains the scope. The [full coordinator-verified report](evidence/interrogation-46cb165.md) preserves the original findings, controls, timings, red/green contract table, and stack recommendation. Only absolute paths were scrubbed in that report. Historical temporary artifacts mentioned there are provenance, not prerequisites or links to files that still exist.

## Pin the historical server

Use Bash, Git, Python 3, curl, tar, and mise. Install the pinned toolchain with `mise install` from `last_minute/`. The historical run used JDK 25.0.2 on macOS arm64. Socket and wildcard-bind results depend on the OS and JDK.

Run from `coding-challenge-4/last_minute/`:

```bash
HTTP_PORT=18080 bash dev/spikes/http-server-interrogation/rerun.sh expiry-seq
```

The new wrapper resolves Java `25.0.2` and Clojure CLI `1.12.7.1681` before entering a temporary archive. It does not change mise trust permissions. It archives the historical `data/`, `src/`, and `deps.edn` from `46cb165`, starts a fresh loopback server, waits for readiness, runs the probe, and stops the server on exit. Current application source does not participate. Git history and uncached Maven dependencies must be available.

## Run the shortest deterministic counterexample

The command above runs the preserved original `ac-harness` namespace through `-i harness/ac_harness.clj` and evaluates `(ac-harness/-main "expiry-seq")`. No original source was renamed.

Expected historical result, abbreviated from the report rather than a new run:

```text
request H1 80kg @T       -> 201 held
request H2 80kg @T+900   -> 201 held
book H1 @T+899           -> 200 booked
book H2 @T+901           -> 200 booked
hub-state: capacity_g=80000 confirmed_g=160000 active_held_g=0 remaining_g=-80000
```

The actual output contains full JSON responses. The capacity invariant fails when confirmed grams exceed capacity; process exit zero does not mean the server passed. Allow seconds to tens of seconds with cached dependencies, an estimate until measured. The sequence has no sleeps or random seed. First downloads take longer.

Choose a free `HTTP_PORT` if startup fails. Each wrapper invocation starts a fresh server, so fixed IDs do not contaminate later scenarios. Set `KEEP_WORKDIR=1` to preserve the new archive and `server.log` for investigation.

Define these helpers from the current `last_minute/` directory for the tables:

```bash
export SPIKE="$PWD/dev/spikes/http-server-interrogation"
export P=18080
ac() { P="$P" bash "$SPIKE/rerun.sh" eval "$@"; }
ac_client() { P="$P" bash "$SPIKE/rerun.sh" client-eval "$@"; }
life() { P="$P" bash "$SPIKE/rerun.sh" life "$1"; }
inprocess() { P="$P" bash "$SPIKE/rerun.sh" inprocess "$1"; }
```

The original 575-line concurrency file is preserved unchanged. In-process lifecycle scenarios create their own ephemeral servers. The wrapper does not launch an extra server for those scenarios.

## Reproduce input findings F1–F12

`P="$P" bash "$SPIKE/rerun.sh" inputs` is the original probe for representative F1–F7 cases and the negative-clock F1b variant. Its two assertion-error requests each wait for curl's five-second timeout. Most other requests return immediately. Budget at least ten seconds plus server and client startup [INFERENCE]. Ordinary curl errors are printed with their HTTP status and exit code; the shell script deliberately continues. Read the results, not its final shell exit status.

`inputs/reconstructed.sh` is newly reconstructed from the report. No reconstructed script was run during this import. Run an individual block with `P="$P" bash "$SPIKE/rerun.sh" input F9`, or choose `all`. Use a fresh server for each independent invocation.

| Finding | Reproduction | Expected historical observation |
|---|---|---|
| F1, F1b caller clock | Original `repro.sh`, first two blocks | Both 20 kg holds book; `confirmed_g=40000`, `remaining_g=-20000` |
| F2 date aliases | Original `repro.sh`, third block | Four spellings of one calendar day each acknowledge 20 kg; raw day strings partition state |
| F3 missing/non-string order ID | Original `repro.sh`, fourth block; `life error` | No response bytes before client timeout; `AssertionError` in server log |
| F4 malformed/missing input | Original `repro.sh`, fifth block; `life exceptions` | Empty reply, HTTP 000/curl exit 52; ordinary exceptions absent from normal log |
| F5 missing/reused hold ID | Original `repro.sh`, sixth block; reconstructed `F5` | Null ID requests acknowledge both weights but hold only 3 kg; reused ID on another day reserves nothing there |
| F6 wrong release ID/hub | Original `repro.sh`, seventh block; reconstructed `F6` | HTTP 200 `released`, while actual 20 kg hold remains active |
| F7 raw UTF-8 query | Original `repro.sh`, final block | Mojibake hub key and capacity 0 instead of real Quảng Nam |
| F8 unknown/missing hub or unsupported day | Reconstructed `F8` | 409 `rejected-no-capacity` or 200 zero-capacity state, indistinguishable from exhausted capacity |
| F9 methods | Reconstructed `F9` | GET creates hold, DELETE books; POST reads state; HEAD warning in log |
| F10 route matching | Reconstructed `F10` | Body error precedes unknown-path 404; hub-state suffixes return 200; encoded slash books |
| F11 non-JSON errors | Reconstructed `F11`; `life paths` | Malformed percent escape returns HTML 400; unknown root/path returns HTML 404 |
| F12 duplicate keys | Reconstructed `F12` | Last vehicle/hub/day value wins; state omits vehicle |

The report lists more malformed-input variants than the original script. To reproduce a specific variant, replace the body or query in the report's curl template. Keep `--max-time 5`, use a fresh server, and preserve the JSON value's type. For example, `9223372036854775807` and `"1751241600"` exercise different failures. Do not interpret a partial representative script as a claim that every report variant was rerun.

## Reproduce lifecycle findings 1–9 safely

The original lifecycle scripts were removed before import. Both `lifecycle_reconstructed.py` and `lifecycle_reconstructed.clj` are reconstructions, not recovered originals. The table distinguishes bounded substitutes from the report's longer observations.

| Lifecycle finding | Command | Expected historical observation and limit |
|---|---|---|
| 1 handler `Error` | `life error`; `life pipeline` | Two-second client timeout with no bytes; valid pipelined GET behind the assertion failure is unanswered. Does not remeasure 55–140 s socket retention |
| 2 unlimited body | `life body-limit` | 2 MiB whitespace plus valid hold accepted with 201, not 413. Maximum client read wait five seconds. Does not prove or reproduce OOM |
| 3 ordinary exceptions | `life exceptions`; `life pipeline` | Malformed JSON closes connection without status; pipelined GET lost. `invalid_vehicle` control keeps connection for a following 200 |
| 4 immediate stop | `inprocess stop-inflight`; `inprocess stop-body` | Injected 1.5 s handler delay, stop returns before state mutation completes, client gets no response. Partial-body stop gives EOF/error. The injected delay exists only in this probe |
| 5 occupied port | `inprocess occupied` | Second same-JVM bind throws `BindException`, first server still answers 200. See OS-specific probe below |
| 6 volatile restart | `inprocess restart` | First lifetime books 20 kg; second lifetime on same port has zero confirmed, old book returns 409, new 20 kg books. No durability claim is added |
| 7 media type/charset | `life charset` | JSON under text/plain accepted; windows-1258 Vietnamese hub rejected as no capacity although real hub has capacity; UTF-16/BOM close without response. Response JSON advertises UTF-8 |
| 8 unknown paths | `life paths` | Root returns HTML 404; hub-state suffix returns 200 |
| 9 no request timeout | `life slow` | One incomplete body stays unanswered for the bounded two-second observation, then the client closes. Does not remeasure the historical 75-second stall |

For the macOS-specific part of lifecycle 5, run `life wildcard-listener` in one terminal. In another terminal, run `P="$P" bash "$SPIKE/rerun.sh" serve`. If the historical bind succeeds, compare `curl --noproxy '*' "http://127.0.0.1:$P/nope"` with `curl --noproxy '*' "http://[::1]:$P/"`. The report observed JDK HTTP on IPv4 and `IMPOSTER` on IPv6. Other operating systems may reject the second bind. Stop both commands with Ctrl-C.

No smoke command allocates a 200 MB body, waits 75 seconds, or opens thousands of sockets. There is intentionally no OOM replay script. The full report retains those historical outcomes without making them a default reproducibility cost.

## Reproduce concurrency findings and controls

Each row uses the original concurrency implementation. Small commands are bounded investigations, not attempts to recreate the historical load profile. Start a fresh server for each row. The original harness allows up to 60 seconds for network failures; high-load scenarios can take much longer than the deterministic counterexample.

| Report case | Command after defining `ac` | Interpretation |
|---|---|---|
| F1 expiry sequence | `ac '(ac-harness/-main "expiry-seq")'` | Deterministic 160000 g booked on 80000 g |
| F1 expiry race | `ac '(ac-harness/-main "expiry-race" "10")' -J-Dac.daybase=2031-01-01` | Over-allocation count depends on arrival order; zero in a short run does not refute sequence |
| F2 duplicate hold ID | `ac '(ac-harness/-main "dup-hold" "4")'` | Four shops receive held/booked acknowledgements for the same ID; day allocation depends on winner |
| F3 release/request race | `ac '(ac-harness/-main "release-race" "10")'` | Count 200 released responses followed by an active hold; count is nondeterministic |
| F3 book/release control | `ac '(ac-harness/-main "book-release" "10")'` | Historical zero inconsistent confirmed totals; release can echo `booked` |
| F4 idle limit control | `ac '(ac-harness/-main "idle-limit" "16" "500")'` | Small control should retain connections; does not cross historical default 200 |
| F4 idle limit investigation | `ac '(ac-harness/-main "idle-limit" "220" "500")'` | Opt-in, not smoke. May show silent EOF above 200; OS queue resets can interfere |
| F5 listen backlog control | `ac '(ac-harness/-main "burst" "16" "1" ":post")'` | Small burst generally answers; prints applied/unanswered classification if errors occur |
| F5 load investigation | `ac '(ac-harness/-main "burst" "512" "1" ":post")' -J-Dac.daybase=2029-09-01 -J-Dac.truckhub=Bắc` | Opt-in, not smoke. Connection resets depend on OS queue limits and scheduling |
| F6 stalled clients | `life slow` | Safe two-second, one-socket substitute. Original `slow` also performs 500-client load probes, so it is not smoke |
| Distinct-ID last-room control | `ac '(ac-harness/-main "race" "16" "2" ":full")'` | Historical no over-allocation. Connection errors and acknowledgement arithmetic are printed separately |
| CPU preview control | `ac '(ac-harness/-main "preview-flood" "4")'` | Small preview/GET comparison, no historical p99 guarantee |

For F5, use this literal optional command with the dataset's real truck hub name:

```bash
ac '(ac-harness/-main "burst" "512" "1" ":post")' \
  -J-Dac.daybase=2029-09-01 -J-Dac.truckhub=Bắc
```

To match historical trial counts, use the arguments in the full report, such as `expiry-race 300`, `dup-hold 16`, or `release-race 200`. Do not expect the same counts. The historical report records 7 of 300, 18 of 300, and 72 of 199 valid expiry trials; the first batch excluded one contaminated trial. The coordinator's release sample was 22 of 50. Fixed counts are observations, not golden outputs.

The original bare-JDK queue control is available as `control-serve` and `control-burst`. Use `ac_client` (which skips launching the historical application server on `P`) so the two listeners do not collide on port `18081`: start `P=18081 ac_client '(ac-harness/-main "control-serve" "18081" "300")'` in one terminal, then run `P=18081 ac_client '(ac-harness/-main "control-burst" "16" "1")'` in a second terminal. Stop the control process with Ctrl-C. For keep-alive classification, `ac '(ac-harness/-main "keepalive" "16" "1" "0")'` is a small control; the report's 4000-client run is not smoke. No new JFR recording or full hold-scan scaling measurement is claimed here.

## Stop and retain useful output

The wrapper stops its own server and removes its own temporary archive on exit. With `KEEP_WORKDIR=1`, the wrapper prints the retained archive path. Keep its `server.log` beside new stdout when investigating a discrepancy. New output describes the runtime actually used, not the preserved historical run.
