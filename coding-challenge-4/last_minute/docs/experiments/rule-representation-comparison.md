---
aliases: [rule-representation-comparison]
category: decision-driving
---

# Plain EDN tables beat rule libraries by 62 to 95 times across five policies

The prototypes compare plain Extensible Data Notation (EDN) tables, a small domain-specific language (DSL) interpreter, a rule engine and a statechart library for future policies. A write-ahead log (WAL) supports the replay trials. None of these policies is a submission feature.

## Pre-registration

*Status: criteria recorded after execution.* The prototypes ran before this experiment record was written.

- Question: Across five post-submission policies (`capacity-hold`, `price-lock-window`, `pickup-cutoff`, `capacity-calendar`, and `late-board-correction`), how do `plain-edn-tables`, `data-dsl-interpreter`, and rule or statechart libraries compare on speed, rule-add time, blind-read accuracy, and defects?
- Hypothesis: Plain EDN tables will run fastest and stay smallest; a small data DSL will trade modest overhead for zero code edits when adding novel rule columns; external rule and statechart libraries will add heavy per-order overhead and guard ceremony when rules do not need multi-step chaining.
- Metric: Median per-order runtime on the real `100,000`-order 11.11 slice (3 warmed runs), rehearsed rule-add time and lines changed, same-model blind-read accuracy over `30` standalone test cases, library defects caught by property tests, and disabled-policy `1,000,000`-order SHA-256 parity.
- Decision rule: Pick the simplest representation that stays far inside the 60-second 1,000,000-order budget, passes all four test levels, and keeps live rule edits under 5 minutes under developer ownership.
- What would falsify it: A rule or statechart library staying within `2x` of plain EDN tables without guard bugs, or plain EDN tables failing blind-read checks broadly or taking longer than a rule library to extend.
- Verdict: Plain tables had the lowest evaluation times in the tested extension prototypes. Enabled-policy timing at 1,000,000 orders is unverified; the full-length checks disabled the policies. Readability is unresolved: EDN scored `19/20` and the interpreter scored `10/10` on different cases with a same-model reader. The interpreter trades fewer evaluator edits in the rehearsals for `1.5x` to `2.4x` the evaluation time.

## Setup

- Source records: measured results taken directly from [docs/extensions/README.md](../extensions/README.md) and its four per-policy proposals (`capacity-hold`, `price-lock-window`, `pickup-cutoff-and-capacity-calendar`, and `late-board-correction`; all observed in throwaway Clojure `1.12.7` prototypes on OpenJDK `21`).
- Architectural constraints enforced across every representation: clock-free expiry and cut-off checks, per-hub `atom` or `dosync` refs (no `agent`), and append-only WAL replay through the same pure functions.
- Workload: real `100,000`-order 11.11 slice (`98,988` valid quoted orders; `188,078` hold commands for `capacity-hold`), `3` warmed runs per variant, plus a disabled-policy `1,000,000`-order parity sweep against SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012`.
- Blind-read check: a fresh reader on the same model and vendor received standalone EDN and interpreter specs without evaluator code. The reader predicted 30 cases: 20 EDN cases and 10 different capacity-hold interpreter cases. No matched comparison or independent human review has run.

## Command

```bash
# See dev/spikes/rule-representation/README.md for all four rerun blocks
SPIKE="../last_minute/dev/spikes/rule-representation/capacity-hold"
mise exec -- clojure -Sdeps "{:paths [\"src\" \"$SPIKE/src\" \"$SPIKE/test\"] :deps {com.fulcrologic/statecharts {:mvn/version \"1.4.0\"} org.clojure/test.check {:mvn/version \"1.1.1\"}}}" \
  -M -e "(require 'ch.bench) (ch.bench/run-all!)"
```

## Result

Per-order runtime (median of 3 warmed runs on the `100,000`-order slice), rehearsed rule-add effort, and same-model blind-read scores (observed):

| Policy | `plain-edn-tables` | `data-dsl-interpreter` | Library candidate | Rehearsed rule-add (`plain` / `DSL` / `library`) | Same-model blind read |
| --- | --- | --- | --- | --- | --- |
| `capacity-hold` (state machine) | `2.87 µs/order` atom (`2.53 µs` WAL) | `4.24 µs/order` atom (`3.82 µs` WAL) | `fulcrologic/statecharts` `1.4.0`: `178.82 µs/order` (`62x`) | `~5 min` / `~4 min` (0 code) / `~12 min` | `10/10` (DSL) |
| `price-lock-window` (decision table) | `1.28 µs/order` combined | `2.35 µs/order` combined | `odoyle-rules` `1.3.1`: `93.27 µs/order` (`73x`) | `~5 min` (3 EDN + 4 code) / `~3 min` (0 code) / `~15 min` | `4/4` (EDN) |
| `pickup-cutoff` and `capacity-calendar` | `1.28 µs/order` combined | `2.35 µs/order` combined | `odoyle-rules` `1.3.1`: `93.27 µs/order` (`73x`) | `~2 min` (2 EDN, 0 code) / `~2 min` (3 EDN, 0 code) / `~10 min` | `5/6` (EDN) |
| `late-board-correction` (decision table) | `192.1 ns/order` (`19.01 ms` total) | `459.0 ns/order` (`45.43 ms` total) | `odoyle-rules` `1.3.1`: `18.25 µs/order` (`95x`) | `~2 min` (+5 EDN, +2 code) / `~1 min` (0 code) / `~4 min` | `10/10` (EDN) |

Disabled-policy `1,000,000`-order checks all matched SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` (`7,949.3 ms` holds off, `7,700.5 ms` price-lock off, `7,791.5 ms` cut-off and calendar off, `7,754.8 ms` no late revisions; all observed).

Four concrete defects and table smells surfaced during testing and blind reads (observed):

- Working-memory leak (`fulcrologic/statecharts` `1.4.0`): Level 3 property tests failed on the first run because working memory kept prior `:delta-held` outputs across unhandled duplicate `:request` events until transient keys were cleared before every `process-event!`.
- Sibling-guard overlap (`odoyle-rules` `1.3.1`): adding new exception or waiver rules fired overlapping rules until sibling fallback rules gained explicit negative `:when` guards.
- Missing explicit action (`capacity-calendar` EDN): omitting `:action :scaled-cap` on the typhoon row caused the sole blind-read miss (`29/30` overall), even though the reader predicted the exact `4,000,000 g` cap.
- Over-broad catch-all (`capacity-hold` DSL): a `:when true` catch-all on `:request->rejected-cap` mapped zero-weight input to `:over-capacity`.

## What limits the number

The library prototypes project to about `18 s` to `179 s` per 1,000,000 orders (inferred). The low end alone does not exceed 60 seconds. Plain tables and the interpreter project to `0.2 s` to `4.2 s` (inferred). These are policy costs, not enabled-policy whole-engine timings. Edit durations are single-developer rehearsals. The two reading scores use different policies and cannot rank human readability.

## Decision informed

Informs [ADR 0009](../decisions/0009-where-business-rules-live.md), which proposes plain tables for developer-owned extension policies and defers the interpreter pending matched readability evidence.

## Reproduce

- Spike folder: [dev/spikes/rule-representation/](../../dev/spikes/rule-representation/) (`README.md`, `capacity-hold/`, `time-and-calendar/`, `late-board/`, `blind-read/`, `verify_1m_disabled.clj`).
- Follow the four command blocks in [dev/spikes/rule-representation/README.md](../../dev/spikes/rule-representation/README.md) against `coding-challenge-4/load/orders-1m.jsonl.gz`.
