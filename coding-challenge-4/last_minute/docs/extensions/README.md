# Post-baseline extensions and future proposals

> **Post-baseline scope.** Five extensions in this folder are built (four complete demos plus minute-level promise calibration) and four remain unbuilt future proposals. Every extension stays isolated from the judged `./run.sh` stdin/stdout baseline (`core.*`, `shell.*`), and the extension demos are separate demonstrations rather than one end-to-end integrated quote pipeline. Spikes under `dev/spikes/` investigate changes to built extensions or test ideas; they do not turn a built extension back into a proposal.

Document roles across `last_minute/`: `README.md` provides system navigation, each feature page in `docs/extensions/` holds the living contract for that extension (or proposal), `docs/experiments/` records investigations and evidence, `dev/spikes/` holds runnable research, `docs/performance-and-observability.md` captures system-level performance implications, and `docs/decisions/` records lasting architecture choices.

## Built extensions versus unbuilt future proposals

| Extension | Status | What cutting or scoping retires |
| --- | --- | --- |
| [Vietnamese address parsing](address-nlp.md) | Built (`ext.address-nlp`, `ext.address-nlp-python`, `bb test:address`, `bb ext:address-eval`) | Paid commercial address APIs and hosted LLMs |
| [Real geography and truck bans](geography.md) | Built (`ext.routing-graphhopper`, `bb test:routing`, `bb ext:routing-demo`) | Commercial map APIs and hardcoded city polygons |
| [Vehicle fit](vehicle-fit.md) (motorbike + truck only) | Built (`ext.vehicle-fit`); third `van` tier and tour solver cut as future proposal | Third `van` tier and unverified core hub-slot coupling |
| [Promise calibration and lane learning](promise-accuracy.md) | Partial: minute-level `p90` last-mile calibration built (`ext.routing-promise`, `data/ext/promise-policy.json`); nightly delivery-outcome learning and `transit-days.json` publication remain future proposal | Uncalibrated single-multiplier ETAs on short urban legs (synthetic calibration only; not operational outcome feedback) |
| [Capacity holds](capacity-hold.md) (Ring/reitit/Muuntaja on Jetty 12) | Built (`ext.capacity-hold`, `ext.http-ring`, `bb test:http`, `bb ext:demo`, `bb ext:serve`) | Legacy JDK `HttpServer` (10/18 contract pass, client hangs on `AssertionError`, OOM on unbounded bodies) |
| [Split linehaul and last mile](split-linehaul-last-mile.md) | Unbuilt future proposal | Multi-leg destination-hub capacity accounting that breaks the single-hub pickup model |
| [Price-lock window](price-lock-window.md) | Unbuilt future proposal | Edge signing secrets, key rotation, and coupled price+capacity locks |
| [Pickup cut-off and capacity calendar](pickup-cutoff-and-capacity-calendar.md) | Unbuilt future proposal | Timezone and holiday-calendar coupling inside `core.dispatch` |
| [Late fuel-board correction](late-board-correction.md) | Unbuilt future proposal | Bitemporal `(effective_from, published_at)` indexing and credit/debit note workflows |

## What the submitted engine promises, and where it stops

The challenge engine makes a tight, deterministic promise. Given a judge-supplied seven-file data folder ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)), structured JSON orders with exact whole-number weights ([ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md)), and a single arrival-ordered writer ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)), the engine quotes 1,000,000 orders well inside 60 seconds without ever reading the system clock ([ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)).

Real parcel operations immediately push past four boundaries that the brief keeps static: merchants paste messy free-text addresses instead of clean master-data rows, urban streets block trucks during rush hour, checkout creates a time gap between quoting and payment where hubs fill or boards shift, and promised transit days drift during storms unless actual delivery dates feed back into the tables. The nine rows above (five built or partially built extensions and four documented future proposals) trace those pressures across three connected arcs.

## How the extensions and proposals connect

### 1. From messy merchant input to real urban streets

Structured addresses are the prerequisite for every downstream calculation. When shops paste free-text Vietnamese addresses with alleys (`ngõ`, `hẻm`), abbreviations (`P.`, `Q.`, `TP.`), missing diacritics, or mixed pre-merger and post-merger names, the strict engine rejects valid orders.

