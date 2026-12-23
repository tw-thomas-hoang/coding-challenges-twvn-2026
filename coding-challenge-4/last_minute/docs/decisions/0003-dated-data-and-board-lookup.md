# 0003: Dated data and one board-on-or-before lookup

- Status: Proposed, 2026-12-07
- Drivers: `data-folder-is-truth`, `live-rule-change`, `load-budget` ([drivers](../drivers.md))

## Decision

We read the judge's seven data files once at startup, validating the six JSON files with Malli schemas and `mapping.csv` with explicit structural checks ([ADR 0004](0004-contracts-for-agent-edited-code.md)). One lookup finds the latest board whose effective date is on or before the query date. The same function serves fuel prices and hub capacity.

## Context

A single parcel can straddle two rule eras. Suppose a shop places an order on `2025-06-30` and full hubs push pickup past the `2025-07-01` merger date (hypothetical, from the brief's merger rule): the engine must price fuel from the order date, check hub capacity on each candidate pickup day, and never ask the machine what day it is today. On top of that, judges supply their own seven-file data folder during grading, so hardcoding any fee, board date, or transition date from the example folder breaks evaluation ([brief section 2.1](../../../README.md)).

Both `fuel-prices.json` and `capacity.json` store effective-dated boards, while `mapping.csv` and `roads.json` carry the two transition dates. The engine needs one clean way to load those files once and answer "which board applies on date D?" millions of times per run.

## The temporal model behind the lookup

Each board states when a new set of prices or hub capacities takes effect, and the next board implicitly ends the previous interval. Keeping every version in memory instead of overwriting a single current row lets the engine price historical orders with the rules that applied on their order date. Data engineers will recognize the pattern as effective-dated history (like a slowly changing dimension), though no warehouse or SQL engine is needed here.

For offline audits, the same question maps cleanly to an as-of join: pick the latest board on or before the query date. The [DuckDB experiment](../experiments/duckdb-asof-audit-speed.md) explores that audit side, though its aggregate scan is not a proxy for our Java lookup speed and matching a total duplicate count does not verify per-order arrival order.

Still, effective time only answers part of a real-world calendar. During a challenge run, the boards never change mid-stream. If a future production service receives a late, backdated fuel correction, it must also record when that correction became known and choose whether replay uses the original or revised board. A one-dimensional date lookup cannot answer that policy question on its own ([ADR 0009](0009-where-business-rules-live.md)).

Loading all seven files into one immutable snapshot at startup keeps file formats out of pricing logic. Both fuel and capacity then ask the same domain question on their own dates, so swapping the underlying index or tweaking an existing parameter stays local, even though adding a brand-new business predicate can still require evaluator changes.

## Options

All three structures passed 500 of 500 property trials against a linear scan. Lookup times are Java Development Kit (JDK) 21 microbenchmark means (reported; the spread was not saved).

| Option | How it finds the board | Mean, 64 boards | Trade-off |
| --- | --- | --- | --- |
| `linear-scan` | Check every board | Not timed | Smallest code. We use it as the correctness reference |
| `sorted-map-rsubseq` | Clojure `sorted-map` and `rsubseq` | `111.6 ns` | Allocates a sequence object on every lookup (reported) |
| `sorted-vec-binary-search` | Sorted date array and a parallel board vector, searched with `Arrays/binarySearch` | `22.7 ns` (`15.7 ns` on 4 boards) | No per-call sequence allocation and no fixed calendar horizon. The date array and board vector must stay aligned. Equal dates need a policy (Consequences) |
| `dense-day-hashmap` | One entry per calendar day | `23.0 ns` | Needs a known last date. An order that slips past it has no entry unless a fallback exists |

The two fastest options differ by `0.3 ns`, so they tie on speed. The dense map needs a known last date, and binary search does not. That breaks the tie ([board lookup](../experiments/board-lookup-binary-search.md)).

## Rules

1. Both board types use `make-board-index` and `board-on-or-before`. Sort the boards once at startup and build aligned date and board collections. That construction adds startup work; it was not timed separately. Fuel prices use the order date. Capacity uses each candidate pickup date.
2. A date before the first board finds no board. For fuel, the brief rejects the order with `NO_PRICE_BOARD` (section 2.7). For capacity, the brief promises that the first capacity board is no later than the first fuel board (section 2.1). So an order that passes the price check always finds a capacity board. The prototype's lookup returns nothing before the first board (opened: its `temporal.clj`).
3. The merger date (`mapping.csv`) and the roads date (`roads.json`) come from the loaded data. The engine compares them with the same date predicates.
4. Dates are `java.time.LocalDate`, parsed explicitly ([ADR 0005](0005-libraries-chosen-by-experiment.md)). A source check blocks clock calls in the core ([ADR 0004](0004-contracts-for-agent-edited-code.md)).
5. Rule evaluation stays separate from file input and output. In the delivered engine (`core.pricing`, opened), `evaluate-order` runs a flat eight-stage vector (`evaluation-stages`: `stage-fuel-board`, `stage-provinces`, `stage-pre-merger-districts`, `stage-weight`, `stage-dimensions`, `stage-resolve-addresses`, `stage-route`, `stage-price-and-check-order-day-limit`) over an evolving context map, short-circuiting on rejection via `reduced`, alongside pure helpers (`determine-lane`, `hub-name-for-day`, `daily-capacity-g`) and an injected `route-resolver` closure. An earlier draft proposed multimethods (`resolve-addresses`, `choose-vehicle`, `hub-key-for-day`); those multimethods are historical and do not exist in `last_minute/src/`. A 10-minute change to an existing parameter edits data. A new predicate can need a stage edit and tests ([ADR 0009](0009-where-business-rules-live.md)).

## Consequences

- The pricing spike reported `1.4 ms` to load the seven files ([parallel pricing gain](../experiments/parallel-pricing-gain.md); reported; validation was not timed separately). The lookup benchmark reported `22.7 ns` for one lookup on 64 boards. The time spent in lookups over a full run is unverified.
- The independent oracle agreed with our engine on 900 orders over three altered data folders (reported) and on 1,000,000 load orders (observed). Altered fees, dates and roads are synthetic coverage. They do not prove every runtime data set ([independent oracle agrees](../experiments/independent-oracle-agrees.md)).
- Boards stay fixed during a run.
- Equal dates are not defined. The brief says one board per change and does not say what two boards with the same date mean. The Java binary-search contract gives no guarantee about which equal key is returned (inferred), so the result would be arbitrary.

## How to undo

Swap the index inside `make-board-index` and `board-on-or-before`. Callers stay unchanged.

## Revisit when

- Rules must change without a restart. Then each quote needs one consistent rules snapshot, and replay needs a rule for choosing the version.
- Loading and validating the files breaks the startup budget.
- A judge data set contains two boards with the same date.

## Open questions

- If two boards share a date, should startup validation reject the data, or should the later board win? The brief does not say.

## Scratchpads

- [02b_vehicle_fit.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02b_vehicle_fit.clj)
- [02c_addresses.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02c_addresses.clj)
- [02d_routing.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02d_routing.clj)
