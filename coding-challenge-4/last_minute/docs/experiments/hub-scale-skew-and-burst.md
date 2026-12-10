---
aliases: [e07-replacement]
category: problem-exploration
---

# Hot-hub skew concentrates probe work and limits measured partition gains

In this spike, 37 generated hubs did not guarantee useful parallelism: the steepest skew left 8-thread dispatch only `1.23x` faster than the single-writer loop. The question is how hub count, demand skew, and burst timing change allocator work and promised-date slips. The supplied fixture has seven hubs; the generated scenarios explore up to 37. Neither set establishes production demand.

## Pre-registration

The question and interpretation below describe the recorded exploratory study. No timestamped pre-execution protocol is established here, so the study is not presented as preregistered.

- Question: How do hub count (up to 34 motorbike plus 3 truck hubs), Zipf-like hub skew, and an 11.11-style burst affect slips and run time? How well do busiest-hub order and probe shares explain measured partition gains?
- Hypothesis: Expanding from 7 to 37 hubs can spread uniform traffic across more partitions, while skew and concentrated arrivals can overload one hub. If orders had equal processing cost, `1 / busiest-hub order share` would describe an idealized limit for the parallel allocation stage. First-fit scanning makes that equal-cost assumption doubtful.
- Metric: Slipped-order share, mean and max slip days, total day-probes, busiest-hub order share (`p_max`) and probe-work share (`w_max`), full 100,000-order wall clock (median of 3 runs), serial vs 8-thread partitioned dispatch medians (5 interleaved rounds), and exact parity count. The fixture anchor also includes a full 1,000,000-order run.
- Decision rule: Retrospectively, the original `speed-up <= 1 / p_max` comparison held in all measured scenarios, and the steep-skew cases fell below `1.5x`. Those observations inform retaining `single-host-standby` as ADR 0007's primary 20,000,000-order recommendation and choosing demo contrasts. They neither validate a 20,000,000-order run nor establish universal acceptance thresholds.
- What would falsify it: Exact-parity runs above `1 / p_max` would challenge the equal-cost model, not the correctness of partitioning. Steep-skew gains above `2.0x` without deep backlog tails would challenge the expectation of small gains in that workload. These are questions for further runs, not claims that the historical study fixed rejection criteria in advance.
- Verdict: All 10 scenarios satisfied `speed-up <= 1 / p_max` with `0` parity mismatches. At Zipf `s = 2.0`, Ho Chi Minh took `43.2%` of orders (`1 / p_max = 2.31x`) yet accounted for `86.9%` of all day-probes (`1 / w_max = 1.15x`), with max slips of `131` days and 8-thread speed-up of `1.23x`.

## Setup

- Machine: Apple Silicon laptop, 18 cores (`arm64`), OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `metosin/jsonista` `1.0.2`, `org.clojure/data.csv` `1.1.0` (observed).
- Synthetic datasets (seeded with `20251111`, obeying all brief section 2.1 rules): 63 old provinces mapped onto `4`, `16`, or `34` active post-merger provinces plus `3` truck regions (`7`, `19`, or `37` total hubs), connected 63-depot `roads.json`, complete monotonic `capacity.json` (`40,000 kg/day` total fleet capacity split 70% motorbike / 30% truck), and `100,000` orders per scenario (`500 g` to `4,500 g`, 70% same-province motorbike / 30% inter-province truck).
- Three factors varied: hub count (`7`, `19`, `37` uniform on `2025-11-11`), Zipf origin skew (`s = 0.0`, `1.0`, `1.5`, `2.0` on `37` hubs, rank 1 = Ho Chi Minh), and arrival shape (`steady-7d` over `2025-11-08` to `2025-11-14`, `burst-5x` with 50% on `2025-11-11`, and `burst-1111` with 100% on `2025-11-11`, all at `s = 1.0`).
- Fixture anchors: `load/orders-1m.jsonl` first `100,000` lines (`real-load-100k`) and full `1,000,000` lines (`real-load-1m`), both with `7` hubs. The `real-load-*` names identify supplied fixture scenarios, not verified production traces. The `37`-hub cases are generated extensions.
- Dispatch comparison: single-writer loop vs 8-thread fixed pool running one arrival-ordered allocator per post-merger hub (`5` interleaved rounds after `2` warmups), asserting zero `(order_id, pickup_date, promised_date, reason)` mismatches.