- Read [Vietnamese address parsing](address-nlp.md) to see how a deterministic gazetteer with a confidence-gated LLM or human fallback sits upstream of `core.normalize/parse-order`, keeping [ADR 0002](../decisions/0002-domain-values.md)'s typed intake and [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)'s era lookup unchanged.
- Once an address resolves cleanly, a 15-depot road graph still misses motorbike-only alleys and city truck bans. Read [real geography and vehicle-aware routing](geography.md) for the two-tier split (precomputed inter-province linehaul plus cached offline last-mile routing), Vietnam OpenStreetMap (OSM) tag coverage, GraphHopper `11.1` vs Valhalla `3.9.3` experiments, Hanoi Decision `01/2026/QĐ-UBND` and Ho Chi Minh City Decisions `23/2018` and `23/2019` truck bans, arrival-time percentiles, and the dependency cycle between vehicle choice and street routing.
- Street access alone still leaves vehicle fit and trip batching unresolved: the baseline engine picks a vehicle from lane or distance alone without checking parcel weight or dimensions. Read [vehicle fit and multi-stop tours](vehicle-fit.md) for Vietnamese carrier motorbike weight and dimension limits, custom Vietnam vehicle profiles, OR-Tools Capacitated Vehicle Routing Problem with Time Windows (CVRPTW) multi-stop tours, and the third-vehicle-tier seam (`van` under `950 kg`).
- Vehicle fit leads to a business question rather than a routing one: should a parcel travel by truck between hubs and by motorbike for the last mile? Read [split linehaul and last mile](split-linehaul-last-mile.md) for how Vietnamese carriers move parcels today, the options with their effect on promised dates and destination hub capacity, and the decisions left to the team.

### 2. From instant quoting to checkout holds, calendars, and backdated boards

The submitted engine reserves hub weight permanently on arrival and assumes fuel and capacity boards never change mid-run. Four proposals relax those two assumptions together, and their policies interact directly:

- Start with [capacity holds](capacity-hold.md) when checkout must reserve scarce hub space for `N` minutes before payment. Because valid next actions depend on lifecycle state (`requested`, `held`, `booked`, `expired`, `released`), holds form a state machine rather than a stateless table. The current Jetty 12 HTTP adapter (`ext.http-ring`) keeps volatile per-hub atoms in memory (`X-Hold-Durability: volatile-in-memory`) and does not persist or replay a write-ahead log (WAL); the append-only WAL and `dosync` ref designs live in the standalone `ext.capacity-hold` helpers and the historical prototype (`dev/spikes/rule-representation/capacity-hold/`) as future durability options.
- Follow with [price-lock window](price-lock-window.md) when a shopper expects their cart quote to stay frozen through checkout even if a fuel board changes. It pairs a stateless decision table with a signed edge token, and raises a coupled product decision: whether a price lock freezes money only or must also reserve hub space via [capacity holds](capacity-hold.md).
- Read [pickup cut-off and capacity calendar](pickup-cutoff-and-capacity-calendar.md) for time-of-day and holiday boundaries. Rolling post-cut-off orders (`17:00`) to `first-eligible-day` and layering Tết or typhoon closures over `board-on-or-before` shifts which pickup day a hold reserves and which fuel date a locked quote references.
- Read [late fuel-board correction](late-board-correction.md) for what happens when a regulator or supplier backdates a fuel board after quotes were issued or locked. Adding a 2D `(effective_from, published_at)` board log lets the engine reproduce the original quote and decide between honouring it, issuing a credit or debit note, or waiving small deltas.

All five policies in this arc (`capacity-hold`, `price-lock-window`, `pickup-cutoff`, `capacity-calendar`, and `late-board-correction`) face the same architectural question: where business rules live when developers own them in Git and deploy often. Their prototypes were measured side by side across plain Extensible Data Notation (EDN) tables, a small data domain-specific language (DSL) interpreter, and Clojure rule or statechart libraries (`odoyle-rules`, `fulcrologic/statecharts`). Follow:

- [ADR 0009](../decisions/0009-where-business-rules-live.md) for the rule-placement decision, its working assumption, and the triggers that would justify moving to an external policy snapshot or a rule engine.
- [Rule-representation comparison](../experiments/rule-representation-comparison.md) for the measured 100,000-order per-order costs, library defects (`62x` to `95x` overhead), rule-add rehearsals, and blind-read limits.
- [dev/spikes/rule-representation/](../../dev/spikes/rule-representation/) to rerun the Clojure prototypes, check disabled-policy 1,000,000-order SHA-256 parity, or grade the held-out blind-read pack.

### 3. Closing the loop from delivery outcomes to better promises

Accurate holds and holiday calendars still miss Service Level Agreements (SLAs) when a corridor slows down unexpectedly during a storm. [Promise accuracy and lane transit learning](promise-accuracy.md) closes the feedback loop without breaking deterministic online quoting:

- Follow [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) for the boundary separating live quoting in Clojure from offline analytics, and [DuckDB audit speed](../experiments/duckdb-asof-audit-speed.md) for the offline scan baseline.
- Follow [explain-a-quote cost](../experiments/explain-a-quote-cost.md) for the opt-in `--trace` fields (`lane_transit_days`, `extra_days`, `pickup_date`, `promised_date`) that join against actual delivery confirmations nightly to publish updated effective-dated `transit-days.json` boards through [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)'s existing lookup. Because confirmation lag creates a 4-day blind spot during a storm, automated learning pairs with manual overrides from [pickup cut-off and capacity calendar](pickup-cutoff-and-capacity-calendar.md).

