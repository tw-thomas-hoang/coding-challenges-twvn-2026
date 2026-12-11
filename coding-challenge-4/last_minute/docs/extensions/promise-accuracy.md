# Promise calibration (`ext.routing-promise`) and future lane transit learning

> **Partially built (isolated from `./run.sh`).** Part of [the extensions guide](README.md). Minute-level per-city `p90` last-mile promise calibration (`src/last_minute/coding_challenge_4/ext/routing_promise.clj`, `data/ext/promise-policy.json`) is **built** and verified. Nightly delivery-outcome ingestion in DuckDB and day-level `transit-days.json` lane learning remain an **unbuilt future proposal**. Nothing here enters `./run.sh`.

## Current behavior (built): minute-level last-mile promise calibration

`ext.routing-promise` computes calibrated minute-level last-mile arrival promises (`base-min * slope + buffer-min`) from `data/ext/promise-policy.json` (Hà Nội `2.20x + 7.0 min`, Hồ Chí Minh City `2.05x + 8.1 min`, beside the `1.45x + 11.2 min` control), evaluates Service Level Indicator (SLI), Service Level Objective (SLO) error budgets, and Service Level Agreement (SLA) breach credits (`10 min` grace, `15,000 VND` credit), and never alters baseline `:promised-date`.

- **Entry points and tests:** `mise exec -- bb check:engine` (`ext_vehicle_fit_and_routing_test.clj`), `mise exec -- bb test:routing` (`4` tests, `243` assertions), `mise exec -- bb ext:routing-demo`, Act 3 of `mise exec -- bb ext:story-demo` (fixed 6-minute base leg), and the tuning spike `dev/spikes/routing-promise-joint-tuning/tune_promise.clj`.
- **Current limits:** Calibration uses deterministic synthetic traffic regimes (`simulate-regime-trips`), not operational delivery-outcome telemetry; it is not wired into `./run.sh`.

## Unbuilt future proposal: nightly delivery-outcome lane learning

Operations wants to compare each quote's `promised_date` against actual delivery dates and adjust lane `transit_days` automatically when a corridor slows down. See [explain-a-quote cost](../experiments/explain-a-quote-cost.md) for the `--trace` fields, [DuckDB audit speed](../experiments/duckdb-asof-audit-speed.md) for offline scans, and [pickup cut-off and capacity calendar](pickup-cutoff-and-capacity-calendar.md) for manual storm overrides.

### Proposal recommendation and effort (unbuilt)

Use `offline-duckdb-board` publishing daily effective-dated `transit-days.json` boards computed with `ewma-p90-round` (an exponentially weighted moving average over the daily 90th percentile, rounded with a hard min/max clamp), paired with human overrides for forecasted storms. In our `24,000`-delivery Python simulation across a 7-day storm, `ewma-p90-round` cut total late deliveries from `12.47%` to `9.86%` and storm late rate from `100.00%` to `66.43%` (`observed`). Estimated build effort is `3–5` engineering days once delivery-completion events exist (`estimate`).

## One metric to watch

Watch `on_time_promise_rate` (share of delivered parcels with `actual_delivery_date <= promised_date`) paired with median `promise_slack_days`.

## Day-one seam for `last_minute/`

Include data-driven `transit_days` in `fees.json` and retain `lane_transit_days`, `extra_days`, `pickup_date`, and `promised_date` in opt-in `--trace` output (estimated cost `5–10` minutes inside the 6–8 hour box). Skip any delivery-outcome table or adaptive model on day one, because the brief supplies no delivery-completion feed.

## Open questions for Thomas and Grace

- Which target on-time percentile (85th, 90th, or 95th percentile) balances customer trust against conversion loss from padded dates?
- Should automated board updates publish straight to production within guardrails, or wait for an operations sign-off step first?
- Should lane learning key by the four fee lanes (`LOCAL` through `CROSS_REGION`) or by origin-to-destination depot pair?

<details>
<summary>Detailed seams, solution options, prototype simulation, and non-functional qualities</summary>

### Seam in the current design

Four boundaries in the current engine separate online quoting from offline learning:

