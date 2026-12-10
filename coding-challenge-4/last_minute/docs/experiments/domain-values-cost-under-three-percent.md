---
aliases: [domain-values-three-way-bench]
category: decision-driving
---

# Checked unit records add under 3 percent on 1,000,000 orders

## Pre-registration

- Question: When all three representations share one fast shell, `LocalDate/parse`, and the same deduplication order, how much slower are `malli-namespaced-maps` and `unit-records` than `plain-maps` on hot functions and 1,000,000 orders?
- Hypothesis: The `plain-maps` option wins microbenchmarks via primitive `long` math, yet name normalization and JSON I/O dominate full orders, shrinking the 1,000,000-order gap below 5% unless `HubKey` stays inside a `HashMap` key.
- Metric: `criterium/quick-benchmark` mean and interquartile range across 6 hot functions, the median 1,000,000-order wall clock (3 interleaved rounds), the 100,000-order Malli instrumentation ratio (5 rounds), and stdout SHA-256 parity.
- Decision rule: Keep the `unit-records` option with vector `HashMap` keys competitive on speed if its 1,000,000-order cost stays under 5% over `plain-maps` with identical SHA-256. Keep Malli instrumentation test-only if the instrumented ratio exceeds 1.1x on 100,000 orders.
- What would falsify it: Checked `unit-records` exceeding 5% overhead on 1,000,000 orders, any variant differing in stdout SHA-256, or Malli instrumentation adding negligible cost in production.
- Verdict: The checked-record variant with a vector key added `+2.4%` (`+112.8 ms`) over plain maps in the warmed, in-memory benchmark. Namespaced maps added `+2.8%` (`+131.5 ms`). Their ranges overlap, so the two checked representations tie on speed. Active Malli instrumentation made the 100,000-order run about 18% longer.

## Setup

- Machine: Apple Silicon laptop, 18 cores (`arm64`), OpenJDK `21.0.2`, Clojure `1.12.7.1681` (observed).
- Libraries: `metosin/jsonista` `1.0.2`, `metosin/malli` `0.20.3`, `org.clojure/data.csv` `1.1.0`, `criterium` `0.4.6` (observed).
- Variants sharing identical JSON I/O, `LocalDate/parse`, eager all-pairs routes, and dedup-before-parse streaming. These are spike-harness conditions: the delivered `last_minute/` CLI (`shell.stream` and `core.routes`) instead parses orders before deduplication, caches routes on demand in a `ConcurrentHashMap`, and flushes per line on OpenJDK 25.0.2:
  1. Plain maps (`plain-maps`): unqualified keys and `^long` primitive math.
  2. Namespaced maps (`malli-namespaced-maps`): namespaced keys (`:parcel/weight-g`, `:quote/base-vnd`) with `m/=>` schemas, timed uninstrumented and instrumented (5 warmed interleaved 100,000-order runs).
  3. Unit records (`unit-records`): checked `defrecord` types (`WeightGrams`, `MoneyVnd`, `DistanceKm`, `HubKey`) with `:pre`/`:post`, timed with both `[HubKey LocalDate]` and `[slot hub-name day]` as the `HashMap` key.
- Inputs: `load/data` with `orders-100k.jsonl` and `load/orders-1m.jsonl` (in-memory lines, 3 interleaved rounds after warmup).

## Command

```bash
cd dev/spikes/domain-values-cost-under-three-percent
clojure -M -m threeway.bench ../../../../load/data orders-100k.jsonl orders-1m.jsonl
```

## Result

All four variants emitted identical stdout: SHA-256 `7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3` on 100,000 orders and `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` on 1,000,000 orders (observed).

Hot-function microbenchmarks with `criterium/quick-benchmark` (mean and interquartile range, observed):