## Day-one seams to keep in `last_minute/`

When rebuilding the submitted engine under `last-minute.coding-challenge-4`, keep only the thin seams that already serve the challenge brief and hold later extension work local. Treat these seams as build advice rather than a promise to implement any extension feature.

| Proposal | Smallest day-one seam | Estimated day-one cost | Keep in the 6–8 hour box vs skip | Constraining decisions |
| --- | --- | --- | --- | --- |
| [capacity-hold](capacity-hold.md) | `HubCapacityBook` protocol (`used-weight`, `record-weight!`) in `core.dispatch-state` | 15–20 min | Keep `HubCapacityBook`. Skip `HoldStore`, `now` parameters, and lease fields. | [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) |
| [geography](geography.md) | `RouteResolver` protocol or single lookup function between `pricing` and `routes` | 15–20 min | Keep the thin lookup boundary. Skip `:vehicle` or pickup-hour routing inputs. | [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) |
| [vehicle-fit](vehicle-fit.md) | Map lookup by vehicle keyword in `core.dispatch/hub-slot` and `daily-capacity-g` instead of two-way `if` checks | 10–15 min | Keep the map-lookup seam. Skip vehicle-fit tables, a third vehicle tier, and tour solvers. | [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0009](../decisions/0009-where-business-rules-live.md) |
| [address-nlp](address-nlp.md) | Pure `parse-address` boundary in `core.normalize` called by `parse-order` | 10–15 min | Keep the pure boundary function. Skip parser protocols, confidence scores, and free-text branches. | [ADR 0002](../decisions/0002-domain-values.md), [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md) |
| [price-lock-window](price-lock-window.md) | Clock-free `core.temporal` and `SeenOrders` protocol in `core.dispatch-state` | 0 extra min | Covered by existing ADRs. Skip `expires_at`, signing secrets, and timestamps. | [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md), [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) |
| [promise-accuracy](promise-accuracy.md) | Data-driven `transit_days` in `fees.json` and transit/promised fields in `--trace` | 5–10 min | Keep data-driven transit days and trace fields. Skip delivery tables and adaptive estimators. | [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) |
| [pickup-cutoff-and-capacity-calendar](pickup-cutoff-and-capacity-calendar.md) | Single `capacity-for-day` helper over `board-on-or-before` plus local `first-eligible-day` binding | 10 min | Keep the helper and local start-day binding. Skip `ZonedDateTime`, cut-offs, and holiday files. | [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0009](../decisions/0009-where-business-rules-live.md) |
| [late-board-correction](late-board-correction.md) | Single `board-on-or-before` lookup in `core.temporal` and open `fuel-board-schema` (no `:closed true`) | 5 min | Keep the single lookup and open schema. Skip 2D `as-of` indexing and `published_at` parameters. | [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md), [ADR 0009](../decisions/0009-where-business-rules-live.md) |

Together, these thin seams add roughly 55–75 minutes on top of the planned ADRs (estimate) and keep every unbuilt feature out of the runtime path.

## Open business choices for unbuilt proposals and future production

Confirmed demo defaults already live in `data/ext/` (including `900 s` / 15-minute holds with strict `0%` overbooking in `capacity-hold-policy.json` and `20 kg` / `50 × 40 × 50 cm` motorbike limits in `vehicle-fit-boards.json`). The remaining choices below stay open for unbuilt proposals or future production rollout:

- Rule readability: have an outside reviewer (not the prototype author or same model) grade `dev/spikes/rule-representation/blind-read/inputs.edn` to settle whether a small data DSL justifies its `1.5x` to `2.4x` overhead over plain EDN tables ([ADR 0009](../decisions/0009-where-business-rules-live.md)).
- Unbuilt checkout proposals: decide whether [price locks](price-lock-window.md) also reserve hub space via [capacity holds](capacity-hold.md), whether post-cut-off orders price on order date or rolled pickup date ([pickup cut-off](pickup-cutoff-and-capacity-calendar.md)), and whether [late boards](late-board-correction.md) default to `honour` or `re-quote`.
- Production data and overload policies: decide whether production stays on structured dual catalogues and offline OpenStreetMap routing or pays for commercial Vietnam map/address APIs plus hosted LLM fallbacks ([address parsing](address-nlp.md), [real geography](geography.md)), and whether to enable `--max-in-flight` shedding in `ext.http-ring` ([performance and observability](../performance-and-observability.md)).
