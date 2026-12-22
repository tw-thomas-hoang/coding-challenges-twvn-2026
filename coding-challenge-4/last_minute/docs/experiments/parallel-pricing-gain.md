---
aliases: [e02, concurrency-routing-and-pricing]
category: decision-driving
---

# Sequential streaming clears the budget while batched parallel pricing doubles throughput

## Pre-registration

- Question: Does a single-threaded streaming loop finish 1,000,000 orders under 60 seconds, and which concurrency primitives speed up routing and pricing without changing stdout bytes?
- Hypothesis: Sequential execution clears 60 seconds easily, eager sequential routing beats parallel routing on 16 depots, unbatched channels run slower than sequential pricing, and batched multi-core pricing ahead of one writer roughly doubles stream throughput.
- Metric: Wall clock on 100,000-order interleaved runs (median of 5), wall clock on 1,000,000 orders, routing latency across 16 to 1,000 depots, and stdout SHA-256 parity.
- Decision rule: Keep sequential loading, eager sequential routing, and sequential default pricing if 1,000,000 orders finish under 10 seconds with identical output. Keep `core.async` out of production dependencies unless sequential speed fails the budget.
- What would falsify it: Sequential 1,000,000-order runtime approaching 60 seconds, parallel routing winning meaningfully on 16 depots, or any parallel pricing run differing in stdout SHA-256.
- Verdict: Supported. Sequential runs finished in `4.88 s` to `5.12 s` (more than 11 times faster than 60 seconds), while batched virtual-thread pricing reached `2.63 s` with identical stdout.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported).
- Runtime and libraries: OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `metosin/jsonista` `1.0.2`, `org.clojure/core.async` `1.8.741`, `clj-async-profiler` `1.9.0`, `tools.build` `0.10.14` (observed in spike `deps.edn`).
- Routing inputs: real `load/data/roads.json` (16 depots, 22 roads, 120 pairs), synthetic 63-depot graph (1,953 pairs), and synthetic 1,000-depot graph (499,500 pairs).
- Pricing inputs: `orders-100k.jsonl` (5 interleaved runs after 2 warmups; batch size 256) and full `load/orders-1m.jsonl` / `orders-1m.jsonl.gz` (1,000,000 lines, 231.5 MB uncompressed; single runs).

## Command

```bash
cd dev/spikes/parallel-pricing-gain
clojure -M -m spike.e1-e2-e3
clojure -M -m cp.bench
clojure -T:build uber
/usr/bin/time -l java -jar target/engine.jar ../../../../load/data jsonista < orders-1m.jsonl > out.jsonl
```

## Result

Loading all seven data files sequentially took `1.4 ms` (reported). Routing precomputation medians across multiple runs (reported; per-trial ranges were not saved):

| Road graph | Sequential | Fastest parallel variant | Table memory |
| --- | ---: | --- | ---: |
| Real `load/data/roads.json` (16 depots, 120 pairs) | 0.30 ms | `r/fold` 0.24 ms (stays serial below 512 items); `pmap` 0.78 ms (2.6x slower) | ~12 KB |
| Synthetic (63 depots, 1,953 pairs) | 9.25 ms | `r/fold` 6.08 ms (1.5x faster) | ~244 KB |
| Synthetic (1,000 depots, 499,500 pairs) | 324.6 ms | `r/fold` chunk 16: 259.2 ms (1.25x faster) | ~71.7 MB |

Pricing and full 1,000,000-order stream results (100,000-order runs are medians of 5 interleaved trials, reported; 1,000,000-order runs are single runs):

| Workload | Sequential | Unbatched `core.async/pipeline` | Batched `core.async/pipeline` (256) | Batched Java 21 virtual threads (256) |
| --- | ---: | ---: | ---: | ---: |
| 100,000 orders (`e1-e2-e3` harness) | 466.6 ms | 513.4 ms | 193.2 ms | Not run |
| 100,000 orders (`cp.bench` harness) | 433.2 ms | Not run | 178.5 ms (2.43x faster) | 188.9 ms (2.29x faster) |
| 1,000,000 orders, uncompressed uberjar (`time-1m.txt`, observed) | 4.88 s (~204,900 orders/s; 1.57 GB peak RSS) | Not run | Not run | Not run |
| 1,000,000 orders, gzipped stream (`cp.bench`, reported) | 5.12 s (eager routes) / 5.13 s (lazy routes) | Not run | Not run | 2.63 s (1.95x faster) |

Every 100,000-order variant emitted identical SHA-256 prefix `7c88d0d1276b`, and every 1,000,000-order run emitted identical SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` (reported). Two Clojure `1.12.7` failure semantics were also checked on OpenJDK `21.0.2`: a throwing `delay` cached its exception across derefs, while calling `await` on an `:error-mode :fail` agent during an in-flight failure blocked past `600 ms` (reported).

## What limits the number

Java Flight Recorder (JFR) allocation profiling on the sequential loop showed `char[]` buffers at 32.8% of allocations (reported). On the 1,000-depot synthetic graph, merging `499,500` entries into one map on one thread took `~220 ms` (70% of runtime, reported). On the 1,000,000-order gzipped stream, serial decompression, line reading, and single-writer dispatch took `~1.9 s` (reported), capping 18-core speedup at `1.95x`. Virtual threads did not accelerate CPU execution ([OpenJDK proposal 444](https://openjdk.org/jeps/444), reported); spreading batched work across cores delivered the speedup while avoiding extra operating-system threads. A fixed platform-thread pool for pricing was not benchmarked (gap).

## Decision informed

Informs [ADR 0001](../decisions/0001-language-runtime-and-delivery.md), [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md), [ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md), [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), and [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md).

## Reproduce

- Spike folder: [dev/spikes/parallel-pricing-gain/](../../dev/spikes/parallel-pricing-gain/) (`src/spike/e1_e2_e3.clj`, `src/spike/engine.clj`, `src/cp/bench.clj`, `build.clj`, `deps.edn`, `time-1m.txt`).
- Both `spike.e1-e2-e3` and `cp.bench` default to reading the first 100,000 lines directly from `coding-challenge-4/load/orders-1m.jsonl.gz` (or accept an optional slice path argument). For the uberjar command, decompress `coding-challenge-4/load/orders-1m.jsonl.gz` into `orders-1m.jsonl`, then run the commands in the Command section.
