---
aliases: [domain-values-live-rule-change]
category: decision-driving
---

# Checked unit records catch cross-unit mix-ups in tests and production

This spike tests the idea that checked domain records stop accidental unit mix-ups in both tests and production without adding heavy edit friction during a 10-minute live change.

## Pre-registration

- Question: How many edits and test failures does a live signature change take under `plain-maps`, `malli-namespaced-maps`, and `unit-records`, and how does each handle adding Vietnamese dong (VND) to grams?
- Hypothesis: Plain maps need one fewer hunk because they carry no `m/=>` schema, yet silently return a wrong integer on cross-unit addition. Checked `unit-records` catch cross-unit mistakes loudly in both tests and production CLI.
- Metric: Diff hunks (`diff -u`), intermediate edit errors, green test time, and failure behavior when passing `1500 g` as surcharge to `compute-total` alongside `35000` VND.
- Decision rule: Prefer the representation that fails with an explicit domain error in both tests and production CLI, provided a live signature change adds at most one extra hunk.
- What would falsify it: Checked `unit-records` adding severe edit ceremony (>2 extra hunks or slow feedback), or `malli-namespaced-maps` producing explicit domain errors in uninstrumented CLI mode.
- Verdict: Supported. Checked `unit-records` added 1 hunk (`3` vs `2`), went green in `7.3 ms`, and threw `AssertionError: (money? surcharge)` in CLI where `plain-maps` silently returned `37000` and `malli-namespaced-maps` threw `NullPointerException`.

## Setup

- Machine: Apple Silicon laptop, 18 cores (`arm64`), OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `metosin/malli` `0.20.3` (observed).
- Rule change applied across all three namespaces from [the three-way benchmark](domain-values-cost-under-three-percent.md): add a date-effective fuel surcharge cap override (`15%` before `2025-10-01`, `9%` on or after `2025-10-01`) by passing the order `LocalDate` as a fifth argument to `compute-fuel-surcharge`.
- Mistake probe: pass a weight value (`1500 g`) as the second argument to `compute-total` alongside a base fee (`35000` VND) in both uninstrumented CLI mode and Malli-instrumented test mode.
- Inputs: `coding-challenge-4/data` with synthetic high-fuel boards (`26,000` VND petrol) on `2025-09-10` and `2025-10-01`, checked on one pre-change order (`2025-09-15`, expected `2,250` VND) and one post-change order (`2025-10-05`, expected `1,350` VND).

## Command

```bash
cd dev/spikes/domain-values-catch-unit-mixup
clojure -M -m threeway.live-change ../../../../data
CC4_DATA=../../../../data clojure -M:test -e "(require 'threeway.live-cap-test '[clojure.test :as t]) (t/run-tests 'threeway.live-cap-test)"
```

## Result

Code-level live rule change (single trial per option, observed):

| Option | Diff size (`diff -u`) | Initial red failures | Intermediate failures during edit | Green suite time |
| --- | --- | --- | --- | --- |
| `plain-maps` | 2 hunks (`+6` / `-4` lines) | 1 test failure (`2250` vs `1350`) | 1 compile error (`IllegalArgumentException`: Clojure primitive-hinted functions accept at most 4 arguments; required dropping `^long` hints on signature) | `7.3 ms` combined suite (`0.04 ms` REPL check) |
| `malli-namespaced-maps` | 3 hunks (`+6` / `-4` lines, including `m/=>` schema) | 1 test failure (`2250` vs `1350`) | 2 test errors (`:malli.core/invalid-arity`, expected 4 args, got 5) until `m/=>` updated | `7.3 ms` combined suite (`0.08 ms` REPL check) |
| `unit-records` | 3 hunks (`+7` / `-5` lines, including `:pre` and `m/=>`) | 1 test failure (`2250` vs `1350`) | 2 test errors (`:malli.core/invalid-arity`, expected 4 args, got 5) until `m/=>` updated | `7.3 ms` combined suite (`0.10 ms` REPL check) |

Accidental "VND added to grams" mistake probe (observed):

| Option | Test runner (Malli instrumentation where schemas exist) | Production CLI (uninstrumented, `*assert* true`) |
| --- | --- | --- |
| `plain-maps` | No schema check: returned `37000` | Silent wrong answer (`37000`) |
| `malli-namespaced-maps` | Caught: `ExceptionInfo: :malli.core/invalid-input` | Caught by accident: `NullPointerException` (`(long nil)` when `:quote/surcharge-vnd` is missing from `{:parcel/chargeable-g 1500}`) |
| `unit-records` | Caught: `ExceptionInfo: :malli.core/invalid-input` | Caught with domain message: `AssertionError: Assert failed: (money? surcharge)` |

Why `37000`: the probe passes base `35000` and weight `1500` to the total function. The weight occupies the surcharge position. After addition, the total rounds half up to the nearest 1,000 VND: `35000 + 1500 = 36500` becomes `37000` (opened: the spike's `compute-total`). The plain-map version returns a plausible number instead of a unit error.

## What limits the number

Edit count and feedback speed stay tiny across all three options: 2 to 3 hunks and under 10 ms to re-run tests. Error clarity under a 10-minute deadline separates them. Bare `plain-maps` never catches cross-unit addition. Separate `malli-namespaced-maps` catch bad units in tests and throw a raw `NullPointerException` in CLI mode, while merging fields into one shared map would allow silent key swaps. Checked `unit-records` fail with a clear domain message in both environments.

## Decision informed

Informs [ADR 0002](../decisions/0002-domain-values.md) (error clarity and edit ergonomics) and [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md) (keeping `m/=>` and `:pre` in sync on signature changes).

## Reproduce

- Spike folder: [dev/spikes/domain-values-catch-unit-mixup/](../../dev/spikes/domain-values-catch-unit-mixup/) (`deps.edn`, `src/threeway/*.clj`, `test/threeway/live_cap_test.clj`).
- Run both commands in the Command section from inside that spike folder against `coding-challenge-4/data`.
