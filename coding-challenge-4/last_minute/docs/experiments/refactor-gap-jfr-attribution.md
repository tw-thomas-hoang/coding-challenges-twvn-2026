---
aliases: [profile-prototype-vs-refactor-gap]
category: decision-driving
---

# JFR profiling clears unit records and assertions in the 2.57-second refactor gap

## Pre-registration

- Question: Which refactored mechanism caused the ~2-second slowdown between the plain-map prototype (`5.31 s` to `5.85 s`) and the refactored build (`7.88 s`) on 1,000,000 orders?
- Hypothesis: Unit-record wrappers (`WeightGrams`, `MoneyVnd`, `DistanceKm`, `HubKey`) and `:pre`/`:post` assertions look like the top suspects, yet Java Flight Recorder (JFR) sampling and single-variable ablations will isolate the actual limiter.
- Metric: CPU sample share and weighted allocation share under high-resolution JFR on 100,000 and 1,000,000 orders, plus median 1,000,000-order wall clock across 3 interleaved rounds for five single-variable ablations.
- Decision rule: Keep unit records and `:pre`/`:post` if their combined allocation and wall-clock impact stays below 5% once any unrelated hotspots are removed. Drop them otherwise.
- What would falsify it: JFR showing `:pre`/`:post`, Malli, or `WeightGrams`/`MoneyVnd` record construction accounting for most of the `2.57 s` slowdown, or stripping `:pre`/`:post` recovering more than `0.5 s`.
- Verdict: Removing all 11 `:pre`/`:post` maps stayed within timing noise (`8.05 s` vs `7.88 s`). Record objects took `0.55%` of weighted allocation samples. Direct date parsing, vector hub keys and deduplication before parsing recovered `0.99 s` together. The remaining `1.58 s` is inferred by subtraction, not attributed to one cause. Intermediate evaluation maps remain suspects.

## Setup

- Machine: Apple Silicon laptop, 18 cores (`arm64`), system load average `1.67` (observed).
- Runtime and tools: OpenJDK `21.0.2`, `jfr` `21.0.2`, Clojure `1.12.7.1681`, `metosin/jsonista` `1.0.2`, `metosin/malli` `0.20.3`, `clojure.java-time` `1.4.3` (observed).
- Binaries: prototype and refactored uberjars plus five single-variable ablation uberjars (`noassert`, `direct-date`, `vec-hubkey`, `dedup-first`, `three-fixes`).
- Inputs: `load/data` with uncompressed `orders-100k.jsonl` for high-resolution JFR (`jdk.ExecutionSample#period=1ms`, `jdk.ObjectAllocationSample#throttle=2000/s`) and uncompressed `load/orders-1m.jsonl` for 3 interleaved rounds without JFR plus 1,000,000-order JFR recordings.

## Command

```bash
java -XX:StartFlightRecording=settings=profile,filename=proto-100k.jfr,jdk.ExecutionSample#period=1ms,jdk.ObjectAllocationSample#throttle=2000/s -jar proto.jar ../../../../load/data < orders-100k.jsonl > /dev/null
java -XX:StartFlightRecording=settings=profile,filename=refactor-100k.jfr,jdk.ExecutionSample#period=1ms,jdk.ObjectAllocationSample#throttle=2000/s -jar refactor.jar ../../../../load/data < orders-100k.jsonl > /dev/null
/usr/bin/time -p java -jar <variant>.jar ../../../../load/data < orders-1m.jsonl > out.jsonl
jfr print --json --stack-depth 64 --events jdk.ExecutionSample,jdk.ObjectAllocationSample refactor-100k.jfr
```

## Result

Every build emitted byte-identical stdout with SHA-256 `7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3` on 100,000 orders and `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` on 1,000,000 orders (observed).

High-resolution JFR attribution on 100,000 orders (observed): the prototype uberjar recorded `338` CPU samples and `1,230.0 MB` of cumulative weighted allocation samples (`894` samples); the refactored uberjar recorded `534` CPU samples (+58%) and `2,042.8 MB` of cumulative weighted allocation samples (+66%, `1,215` samples). Across 1,000,000 orders, cumulative weighted allocations rose from `12,066 MB` to `20,940 MB` (+8.9 GB).

Keep four memory quantities separate when reading these records:

- **Cumulative allocation rate** (`20,940 MB` here, refactored uberjar): total short-lived bytes allocated and mostly collected across 1,000,000 orders. Do not use cumulative allocation to size live JVM heap.
- **Process resident set size (RSS)** (`1.57 GB` peak in the earlier prototype, reported in [duplicate store memory](duplicate-store-memory-per-order-id.md)): OS memory held by the whole JVM process at peak.
- **Retained deduplication footprint** (`386` bytes per unique `order_id`, observed in [duplicate store memory](duplicate-store-memory-per-order-id.md)): live heap retained per distinct order ID.
- **Trace output size** (`1.37 GB` on 1,000,000 orders, observed in [explain-a-quote cost](explain-a-quote-cost.md)): disk bytes written when `--trace` is enabled, not JVM memory.

