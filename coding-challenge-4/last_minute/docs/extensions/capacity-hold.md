# Capacity holds (`ext.capacity-hold` and `ext.http-ring`)

> **Built post-baseline extension (isolated from `./run.sh`).** Part of [the extensions guide](README.md). The capacity-hold state machine (`src/last_minute/coding_challenge_4/ext/capacity_hold.clj`) and its Ring + reitit + Muuntaja HTTP server on Jetty 12 (`src/last_minute/coding_challenge_4/ext/http_ring.clj`) are implemented and tested. Extension code never enters `./run.sh` and never modifies the judged `1,000,000`-order stdin/stdout baseline.

## Current behavior, entry points, and limits

`ext.capacity-hold` implements a clock-free per-hub state machine (`:held`, `:booked`, `:released`, `:expired`) backed by `data/ext/capacity-hold-policy.json` (confirmed demo defaults: `900 s` / 15-minute hold duration, `0%` overbooking for strict zero oversell, `backfill_expired: false`, and `max_active_holds_per_account: 10`). `ext.http-ring` wraps that state machine in a loopback Jetty 12 server using Java virtual threads, one volatile in-memory `atom` per `[vehicle hub]`, server-owned monotonic time (`:clock-fn`), and an opt-in nonblocking `Semaphore` admission guard (`:max-in-flight` / `--max-in-flight <n>`, default `nil`).

- **HTTP routes:** `POST /holds` (`201` held, `409` no-capacity/account-cap/conflict, `400` invalid), `POST /holds/book` (`200` booked, `404` unknown, `409` rejected), `POST /holds/release` (`200` released, `404` unknown, `409` already booked), `GET /hub-state`, `POST /quote-preview`, `GET /health`, and opt-in `GET`/`DELETE /metrics` (`:metrics? true`). Every response carries `X-Hold-Durability: volatile-in-memory`.
- **Entry points and verification:** `mise exec -- bb test:http` runs 10 tests with 112 assertions, including a 64-shop race, hub isolation, and `--max-in-flight`. `mise exec -- bb ext:demo` races 16 shops for one slot. Expect one hold, 15 conflicts and one successful booking. `mise exec -- bb ext:serve 8080` starts the separate loopback service. `mise exec -- bb check:engine` covers the pure state machine.
- **Load evidence and system implications:** See [HTTP hold capacity under open arrivals and local replicas](../experiments/http-load-and-replicas.md) for measured throughput, GC, and replica ownership results, and [performance and observability practices](../performance-and-observability.md) for the USE checklist and admission-control trade-offs.
- **Current limits:** State is volatile in memory (standalone `append-wal!` / `replay-wal` helpers in `ext.capacity-hold` are not wired into `ext.http-ring`); holds are not wired into `./run.sh` batch booking; domain `409` rejections are policy outcomes rather than resource errors.

## Confirmed demo defaults versus open production choices

Confirmed defaults in `data/ext/capacity-hold-policy.json` stay settled for the demo: `15`-minute (`900 s`) hold duration, strict zero oversell (`confirmed_g + active_held_g <= daily_cap_g`), `10` active holds per account, and no backward pull of slipped day-2 orders when a day-1 hold expires.

Choices that remain open for future production deployment:
- Whether to enable `--max-in-flight` shedding in production and what in-flight cap `N` (or deferred Jetty 12 `QoSHandler` queue bound) matches the latency target.
- Whether multi-replica production deployments should use static hub-owner routing with durable per-hub WAL/standby recovery or a shared transactional store ([http-load-and-replicas.md](../experiments/http-load-and-replicas.md)).
- Whether future [price locks](price-lock-window.md) should also reserve hub capacity through this hold service.
- Whether an outside human reader grading `dev/spikes/rule-representation/blind-read/inputs.edn` justifies switching from plain Clojure data tables to a small data DSL ([ADR 0009](../decisions/0009-where-business-rules-live.md)).

## Business requirement and metric to watch

A merchant or shopper requests a quote and reserves hub capacity before booking. If checkout finishes before expiry, the reserved weight becomes permanent; otherwise, capacity returns to the hub. Watch **hold-expiry abandonment rate** (`expired_holds / total_holds` per hub-day): a spike flags either bot hoarding or checkout friction that slips other parcels to day + 1.

