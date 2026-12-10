---
aliases: [e01]
category: decision-driving
---

# Binary search beats sorted-map lookup for effective-dated boards

## Pre-registration

- Question: Which in-memory index finds the latest effective-dated board on or before a query date fastest without per-lookup allocation?
- Hypothesis: A sorted array queried with `Arrays/binarySearch` beats Clojure's `sorted-map` with `rsubseq` because `rsubseq` allocates a sequence on every call. A dense per-day `HashMap` matches binary search only inside a fixed horizon.
- Metric: Mean lookup latency (`criterium/quick-benchmark`) across 4 boards and 64 boards, plus pass count over 500 property-test trials against a linear scan.
- Decision rule: Pick the fastest structure that passes all 500 trials and needs no fixed date horizon.
- What would falsify it: `sorted-map` matching binary search latency without extra allocation, or binary search failing any property trial.
- Verdict: Supported. Sorted-vector binary search passed 500 of 500 trials, ran 4.9 times to 6.1 times faster than `rsubseq`, and tied the dense per-day `HashMap` at 64 boards (`22.7 ns` vs `23.0 ns`) while requiring no fixed date horizon.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported).
- Runtime and libraries: OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `org.clojure/test.check` `1.1.3`, `criterium` `0.4.6` (observed in spike `deps.edn`).
- Inputs: 500 generated property-test trials (seed 42, 1 to 30 boards across 400 days) compared against a linear scan. Microbenchmarks ran `criterium/quick-benchmark` on 4 boards and 64 boards queried at `2025-11-11`.

## Command

```bash
cd dev/spikes/board-lookup-binary-search
clojure -M -m spike.e1-e2-e3
```

## Result

All three structures passed 500 of 500 trials against the linear scan (reported). Mean latency from `criterium/quick-benchmark` (reported; per-trial spread was not saved in the summary log):

| Lookup structure | 4 boards (mean) | 64 boards (mean) | Correctness (500 trials) |
| --- | ---: | ---: | --- |
| `sorted-map` with `rsubseq` | 95.8 ns | 111.6 ns | 500/500 pass |
| Sorted vector with `Arrays/binarySearch` | 15.7 ns | 22.7 ns | 500/500 pass |
| Precomputed per-day `HashMap` | 22.2 ns | 23.0 ns | 500/500 pass |

At 64 boards, sorted-vector binary search (`22.7 ns`) and the dense per-day `HashMap` (`23.0 ns`) differ by `0.3 ns` with no saved spread, so speed is a tie. Binary search wins because it needs no fixed calendar horizon, while beating `sorted-map` with `rsubseq` by 4.9x to 6.1x ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)).

## What limits the number

Every `rsubseq` call invokes `PersistentTreeMap.seqFrom` and allocates a new sequence object (reported). Binary search allocates nothing. Across 1,000,000 orders with a handful of board lookups each, total lookup time stays well under `0.1 s` (inferred), so optimizing lookup further cannot move total wall clock.

## Decision informed

Informs [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), which uses one shared sorted-vector binary search for both fuel-price boards and hub-capacity boards.

## Reproduce

- Spike folder: [dev/spikes/board-lookup-binary-search/](../../dev/spikes/board-lookup-binary-search/) (`src/spike/e1_e2_e3.clj`, `src/spike/engine.clj`, `deps.edn`).
- Run `clojure -M -m spike.e1-e2-e3` from inside that spike folder with `coding-challenge-4/data` available.