## Command

```bash
cd dev/spikes/hub-scale-skew-and-burst
python3 generate_scenarios.py ../../../.. "$TMPDIR/cc4-hub-ext"
clojure -M -m hubext.bench "$TMPDIR/cc4-hub-ext/manifest.json" ../../../../load/data "$TMPDIR/cc4-hub-ext/real-100k.jsonl"
```

## Result

All 10 scenarios produced `0` parity mismatches between single-writer and 8-thread partitioned dispatch (observed):

| Scenario | Hubs | Slipped % | Avg / Max slip | Total day-probes | Busiest hub (`p_max`, `1 / p_max`) | Probe share (`w_max`, `1 / w_max`) | Full-run median (100k except 1M row) | Serial vs 8-thread dispatch (5-run median) | Observed speed-up |
| --- | ---: | ---: | --- | ---: | --- | --- | ---: | --- | ---: |
| `hubs-7-uniform` | 7 | 84.0% | `2.76` / `9 d` | `376,115` | `motorbike:hà nội` (`17.6%`, `5.67x`) | `20.9%` (`4.78x`) | `235.3 ms` | `40.5 ms` vs `20.2 ms` | `2.00x` |
| `hubs-19-uniform` | 19 | 84.1% | `2.85` / `9 d` | `384,516` | `truck:nam` (`14.9%`, `6.72x`) | `20.0%` (`5.01x`) | `232.2 ms` | `45.6 ms` vs `22.4 ms` | `2.03x` |
| `hubs-37-uniform` | 37 | 84.1% | `2.71` / `8 d` | `370,691` | `truck:bắc` (`13.2%`, `7.56x`) | `16.6%` (`6.01x`) | `251.4 ms` | `42.9 ms` vs `24.0 ms` | `1.79x` |
| `hubs-37-zipf-1.0` | 37 | 84.0% | `7.67` / `51 d` | `867,115` | `motorbike:hồ chí minh` (`16.8%`, `5.95x`) | `50.8%` (`1.97x`) | `272.7 ms` | `75.8 ms` vs `44.4 ms` | `1.71x` |
| `hubs-37-zipf-1.5` | 37 | 85.5% | `18.24` / `93 d` | `1,923,548` | `motorbike:hồ chí minh` (`30.9%`, `3.24x`) | `76.2%` (`1.31x`) | `334.9 ms` | `142.6 ms` vs `104.3 ms` | `1.37x` |
| `hubs-37-zipf-2.0` | 37 | 89.0% | `31.90` / `131 d` | `3,289,963` | `motorbike:hồ chí minh` (`43.2%`, `2.31x`) | `86.9%` (`1.15x`) | `412.0 ms` | `225.0 ms` vs `182.2 ms` | `1.23x` |
| `hubs-37-steady-7d` | 37 | 32.1% | `5.27` / `51 d` | `627,321` | `motorbike:hồ chí minh` (`17.0%`, `5.87x`) | `63.6%` (`1.57x`) | `264.6 ms` | `60.2 ms` vs `38.8 ms` | `1.55x` |
| `hubs-37-burst-5x` | 37 | 50.8% | `5.54` / `51 d` | `653,905` | `motorbike:hồ chí minh` (`16.9%`, `5.92x`) | `59.4%` (`1.68x`) | `262.9 ms` | `61.1 ms` vs `39.1 ms` | `1.56x` |
| `real-load-100k` | 7 | 0.0% | `0.00` / `0 d` | `98,988` | `truck:nam` (`33.7%`, `2.97x`) | `33.7%` (`2.97x`) | `255.7 ms` | `24.4 ms` vs `15.9 ms` | `1.53x` |
| `real-load-1m` (1M) | 7 | 85.5% | `2.97` / `6 d` | `3,931,118` | `truck:nam` (`33.9%`, `2.95x`) | `34.0%` (`2.94x`) | `2,806.1 ms` | `435.3 ms` vs `260.6 ms` | `1.67x` |

