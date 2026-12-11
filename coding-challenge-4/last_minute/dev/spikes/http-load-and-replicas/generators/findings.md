# Load generator comparison: which tool shows a 200 ms server pause

A load generator is only useful here if a server pause shows up in its latency numbers. The test pauses the server for 200 ms with `SIGSTOP` and asks which generator reports it.

k6 with enough virtual users (VUs) reported the pause in every stall run, with zero dropped arrivals. The server's own `/metrics` histogram never saw the pause. Gatling showed the pause too, but it had a 100 ms to 340 ms tail without any pause, so a single Gatling run cannot separate the server from the generator.

## Setup

| Item | Value |
| --- | --- |
| Target | `GET /hub-state` for motorbike, Hồ Chí Minh, `2025-11-11`, production server with `--metrics` |
| Offered load | 100 arrivals/s for 2 s (about 200 arrivals per run), open model |
| Conditions | `baseline`; `stall`: one `SIGSTOP` of the server JVM 500 ms after the first arrival, `SIGCONT` 200 ms later |
| Arms | `k6-ample` (k6 `constant-arrival-rate`, 100 VUs); `k6-starved` (same, 2 VUs); `gatling` (open model, `constantUsersPerSec`) |
| Rounds | 5, arm order rotated each round, one server JVM warmed with 4 s at 500 arrivals/s |
| Versions | k6 `0.57.0`, Gatling `3.13.4` (Kotlin `2.2.20`, Maven `3.9.9`), HdrHistogram `2.2.2`, OpenJDK `25.0.2` |
| Machine | Apple Silicon laptop, 18 cores, generator and server on one host (observed) |

wrk2 was not run. The pinned wrk2 source (`44a94c17`) fails to build on arm64 in its bundled LuaJIT (`lj_arch.h:55:2: error: "No support for this architecture (yet)"`), and mise has no backend for it.

## Two latency clocks

Ordinary latency runs from send to response. Latency from the scheduled start runs from the moment the open model planned the arrival to the response. Coordinated omission is the gap between them: a generator that waits for a free worker sends late and then times only the short part.

k6 reconstructs the schedule as scenario start plus `iterationInTest / rate`. In k6 `0.57.0` a dropped arrival advances the schedule without using an iteration number, so that reconstruction is valid only for runs with zero dropped iterations. Gatling's schedule uses the first user's start plus `(userId - 1) / rate`.

## Result (observed, 5 runs per cell, range across runs)

| Arm | Condition | Dropped | Ordinary p99 (ms) | Ordinary max (ms) | Start lag max (ms) | Server max (ms) |
| --- | --- | --- | --- | --- | --- | --- |
| k6-ample | baseline | 0 | 0.62–1.96 | 2.56–5.25 | 1–2 | 0.16–0.65 |
| k6-ample | stall | 0 | 180.6–182.8 | 200.7–202.7 | 1–2 | 0.20–0.69 |
| k6-starved | baseline | 0 | 0.76–1.93 | 2.45–3.56 | 1–8 | 0.22–0.58 |
| k6-starved | stall | 18–19 | 36.0–42.6 | 196.0–203.7 | 181–192 | 0.18–0.65 |
| gatling | baseline | 0 | 83.8–324.5 | 99.8–340.5 | 0.6–2.1 | 0.19–1.03 |
| gatling | stall | 0 | 184.7–245.8 | 204.9–260.4 | 0.6–2.6 | 0.22–0.62 |

What the rows show:

- **The server histogram cannot see a pause.** The server histogram maximum stayed under 1.1 ms in all 30 runs. A stopped JVM records nothing; the wait happens before the Ring handler starts. Server time is handler time only.
- **k6 with enough VUs keeps the schedule.** Start lag stayed at 2 ms or less, nothing dropped, and p99 moved from about 1 ms to about 181 ms during the pause.
- **k6 short of VUs hides the pause.** About 9% of arrivals were dropped, and p99 read 36–43 ms instead of about 181 ms. The `dropped_iterations` counter is the only honest signal in that case. Start lag reached 192 ms, but that value uses the schedule reconstruction that drops invalidate.
- **Gatling's baseline tail dominates.** Without any pause its p99 reached 84–325 ms. The cause was not isolated. Each Gatling run starts a fresh JVM without warmup, and each virtual user opens its own connection (inferred, untested).

## Recommendation

Use k6 `constant-arrival-rate` with `maxVUs` large enough that `dropped_iterations` stays at zero, and treat any run with drops as invalid for latency. Keep `/metrics` beside it for handler time and compare-and-swap (CAS) retry counts, never as a substitute for client latency. Gatling remains a candidate only after its baseline tail is explained.

## Rerun

From `last_minute/`, after `mise -C dev/spikes/http-load-and-replicas install`:

```bash
bash dev/spikes/http-load-and-replicas/generators/run.sh
```

The script compiles the Gatling simulation with Maven into a new temporary directory, starts the server on port `19191`, runs the 30 measured runs, and prints the table above as tab-separated values (TSV). Expected: 30 rows; `k6-starved stall` rows with about 18–19 dropped; server maximum under a few milliseconds everywhere. Absolute latencies vary by machine. Observed wall time: 2 min 38 s with Maven dependencies already cached. Raw output stays in the printed temporary directory, outside Git.
