# HTTP load and replicas spike

The HTTP load spike measures the capacity-hold HTTP server (`ext.http-ring`) under open-model load, alone and as N local replicas behind a balancer. The question, results and decisions live in the [experiment record](../../../docs/experiments/http-load-and-replicas.md). The commands below rerun each stage.

Nothing here changes the judged `./run.sh`. The load tools are pinned in this folder's own `mise.toml`, so the judged setup never downloads them.

## Tools

Every tool installs through mise from [mise.toml](mise.toml). Run `mise -C dev/spikes/http-load-and-replicas install` once from `last_minute/`.

| Tool | Version | mise backend | Why the study needs it |
| --- | --- | --- | --- |
| k6 | `0.57.0` | `aqua:grafana/k6` | Open-model load generator (`constant-arrival-rate`); the chosen generator |
| Caddy | `2.11.9` | `aqua:caddyserver/caddy` | Local load balancer for the replica runs: random routing, and hub routing through a `map` of `X-Hub-Key` |
| async-profiler | `4.2` | `github:async-profiler/async-profiler` | CPU profile of the server under load |
| Maven | `3.9.9` | `http:` Maven Central tarball, SHA-512 pinned | Builds the Gatling comparison arm |
| Gatling | `3.13.4` | Maven dependency in [generators/pom.xml](generators/pom.xml) | Second open-model generator in the comparison |
| Kotlin | `2.2.20` | Maven plugin and stdlib in the same `pom.xml` | Language of the Gatling simulation |
| HdrHistogram | `2.2.2` | Maven dependency here; `deps.edn` `:ext-http` alias for the server | Latency histograms on both sides |
| OpenJDK, Clojure CLI, Babashka | `25.0.2`, `1.12.7.1681`, `1.13.230` | `last_minute/mise.toml` (already pinned) | Server, `jfr`, and the `bb` scripts |

Three tools were tried and not used:

- **HAProxy `3.2.9`** has no mise registry entry. Built from its checksum-pinned source through mise's `http` backend, it compiled but failed to link on this Mac: `ld: tapi error: malformed file … unknown architecture arm64e.x1-macos`. The Command Line Tools linker is older than the SDK. nginx has no mise registry entry either and would need the same source build or Homebrew.
- **wrk2** (`44a94c17`) has no mise backend, and its bundled LuaJIT does not build on arm64: `lj_arch.h:55:2: error: "No support for this architecture (yet)"`.
- **Maven through `aqua:apache/maven`** timed out downloading from `archive.apache.org`; the `http:` backend uses the Maven Central copy instead.

## Files

| File | Purpose |
| --- | --- |
| `traffic.clj`, `traffic-findings.md` | Reads the 1,000,000-order fixture with the engine's own functions and writes the traffic model (hub weights, quote samples, intraday profile) |
| `prepare.clj` | Turns the model and `../data/capacity.json` into `hubs.json`, the shared `assignment-N.json` tables (rendezvous hashing) and the `Caddyfile-N-random` / `Caddyfile-N-hub` configs |
| `lifecycle.js` | k6 workload: hold-and-book arrivals plus R reads per hold (half quote previews, half hub-state reads) |
| `closed.js` | k6 closed-model control for Little's law |
| `lib.sh` | Starts servers, runs one step, records server and k6 CPU seconds, calls `check.clj` |
| `check.clj` | One JSON line per step, including the capacity invariant for every hub |
| `single.sh` | Single-server step loads for R = 1, 10, 100 |
| `profile.sh` | Little's-law control, JFR and async-profiler run, G1 against ZGC |
| `replicas.sh` | N = 1, 2, 4, 8 behind Caddy: ownership proof, oversubscription, throughput ladder |
| `report.clj` | Tables from `results.jsonl`, plus the USL fit |
| `generators/` | Generator comparison (k6 against Gatling, with a server stall); see [generators/findings.md](generators/findings.md) |

## Rerun

Run from `last_minute/`. Every script writes only under a new temporary directory and prints it.

```bash
S=dev/spikes/http-load-and-replicas
M=$(mktemp -d "${TMPDIR:-/tmp}/http-traffic.XXXXXX")
mise exec -- clojure -J-Xmx2g -M "$S/traffic.clj" "$M/model.json"
export INPUTS=$(mktemp -d "${TMPDIR:-/tmp}/http-load-inputs.XXXXXX")
mise exec -- bb "$S/prepare.clj" "$M/model.json" ../data/capacity.json "$INPUTS"
bash "$S/generators/run.sh"
OUT=$(mktemp -d "${TMPDIR:-/tmp}/http-single.XXXXXX") bash "$S/single.sh"
OUT=$(mktemp -d "${TMPDIR:-/tmp}/http-profile.XXXXXX") RPS=48000 R=10 bash "$S/profile.sh"
OUT=$(mktemp -d "${TMPDIR:-/tmp}/http-replicas.XXXXXX") bash "$S/replicas.sh"
mise exec -- bb "$S/report.clj" <out-dir>/results.jsonl
```

The exact `traffic.clj` invocation and its expected counts are in [traffic-findings.md](traffic-findings.md). Inputs: `../load/orders-1m.jsonl.gz` (SHA-256 `b5d6adcf…ba0e`), `../data/` for the server, and `../load/data/` for the traffic analysis. Seeds: `lifecycle.js` draws hubs with a seeded PRNG (`SEED`, default `20251111`) indexed by arrival number, so a rerun sends the same hub sequence at the same rate. Hub assignment in `prepare.clj` is deterministic.

## Expected output and run times

Observed on an 18-core Apple Silicon laptop with dependencies cached. Absolute latencies and rates vary by machine; the checks in the last column should not.

| Step | Wall time | Expected |
| --- | --- | --- |
| `traffic.clj` | about 10 s | `unique_dispatched 940437`; busiest hold hub `truck:nam`, `p_max` 0.3388 |
| `prepare.clj` | about 1 s | Four tables; N = 2 gives r1 five hubs and r2 four |
| `generators/run.sh` | about 2.5 min | 30 rows; only `k6-starved stall` rows drop arrivals |
| `single.sh` | 9 min 8 s | 24 rows; invariant `ok` in every row |
| `profile.sh` | 7 min 59 s | Closed-model `little_L` within 5–16% of the VU count; `jdk.VirtualThreadPinned 0` |
| `replicas.sh` | 19 min 15 s | Ownership proof: one 201 per hub under `hub`, N per hub under `random`; oversubscription `VIOLATED` only under `random` with N > 1 (luck can spare a run) |

If a server never becomes healthy, read its `server-*.log` in the output directory. A port held by an earlier run (19191, 19290, 19301–19308) makes the next start fail; stop that process and rerun.