Three patterns appeared in these scenarios:

- The uniform hub-count sweep barely moved slips (`84.0%` to `84.1%`) or full-run time (`232.2 ms` to `251.4 ms`). More motorbike hubs left three regional truck hubs in place; `truck:bắc` still received `13.2%` of orders at 37 hubs.
- Zipf skew amplified probe work. Under first-fit scanning, an order at a saturated hub must scan past full days before finding capacity. Moving `s` from `0.0` to `2.0` multiplied total day-probes by `8.9x` (`370,691` to `3,289,963`), raised serial dispatch `5.2x` (`42.9 ms` to `225.0 ms`), pushed Ho Chi Minh's probe share to `86.9%`, and dropped 8-thread speed-up to `1.23x`. The sweep does not establish a quadratic growth law.
- Burst timing changed slip share at the same weekly volume and `s = 1.0`: `steady-7d` slipped `32.1%` of orders, `burst-5x` slipped `50.8%`, and `burst-1111` (`hubs-37-zipf-1.0`) slipped `84.0%`.

## What limits the number

Serial deduplication and bucketing run ahead of the per-hub workers. That serial work and worker scheduling consume time even when hub traffic is balanced. More partitions therefore need not translate into proportional full-run gains.

The inverse-share comparisons are explanatory models, not universal bounds. If all orders cost the same and each hub runs at the same rate as in serial execution, total allocation work divided by the busiest hub's work gives an idealized parallel-stage limit of `1 / p_max`. Replacing orders with day-probes instead assumes that probes dominate elapsed time and have comparable cost. Neither assumption describes every part of this dispatcher.

The fixture's `real-load-1m` has nearly matching busiest-hub order and probe shares (`p_max = 33.9%`, `w_max = 34.0%`) and a max slip of `6` days. The inverse shares are `2.95x` and `2.94x`, while observed dispatch speed-up is `1.67x`. In `hubs-37-zipf-2.0`, one hub accounts for `86.9%` of probes, yet observed speed-up (`1.23x`) exceeds `1 / w_max` (`1.15x`). That counterexample rules out treating inverse probe share as a strict timing ceiling. Fixed per-order work outside the day loop is one plausible reason; counters alone do not establish how much elapsed time each kind of work consumed.

The measured gains apply to this in-process dispatcher, the listed finite scenarios, and this machine. The results do not establish a universal partitioning bound, broker throughput, or 20,000,000-order completion time.

## What the simulation can and cannot answer

The `131`-day max slip is useful because the simulation keeps accepting orders long after a shop might stop waiting. Keeping that behavior makes the allocator's backlog visible without delaying a real shipment. Still, the generated orders do not cancel in response to a late promise. The run measures what this allocator computes under fixed inputs, not what customers would continue ordering after seeing those promises.

David Sweet distinguishes repeatable, fast offline simulation from accurate measurement of a changed system in *Experimentation for Engineers: From A/B Testing to Bayesian Optimization* (Manning, ©2023), section 1.3.3, “Simulation.” Missing responses to a system change can bias a simulation; Sweet discusses the “reality gap” in robotics. The citations here use the headings in the copyright-2023 copy; a numbered edition has not been verified. Our cancellation example applies that distinction to this domain rather than reproducing a book example.