## Historical exploration and prototype benchmarks

Before building `ext.capacity-hold` and `ext.http-ring`, the team compared rule representations in [dev/spikes/rule-representation/capacity-hold/](../../dev/spikes/rule-representation/capacity-hold/) (recorded in [rule-representation comparison](../experiments/rule-representation-comparison.md) and [ADR 0009](../decisions/0009-where-business-rules-live.md)). On the real `100,000`-order 11.11 slice, the earlier plain-table prototype ran at `2.87 µs/order` on a per-hub `atom`, `4.09 µs/order` on `dosync` refs, and `2.53 µs/order` on WAL replay with zero oversells (`observed`), whereas Fulcro statecharts (`1.4.0`) ran `62x` slower at `178.82 µs/order` (`observed`). Those measurements belong to the historical prototype, not the current Jetty 12 server.

## Day-one seam kept in `last_minute/`

The baseline engine keeps the `HubCapacityBook` protocol (`used-weight` and `record-weight!` in `last-minute.coding-challenge-4.core.dispatch-state`, [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md)) while keeping `HoldStore`, `now` parameters, and lease fields outside the judged baseline.

## What real products do

The norm in online grocery is a free checkout hold, capped per account, with no deliberate oversell on van capacity. [Instacart Connect](https://docs.instacart.com/connect/fulfillment_guide/concepts/service_options) holds standard delivery slots for `10` minutes and Priority estimated time of arrival (ETA) slots for `7` minutes, with `1` active hold per account (`reported`). [Walmart](https://www.walmart.com/help/article/temporary-holds-and-charges/e5dcfc1ca83e49d4999fb510c7fe13af) holds a checkout slot for roughly `15` minutes before asking the shopper to pick again (`reported`). Expired holds return to the open slot pool.

Hold lengths range from `7` minutes on rapid delivery to `2` hours on basket-first UK supermarkets. [Sainsbury's](https://help.sainsburys.co.uk/help/ordering/time-and-day) holds a chosen delivery or collection slot for `2` hours (`opened`). [Ocado](https://help.ocadoretail.com/article/How-do-I-book-a-delivery) holds slots for `60` minutes (`reported`), and [Tesco](https://www.tesco.com/help/pages/online-grocery-faqs/ordering-online/booking-a-delivery-or-click-collect-slot) holds slots for `2` hours (`reported`).

Parcel and freight quote endpoints hold no hub or vehicle capacity at all. [Giao Hang Tiet Kiem (GHTK)](https://api.ghtk.vn/docs/submit-order/calculate-shipping-fee/) returns a stateless fee (`opened`). [EasyPost Pickups](https://docs.easypost.com/docs/pickups) schedules a driver window only after `POST /pickups/:id/buy` (`opened`). [Giao Hang Nhanh (GHN)](https://developer.ghn.vn/en/docs) and [MyDHL](https://developer.dhl.com/api-reference/dhl-express-mydhl-api?language_content_entity=en) attach pickup shifts or cargo space only at booking (`reported`).

Travel stands out as the main outlier because airlines and hotels overbook against predicted no-shows and compensate bumped guests. The [U.S. Department of Transportation (DOT) 24-hour rule](https://www.transportation.gov/individuals/aviation-consumer-protection/buying-ticket) requires a free `24`-hour hold or a penalty-free `24`-hour refund on flights booked `7+` days ahead (`reported`). [United FareLock](https://www.united.com/en/us/fly/reservations/farelock.html) sells non-refundable `3`, `7`, or `14`-day seat holds (`reported`). Parcel operators avoid deliberate oversell because a missed cut-off breaks promised dates, and released room opens to new orders rather than pulling promised day-2 orders backward (`reported`).

*Historical note from earlier market research:* the current demo follows the grocery norm (short free per-account hold with strict zero oversell and no backward pull of slipped orders, configured in `data/ext/capacity-hold-policy.json`). Whether a future production service keeps checkout holds or switches to booking-only allocation remains a business choice outside this demo.

<details>
<summary>Detailed state diagram, four-level test list, three-representation benchmark, seams, and non-functional qualities</summary>

### Implemented `ext.capacity-hold` demo vs earlier prototype

The isolated demo in `src/last_minute/coding_challenge_4/ext/capacity_hold.clj` and `ext/http_ring.clj` (Ring + reitit + Muuntaja on Jetty 12 with virtual threads) implements the hardened hold state machine.

Each `[vehicle hub]` owns one volatile in-memory `atom` holding `{:confirmed {} :holds {} :active-by-day {} :active-by-account {} :expiry-queue (sorted-set) :high-water-s nil}`. Active held weight and per-account counts read from O(1) maps after lazily sweeping expired entries from `:expiry-queue` (`2.82 µs/op` at `15,000` historical holds, down from `414.1 µs/op` on the earlier linear scan). The HTTP shell supplies authoritative monotonic server time (`:clock-fn`) and sets `X-Hold-Durability: volatile-in-memory` on every response, while `ext.capacity-hold` remains clock-free and clamps `:high-water-s` monotonically.

Stored hold entries take `:held`, `:booked`, `:released`, or `:expired`. Reusing a `hold_id` with a different account, day, or weight returns `:rejected-conflict` (HTTP `409`). Releasing an unknown `hold_id` returns `:rejected-not-found` (HTTP `404`), releasing a `:booked` hold returns `:rejected-already-booked` (HTTP `409`), and repeating `:book-hold` on a `:booked` hold or `:release-hold` on a `:released` hold stays idempotent (HTTP `200`). Non-canonical date spellings such as `+02025-06-25` are rejected with HTTP `400`.

For persistence, the `append-wal!` and `replay-wal` helpers in `ext.capacity-hold` are standalone single-hub demonstrations without `fsync`. HTTP server handlers hold volatile in-memory state and never append to or replay the WAL.

### Prototype state machine (from `dev/spikes/rule-representation/capacity-hold/`)

In the earlier prototype, capacity holds form a state machine with stricter late-release and repeat-book rejections than the simplified `ext.capacity-hold` demo above:

```mermaid
stateDiagram-v2
    [*] --> requested: request arrives
    requested --> held: request [fits capacity]
    requested --> rejected_cap: request [over capacity]
    held --> booked: book [now < expires_at]
    held --> released: release [now < expires_at]
    held --> expired: expire or late book/release [now >= expires_at]
    expired --> expired: book or release [rejected: hold-expired]
    booked --> booked: release or book [rejected: already-booked]
    released --> released: book or release [rejected: already-released]
```

*Not shown: on-demand expiry sweeps on incoming `request` commands, duplicate-request short-circuits via `dosync` refs, and the rehearsed `extend-hold` self-transition (from `held` to `held`).*

### Four-level test list and architectural constraints

Every candidate representation passed four test levels and three runtime constraints before recommendation:

- Level 1 (Example Mapping): `1,500 g` hold for `10` minutes confirms at `9m59s`, expires at `10m00s`, reclaims expired weight on incoming request with zero phantom slip, frees immediately on early release, and deduplicates via `dosync` refs with zero extra capacity.
- Level 2 (Transition and guard coverage): all `14` transitions across `requested`, `held`, `expired`, `booked`, and `released`, exact capacity and expiry boundaries (`now == expires_at - 1` vs `now == expires_at`), and unknown-hold guards.
- Level 3 (Properties): no hub over-allocation across `150` random sequences, clock-free expiry across `20 ms` sleeps and `60` shifted-timestamp sequences, and byte-identical WAL replay across `100` sequences (observed). Holds-disabled passthrough matched `100,000`-order SHA-256 `7c88d0d1276be22c16f6a2a3fc2136384d84387589b5389349631fdca0d579f3` and `1,000,000`-order SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` (observed).
- Level 4 (11.11 scale scenario): real `100,000`-order slice (`98,988` valid priced orders, `188,078` hold commands across `7` hubs: `60%` book, `15%` release, `25%` expire, `5%` duplicates).
- Prototype constraints (`dev/spikes/rule-representation/capacity-hold/`): expiry is data compared with request time using a `sorted-set` expiry index, with no time-to-live (TTL) timer, no sweeper, and no clock. Concurrency uses one `atom` per hub, or `refs` in one `dosync` when hub and duplicate store change together (no `agent`). Persistence uses an append-only WAL replayed through the same pure step function. (The current `ext.capacity-hold` demo uses per-`[vehicle hub]` atoms holding `{:confirmed {} :holds {} :active-by-day {} :active-by-account {} :expiry-queue (sorted-set) :high-water-s nil}` without `dosync`, and keeps WAL helpers standalone rather than wired into `ext.http-ring`.)

### Three-representation prototype comparison (Clojure 1.12.7, observed)

Median of 3 warmed runs on the real `100,000`-order 11.11 slice. All three produced identical final counts (`56,765` booked, `21,777` expired, `14,217` released, `1,412` still held, `0` oversells, byte-identical replay):

| Representation | Base LOC | Tests passing | Transition coverage | Rehearsed `extend-hold` rule | Single-hub `atom` | Hub+dedup `dosync` refs | WAL replay |
| --- | ---: | --- | --- | --- | ---: | ---: | ---: |
| `plain-edn-tables` | 111 | 125/125 assertions | 14/14 (100%) | 26 LOC in 3 maps (~5 min) | `284.3 ms` (`2.87 µs/order`) | `404.5 ms` (`4.09 µs/order`) | `250.7 ms` (`2.53 µs/order`) |
| `data-dsl-interpreter` | 150 | 125/125 assertions | 14/14 (100%) | 25 LOC in 1 EDN spec, 0 code edits (~4 min) | `419.6 ms` (`4.24 µs/order`) | `528.3 ms` (`5.34 µs/order`) | `378.6 ms` (`3.82 µs/order`) |
| `fulcro-statecharts` (`1.4.0`) | 215 | 125/125 assertions | 14/14 (100%) | 49 LOC (44 chart + 5 bridge, ~12 min) | `17,700.9 ms` (`178.82 µs/order`) | `17,592.5 ms` (`177.72 µs/order`) | `17,916.1 ms` (`180.99 µs/order`) |

Testing friction and cold-read findings (observed):

- Plain EDN tables (`plain-edn-tables`): adding a rule touches three maps (table, guards, effects), and guards are opaque Clojure functions rather than inspectable data.
- Data DSL interpreter (`data-dsl-interpreter`): multi-step index updates are verbose as effect tuples, and a destructured `:when` binding initially shadowed `clojure.core/when`. A same-model blind reader predicted `10/10` sequential outcomes from the standalone DSL (outside judge still pending: Grace or another vendor's model). The reader also flagged that the `:when true` catch-all on `:request->rejected-cap` maps zero-weight input to `:over-capacity`.
- Fulcro statecharts (`fulcro-statecharts`): Level 3 property tests failed on the first run. The working-memory data model retained prior `:delta-held` outputs across unhandled duplicate `:request` events until transient keys were cleared before every `process-event!`.

Undo cost: swapping `plain-edn-tables` for `data-dsl-interpreter` takes under half a day (estimate) because both share hub state, `atom`/`dosync` wrappers, WAL replay, and the four-level test suite.

### Seams in the current design and non-functional qualities

- Hub capacity book (`HubCapacityBook` in `last-minute.coding-challenge-4.core.dispatch-state`): holds one permanent `WeightGrams` total per `[hub day]` ([ADR 0002](../decisions/0002-domain-values.md), [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)); holds split it into `confirmed_g` and `active_held_g`.
- Single-writer dispatch ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)) and clock-free core ([ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)): per-hub `atom` or `dosync` refs plus injected `now` timestamps preserve deterministic replay.
- Trace checks (`core.dispatch/dispatch-order-with-trace!` and `shell.stream/process-stream-traced!`, opened): the baseline trace currently emits order pricing and date fields (`lane_transit_days`, `extra_days`, `pickup_date`, `promised_date`, `fuel_board_date`, `base`, `surcharge`, `total`). Proposed lease fields (`hub_used_before_g`, `hub_used_after_g`, `hold_id`, `expires_at`, `hub_held_g`, and lease outcome) are not emitted in the baseline trace or the `ext.http-ring` demo today.
- Non-functional qualities: reliability demands zero oversell and byte-identical WAL replay. Security needs rate limits or hold fees against bot hoarding. Latency must stay flat on the busiest hub (the `truck:Nam` hub carried `33.9%` of volume in [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md), observed). Observability logs lease outcomes in traces.

</details>
