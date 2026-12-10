---
aliases: [e10]
category: decision-driving
---

# Opt-in explain-a-quote trace leaves trace-off intact while tap drops events

This spike tests two design ideas before implementation: whether an opt-in `--trace` flag leaves trace-off cost near zero, and whether Clojure's `tap>` can carry complete trace streams without dropping events.

## Pre-registration

- Question: How much does an opt-in `--trace` stream cost on 1,000,000 orders, does trace-off match the baseline, and can Clojure's `tap>` replace a trace file?
- Hypothesis: Keeping trace serialization behind an opt-in flag leaves trace-off within noise of the baseline with identical stdout. Turning `--trace` on doubles wall clock, while `tap>` drops events under burst load because its queue holds 1,024 items.
- Metric: Median 1,000,000-order wall clock (3 runs per mode), stdout SHA-256 parity, trace file size, trace-fidelity mismatch count, and retained event count out of 2,000 rapid `tap>` calls.
- Decision rule: Ship `--trace` only if trace-off stays within `0.2 s` of baseline with identical stdout. Use a synchronous `BufferedWriter` instead of `tap>` whenever `tap>` drops any event.
- What would falsify it: Trace-off slowing down meaningfully or altering stdout, trace-on breaking the 60-second budget, or `tap>` retaining all 2,000 burst events.
- Verdict: Supported. Trace-off stayed within `0.09 s` of baseline (`5.11 s` vs `5.02 s`), trace-on finished in `10.71 s` (`1.37 GB`), and `tap>` dropped `975` of `2,000` events.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported).
- Runtime and libraries: OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `metosin/jsonista` `1.0.2`, [Portal](https://github.com/djblue/portal) `0.69.2`, [Clerk](https://github.com/nextjournal/clerk) `0.18.1158`, `clj-kondo` `v2026.10.26` (observed in spike `deps.edn`).
- Inputs: `load/orders-1m.jsonl.gz` (1,000,000 orders, 3 runs per mode), `examples/worked-examples.json`, `demo-dup-changed.jsonl` (3-line changed-payload duplicate case), and 2,000 rapid `tap>` events into a `2 ms` consumer.

## Command

```bash
cd dev/spikes/explain-a-quote-cost
clojure -T:build uber
gzcat ../../../../load/orders-1m.jsonl.gz | /usr/bin/time -l java -jar target/engine-e10.jar ../../../../load/data > out.jsonl
gzcat ../../../../load/orders-1m.jsonl.gz | /usr/bin/time -l java -jar target/engine-e10.jar ../../../../load/data --trace trace.jsonl > out-trace.jsonl
clojure -M -m spike.e10-tap-demo tap-drop
```

## Result

Wall clock and peak resident set size on 1,000,000 orders (observed directly in spike `time-*.txt` logs):

| Mode | Raw runs (wall clock) | Median | Peak resident set |
| --- | --- | ---: | --- |
| Baseline jar (same day) | `5.02 s`, `5.01 s` (warm; run 1 at `10.46 s` included a `mise` JDK download) | 5.02 s | 1.89 GB to 1.90 GB |
| Traced jar, `--trace` off | `5.58 s`, `5.11 s`, `4.99 s` | 5.11 s | 1.53 GB to 1.60 GB |
| Traced jar, `--trace` to file | `10.71 s`, `10.70 s`, `10.77 s` | 10.71 s | 1.62 GB |

Additional findings (reported from the spike run):

- Output integrity: stdout stayed byte-identical across all three modes (same SHA-256).
- Trace size: `1.37 GB` raw JSON Lines, `66.0 MB` gzipped. The `slipped_days` arrays made up 35% of trace bytes because `805,174` orders slipped at least 1 day (`2,799,684` entries; `2.80` average slips, maximum `6` days).
- Trace-fidelity check: `0` mismatches across `1,000,000` lines (`8.79 s`), all 19 worked-example blocks (under `0.5 s`), and the 3-line changed-payload duplicate demo (`26.0 ms`). Because that check reuses the engine's own rules, it verifies trace reporting only, never brief correctness.
- Tap drop test: `2,000` rapid taps into a `2 ms` consumer kept `1,025` items and dropped `975` (`clojure.core/tap>` in [`clojure/core.clj`](https://raw.githubusercontent.com/clojure/clojure/clojure-1.12.0/src/clj/clojure/core.clj) uses non-blocking `.offer` on a 1,024-slot queue; observed).
- Load-file coverage gap: `orders-1m.jsonl` contained `805,174` slips, `483,353` routes of 4+ depots, `9,679` rejections (`4,925` `BAD_WEIGHT`, `2,821` `UNKNOWN_WARD`, `1,933` `NO_ROUTE`), `0` merger-crossing slips (all dated `2025-11-11`), and `0` changed-payload duplicates among `49,884` repeats.

## What limits the number

Writing `1.37 GB` of JSON trace lines doubled wall clock from `5.11 s` to `10.71 s` while staying far under 60 seconds. The trace also surfaced a hot-key case on `2025-11-11`: the Ho Chi Minh motorbike hub reached `86,997,647 g` of its `87,000,000 g` daily cap, slipping `sale-0135441` (`4,497 g`) to the next day.

## Decision informed

Informs [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) (synchronous `BufferedWriter` for complete traces; `tap>` limited to small slices) and [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) (hot-hub skew evidence).

## Reproduce

- Spike folder: [dev/spikes/explain-a-quote-cost/](../../dev/spikes/explain-a-quote-cost/) (`src/spike/engine_e10.clj`, `src/spike/e10_verify.clj`, `src/spike/e10_tap_demo.clj`, `demo-dup-changed.jsonl`, `time-*.txt`).
- Build the uberjar inside that folder and run the commands in the Command section against `coding-challenge-4/load/`.
