---
aliases: [virtual-threads-with-locking]
category: decision-driving
---

# JDK Enhancement Proposal 491 in OpenJDK 25 eliminates virtual-thread pinning under Clojure locking

This spike tests the idea that upgrading from OpenJDK 21 to OpenJDK 25 removes virtual-thread carrier pinning inside Clojure's `locking` blocks without changing stdout bytes.

## Pre-registration

- Question: On the batched parallel-pricing path, how do OpenJDK `21.0.2` and OpenJDK `25.0.2` compare on carrier-thread pinning (`jdk.VirtualThreadPinned`) and throughput when Clojure's `locking` wraps shared work or a blocking park?
- Hypothesis: On OpenJDK `21.0.2`, parking inside Clojure's `(locking ...)` pins carrier threads on every batch and degrades throughput. On OpenJDK `25.0.2`, [JDK Enhancement Proposal (JEP) 491](https://openjdk.org/jeps/491) (`opened`, shipped in Java Development Kit (JDK) 24) unmounts virtual threads cleanly inside `synchronized`, eliminating `locking` pin events and restoring lock-free throughput while keeping the output byte-identical.
- Metric: The count and duration of `jdk.VirtualThreadPinned` Java Flight Recorder (JFR) events (separated into `locking`-park pins versus one-time warmup classloading pins), the median 100,000-order wall clock and min/max spread across 5 warmed runs, throughput (orders/s), and the stdout SHA-256 `7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3`.
- Decision rule: Keep OpenJDK `25.0.2` as the pinned runtime and document that JEP 491 removes the `locking` pinning hazard if `25.0.2` records `0` `locking`-park pins and beats `21.0.2` under `locking-park` with identical output.
- What would falsify it: OpenJDK `25.0.2` still recording carrier-thread pins inside `locking` or running slower than `21.0.2` under `locking-park`, or any SHA-256 mismatch.
- Verdict: Supported. OpenJDK `21.0.2` recorded `2,737` `locking`-park pin events (`6,936.61 ms` total pinned time) and lost `19.4%` throughput (`200.8 ms` vs `161.9 ms`). OpenJDK `25.0.2` recorded `0` `locking`-park pin events and matched its own lock-free speed (`158.6 ms` vs `158.4 ms`, `26.6%` faster than `21.0.2`).

## Setup

- Machine: Apple Silicon laptop, 18 cores (`arm64`), Clojure `1.12.7`, `metosin/jsonista` `1.0.2`, `org.clojure/data.csv` `1.1.0` (observed).
- JDKs compared: `openjdk-21.0.2` versus `openjdk-25.0.2`, the chosen Long-Term Support (LTS) release from [JVM version choice](jvm-version-choice.md).
- Workload: `orders-100k.jsonl` (`100,000` orders from `load/orders-1m.jsonl.gz`) split into `391` batches of `256` orders priced concurrently via `Executors/newVirtualThreadPerTaskExecutor`, then serially dispatched and hashed (`2` warmups plus `5` timed runs = `7` full executions = `2,737` batches per JFR recording).
- Three modes tested under `-XX:StartFlightRecording=settings=profile,jdk.VirtualThreadPinned#threshold=0ms`:
  1. Lock-free (`no-locking`): eager read-only route map, zero `locking`.
  2. Contended CPU lock (`locking-cpu`): shared mutable route `HashMap` wrapped in Clojure's `(locking lock-obj ...)` per routed order.
  3. Park inside lock (`locking-park`): each batch parks for `2 ms` (`Thread/sleep`) inside its own `(locking local-lock ...)` block (zero logical contention, isolating `synchronized` carrier pinning).

## Command

```bash
cd dev/spikes/virtual-threads-with-locking
clojure -J-XX:StartFlightRecording=settings=profile,filename=vt.jfr,jdk.VirtualThreadPinned#threshold=0ms \
  -M -m vtlock.bench ../../../../load/data orders-100k.jsonl locking-park 5
python3 jfr_pins.py "$(which jfr)" vt.jfr
```

## Result

All six runs emitted identical stdout SHA-256 `7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3` (observed):

| OpenJDK version | Mode | Median (5 runs) | Min to max spread | Throughput | `locking`-park pins | Other JFR pins (warmup) | Total pinned time |
| --- | --- | ---: | --- | ---: | ---: | ---: | ---: |
| `openjdk-21.0.2` | `no-locking` | `161.9 ms` | `135.2` to `266.2 ms` | `617,739 orders/s` | `0` | `0` | `0.00 ms` |
| `openjdk-21.0.2` | `locking-cpu` | `190.0 ms` | `168.5` to `229.1 ms` | `526,292 orders/s` | `0` | `0` | `0.00 ms` |
| `openjdk-21.0.2` | `locking-park` | `200.8 ms` | `191.5` to `220.0 ms` | `497,940 orders/s` | `2,737` | `0` | `6,936.61 ms` |
| `openjdk-25.0.2` | `no-locking` | `158.4 ms` | `135.4` to `197.2 ms` | `631,499 orders/s` | `0` | `63` | `21.02 ms` |
| `openjdk-25.0.2` | `locking-cpu` | `169.7 ms` | `165.8` to `201.8 ms` | `589,366 orders/s` | `0` | `53` | `31.86 ms` |
| `openjdk-25.0.2` | `locking-park` | `158.6 ms` | `150.0` to `198.2 ms` | `630,330 orders/s` | `0` | `62` | `40.34 ms` |

On OpenJDK `21.0.2`, every single one of the `2,737` batches under `locking-park` pinned a carrier thread (`max_pinned_ms = 8.27 ms`), slowing throughput by `19.4%`. On OpenJDK `25.0.2`, `0` of `2,737` `locking`-park batches pinned a carrier thread, and wall clock stayed identical to `no-locking` (`158.6 ms` vs `158.4 ms`). Even under contended `locking-cpu`, OpenJDK `25.0.2` ran `12.0%` faster than `21.0.2` (`169.7 ms` vs `190.0 ms`).

## What limits the number

Stack-trace inspection of the `53` to `63` tiny JFR pin events on OpenJDK `25.0.2` (`21` to `40 ms` total across 7 runs) confirmed that `0` involved `Thread/sleep` or `locking`; all occurred during one-time warmup classloading and first-call initialization (`BuiltinClassLoader.loadClass`, `JsonFactory._createParser`, `price-line`), which still pin carrier threads across native class-init frames (observed). Meanwhile, pure lock contention (`locking-cpu`) still serializes access to one shared `HashMap`, so immutable eager route maps remain faster than any shared lock (`158.4 ms` vs `169.7 ms`).

## Decision informed

Informs [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) (safe Clojure `locking` under virtual threads on JDK 25 while still preferring lock-free eager routes) and [ADR 0001](../decisions/0001-language-runtime-and-delivery.md) (reinforcing the move to `openjdk-25.0.2`).

## Reproduce

- Spike folder: [dev/spikes/virtual-threads-with-locking/](../../dev/spikes/virtual-threads-with-locking/) (`deps.edn`, `src/vtlock/bench.clj`, `jfr_pins.py`).
- Extract `orders-100k.jsonl` from `coding-challenge-4/load/orders-1m.jsonl.gz` and run the command in the Command section on both `openjdk-21.0.2` and `openjdk-25.0.2`.