The seven-hub fixture is a starting point, not a limit on exploration. Generated hub counts, skew, and bursts let us ask questions the fixture does not exercise. Reproducible seeds make comparisons repeatable, but do not make the demand model representative. A business decision still needs answers about whether shops cancel, whether a maximum promise horizon should reject or defer orders, and when capacity may change. Those remain policy questions, not behaviors implemented or validated by this spike.

## Factor interactions need more than separate sweeps

A hot hub's order share and its probe share tell different stories. With first-fit scanning held fixed, extra demand can fill more days and make subsequent orders more expensive to allocate. The observed shift from `43.2%` of orders to `86.9%` of probes explains why order counts alone are an incomplete workload description. It does not isolate a causal interaction between allocator choice and skew: this study did not vary the scanning algorithm.

David Sweet's *Experimentation for Engineers* (Manning, ©2023), appendix B, “One factor at a time,” shows why sequentially optimizing individual parameters can improve a metric without finding the best joint settings. Sweet also acknowledges that a complex system usually permits only a few factors to be varied together. The useful lesson here is to examine combined conditions, not to claim that every one-factor sweep is useless.

The current study uses selected sweeps: hub count under uniform arrivals, skew at 37 hubs, and arrival shape at `s = 1.0`. The study is not a full factorial experiment over hub count, skew, and burst timing, and does not estimate their separate causal effects or all interactions. A follow-up could cross selected skew levels with steady and burst arrivals while holding capacity rules constant. That comparison would ask whether the burst penalty changes with skew. Comparing scanning algorithms would require another explicit factor and parity controls. Neither comparison has been executed here.

## Guardrails keep fast but unacceptable results visible

Faster dispatch does not compensate for changing an order's promised date incorrectly. The measured parity check is therefore a constraint on the serial-versus-partitioned comparison, not a metric to trade against milliseconds. Zero mismatches establishes agreement on the four compared output fields for these scenarios; agreement alone does not prove that either implementation meets every business rule.

David Sweet's *Experimentation for Engineers* (Manning, ©2023), section 7.3.2, “Evaluate with multiple metrics,” distinguishes an optimizing metric from constraining metrics, or guardrails. Sweet warns that combining metrics into one weighted “ubermetric” hides subjective exchange rates between outcomes. Per-metric thresholds support satisficing: stop when the result is good enough across the required criteria rather than pursue an unbounded aggregate optimum.

For this allocator, a combined score could hide an unacceptable promise horizon behind a throughput improvement. Keep dispatch time, parity, slipped-order share, and slip tails visible separately. A `1.23x` gain and a `131`-day max slip answer different questions. Any operational acceptance rule would need an agreed promise horizon and slip tolerance as well as a runtime target. This study does not supply those business thresholds. Future execution should record agreed thresholds before the run; the present report does not claim that happened historically.

**Recommendation for the live demo:**

- Show two contrasts in the presentation: (1) `hubs-37-uniform` versus `hubs-37-zipf-2.0` to show `1.23x` measured speed-up and `131`-day max slips despite 37 hubs and 8 threads; and (2) `hubs-37-steady-7d` versus `hubs-37-zipf-1.0` (the `burst-1111` arrival shape), anchored by `real-load-1m` (`33.9%` on `truck:nam`, equal-order-cost inverse-share model `2.95x`, observed `1.67x`).
- Leave the uniform hub-count sweep (`7` vs `19` vs `37`) out of the live demo because its flat curve adds little beyond one summary sentence.

## Decision informed

Informs [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) with finite evidence about skew, probe concentration, and partitioned dispatch gains. The measurements inform a scaling choice; they do not validate the 20,000,000-order target.

## Reproduce

- Spike folder: [dev/spikes/hub-scale-skew-and-burst/](../../dev/spikes/hub-scale-skew-and-burst/) (`generate_scenarios.py`, `src/hubext/bench.clj`, `deps.edn`).
- Generate the synthetic datasets into `$TMPDIR/cc4-hub-ext` with `generate_scenarios.py`, then run `clojure -M -m hubext.bench` as shown in the Command section.