- Quote pricing in `last-minute.coding-challenge-4.core.pricing` (`stage-price-and-check-order-day-limit` / `evaluate-order`) reads `transit_days` from loaded `fees.json` data and adds `extra-transit-days` (`observed` in `pricing.clj`).
- Quote formatting in `last-minute.coding-challenge-4.core.dispatch` computes `promised_date` from `pickup_date` plus `:total-transit-days` (`observed` in `dispatch.clj`).
- Audit traces assembled in `last-minute.coding-challenge-4.core.dispatch` and `shell.stream` already emit `lane`, `lane_transit_days`, `extra_days`, `pickup_date`, and `promised_date` (no separate `core.trace` namespace exists in the delivered baseline; `observed`).
- Analytics separation in [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md) and [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) keeps online quoting in Clojure and offline as-of (ASOF) queries in DuckDB. DuckDB scans `1,000,000` gzipped orders in `0.43 s` (`reported` in [DuckDB audit speed](../experiments/duckdb-asof-audit-speed.md)).

### Solution options

| Option | Mechanism | Forces |
| --- | --- | --- |
| `offline-duckdb-board` | Join archived quotes with delivery confirmations nightly in DuckDB and publish a new effective-dated `transit-days.json` board read through `temporal/board-on-or-before`. | Reuses the existing board lookup and keeps the live quote engine clock-free and deterministic. Reacts on a daily cadence rather than intraday. |
| `online-lane-tracker` | Stream delivery-completion events into the quote service and update an in-memory per-lane estimator continuously. | Reacts faster intraday to lane shocks. Breaks single-process determinism, complicates replay audits, and couples quoting to the carrier-tracking bus. |
| `shadow-alert-only` | Compute promise accuracy in DuckDB and alert operations when a lane breaches a late-delivery threshold, leaving `fees.json` edits manual. | Avoids runaway feedback loops where longer promises hide carrier regressions. Leaves slow manual edits during severe weather. |

### Prototype simulation

A throwaway Python simulation ran `120` days at `200` orders/day (`24,000` deliveries, fixed random seed) with realistic confirmation lag where outcomes arrive on `pickup_date + actual_transit`. Normal transit had a 90th percentile of `3` days (mean `2.34` days); a 7-day storm week (days `50` to `56`) shifted transit to a 90th percentile of `6` days (mean `4.75` days). Observed results:

| Estimator | Total late | Storm late | Normal late | Days to adapt (`>=5d`) | Days to recover (`<=3d`) | Normal slack |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `static-3d` | `12.47%` | `100.00%` | `7.04%` | never | `1` | `0.75d` |
| `rolling-p90-14d` | `10.20%` | `77.50%` | `6.03%` | `7` | `19` | `1.03d` |
| `rolling-p90-7d` | `10.32%` | `73.43%` | `6.42%` | `6` | `13` | `1.00d` |
| `ewma-mean-ceil` (`alpha=0.30`) | `10.35%` | `70.50%` | `6.63%` | `7` | `8` | `0.83d` |
| `ewma-p90-round` (`alpha=0.30`) | `9.86%` | `66.43%` | `6.35%` | `6` | `12` | `0.93d` |

Two results stand out (`observed`). First, confirmation lag creates a 4-day blind spot before any storm parcel finishes delivery, so every outcome-only estimator needed `6–7` days to react. Second, `ewma-p90-round` beat `rolling-p90-14d` on storm late rate (`66.43%` vs `77.50%`) and recovery time (`12` vs `19` days). Rounding is required here because `ceil` never decays back to `3.0`.

### Non-functional qualities

| Quality | Requirement and impact |
| --- | --- |
| Reliability | Effective-dated transit boards keep quote replay exact and allow instant rollback to a prior board date. |
| Latency | Online quoting adds one existing `board-on-or-before` lookup (`22.8 ns/op`, `observed`). |
| Observability | Track predicted vs actual transit error per lane, plus board-change diffs before publishing. |
| Security | Authenticate delivery-completion feeds by carrier source so spoofed scans cannot inflate promised dates. |

</details>