| Mechanism category | Prototype CPU (100k) | Refactored CPU (100k) | Prototype alloc (100k) | Refactored alloc (100k) | Refactored alloc (1M) |
| --- | ---: | ---: | ---: | ---: | ---: |
| Railway stages and evaluation maps | 17.2% | 23.8% | 9.0% (110.6 MB) | 22.0% (450.2 MB) | 17.4% (3,648.0 MB) |
| JSON I/O (`jsonista` / Jackson) | 32.2% | 19.7% | 32.6% (400.8 MB) | 20.6% (420.8 MB) | 16.3% (3,422.8 MB) |
| Normalize and `parse-order` | 15.7% | 15.2% | 25.1% (308.2 MB) | 17.8% (363.7 MB) | 25.7% (5,390.0 MB) |
| `clojure.java-time` / dates | 3.3% | 12.4% | 4.9% (59.9 MB) | 13.8% (282.7 MB) | 11.6% (2,425.5 MB) |
| Unit records and `HubKey.seq` | 0.0% | 3.4% | 0.0% (0.0 MB) | 8.1% (166.1 MB) | 12.1% (2,543.1 MB) |
| Dispatch loop | 5.9% | 4.7% | 9.2% (113.3 MB) | 5.5% (111.3 MB) | 10.0% (2,086.1 MB) |
| Pricing math | 2.7% | 4.3% | 1.9% (23.0 MB) | 1.0% (19.7 MB) | 0.7% (139.7 MB) |
| Store protocols | 0.0% | 0.9% | 0.0% (0.0 MB) | 0.3% (5.3 MB) | 2.0% (426.9 MB) |
| Multimethods | 1.5% | 0.7% | 0.8% (9.5 MB) | 0.0% (0.0 MB) | 0.2% (46.1 MB) |
| Runtime `:pre`/`:post` assertions | 0.0% | 0.0% | 0.0% (0.0 MB) | 0.1% (1.1 MB) | 0.0% (0.0 MB) |
| Malli (startup guard only; 0% in stream) | 1.5% | 1.5% | 1.3% (16.2 MB) | 0.9% (18.0 MB) | 0.1% (17.0 MB) |

Controlled 1,000,000-order ablations (3 interleaved rounds each, JFR off, observed):

| Build variant | Median wall clock | Range (3 rounds) | Delta vs refactor |
| --- | ---: | --- | ---: |
| `proto` (plain-map baseline) | `5.31 s` | `5.28 s` to `5.39 s` | `-2.57 s` |
| `refactor` (baseline refactor) | `7.88 s` | `7.81 s` to `8.09 s` | `0.00 s` |
| `noassert` (all 11 `:pre`/`:post` stripped) | `8.05 s` | `7.75 s` to `8.31 s` | `+0.17 s` (noise) |
| `direct-date` (`LocalDate/parse` replaces `jt/local-date`) | `7.33 s` | `7.28 s` to `7.52 s` | `-0.55 s` |
| `vec-hubkey` (vector key in `HashMap`) | `7.75 s` | `7.61 s` to `7.89 s` | `-0.13 s` |
| `dedup-first` (dedup before `parse-order`) | `8.04 s` | `8.01 s` to `8.06 s` | `+0.16 s` (noise) |
| `three-fixes` (`direct-date` + `vec-hubkey` + `dedup-first`) | `6.89 s` | `6.82 s` to `6.91 s` | `-0.99 s` |

## What limits the number

The profiles identify candidate costs; only matched ablations isolate timing changes:

- Date conversion: the wrapper accounted for `2.43 GB` of weighted allocation samples (`11.6%`). Replacing it with `LocalDate/parse` recovered `0.55 s` in the matched timing runs.
- Record equality: `HubKey.seq` accounted for `1.77 GB` of weighted allocation samples (`8.4%`). Record objects themselves accounted for `0.55%` (`114.6 MB`). The vector-key ablation recovered `0.13 s`.
- Intermediate evaluation maps: passing context maps through 10 steps and building unused trace data are suspects. The `1.58 s` remainder is `2.57 s - 0.99 s` (inferred). No separate ablation assigned that time to the maps.
- Assertions and Malli: stripping all 11 `:pre`/`:post` maps stayed inside noise (`8.05 s` vs `7.88 s`), and Malli took `0.0%` in the stream.

## Decision informed

Informs [ADR 0002](../decisions/0002-domain-values.md), [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md), and [ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md).

## Reproduce

- Spike folder: [dev/spikes/refactor-gap-jfr-attribution/](../../dev/spikes/refactor-gap-jfr-attribution/) (`jfr_summary.py`, timing logs, and ablation recipe).
- Run `java -XX:StartFlightRecording` on 100,000 orders and parse the `.jfr` output with `python3 jfr_summary.py`.