| Function | `plain-maps` | `malli-namespaced-maps` (CLI) | `unit-records` (`:pre`/`:post` on) |
| --- | ---: | ---: | ---: |
| `volumetric-weight-g` | `2.7 ns` (2.6 to 2.9) | `17.0 ns` (16.8 to 17.5) | `23.7 ns` (23.4 to 24.3) |
| `chargeable-weight-g` | `2.8 ns` (2.7 to 2.9) | `18.5 ns` (18.4 to 18.7) | `39.7 ns` (39.3 to 40.4) |
| `compute-base-fee` | `28.5 ns` (28.3 to 28.7) | `29.6 ns` (29.2 to 30.0) | `52.4 ns` (52.0 to 52.6) |
| `compute-fuel-surcharge` | `31.1 ns` (30.9 to 31.3) | `34.9 ns` (34.4 to 35.5) | `60.0 ns` (59.6 to 60.3) |
| `compute-total` | `2.8 ns` (2.7 to 2.9) | `19.3 ns` (19.1 to 19.4) | `56.2 ns` (55.9 to 56.4) |
| `evaluate-order` (1 full order) | `2,263.9 ns` (2,219.6 to 2,333.3) | `2,287.5 ns` (2,276.2 to 2,305.0) | `2,296.0 ns` (2,264.7 to 2,346.7) |

Enabling Malli instrumentation raised `compute-total` from `19.3 ns` to `180.8 ns` (interquartile range `178.1` to `183.1 ns`, observed). Across 5 warmed interleaved 100,000-order runs (verified throwing on bad units), `malli-namespaced-maps` ran `436.7 ms` uninstrumented (`436.0` to `445.6 ms`) versus `517.3 ms` instrumented (`513.9` to `518.8 ms`, `1.18x` slower, observed).

Full 1,000,000-order interleaved runs (3 rounds, warmed JVM, in-memory lines, observed):

| Variant | Median (3 rounds) | Range | Delta vs `plain-maps` |
| --- | ---: | --- | ---: |
| `plain-maps` | `4,668.9 ms` | `4,654.3 ms` to `4,683.9 ms` | `0.0 ms` |
| `unit-records` (vector `HashMap` key) | `4,781.7 ms` | `4,701.1 ms` to `4,794.4 ms` | `+112.8 ms` (+2.4%) |
| `malli-namespaced-maps` (CLI uninstrumented) | `4,800.4 ms` | `4,790.7 ms` to `4,807.6 ms` | `+131.5 ms` (+2.8%) |
| `unit-records` (`HubKey` record key) | `5,097.7 ms` | `5,079.9 ms` to `5,107.8 ms` | `+428.8 ms` (+9.2%) |

The two checked representations are nearly tied in this warmed, in-memory spike (OpenJDK 21, eager routes, dedup-before-parse). Do not read the `+2.4%` representation delta as a direct measurement of the delivered `last_minute/` CLI (`9.39 s` README baseline / `9.94 s` cold-read audit on OpenJDK 25.0.2 with `flush-per-line`, reported), which runs a different stream shell and route cache.

## What limits the number

Microbenchmark gaps of `20 ns` to `53 ns` disappear inside full order evaluation (`2,264 ns` to `2,296 ns`, overlapping ranges) because Vietnamese name normalization, address lookups, and JSON serialization dominate total work. Avoiding `defrecord` equality inside the `HashMap` key (`HubKey.seq`, traced in [the Java Flight Recorder (JFR) attribution experiment](refactor-gap-jfr-attribution.md)) recovered `316 ms` of the `429 ms` record overhead.

## Decision informed

Informs [ADR 0002](../decisions/0002-domain-values.md) (confirming under 3% cost for both `unit-records` with vector keys and `malli-namespaced-maps`) and [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md) (keeping Malli instrumentation in tests only).

## Reproduce

- Spike folder: [dev/spikes/domain-values-cost-under-three-percent/](../../dev/spikes/domain-values-cost-under-three-percent/) (`deps.edn`, `src/threeway/*.clj`).
- Decompress `coding-challenge-4/load/orders-1m.jsonl.gz`, build `orders-100k.jsonl`, and run the command in the Command section.
