# Extension proposal: capacity-hold

> **Post-baseline extension demo (isolated from `./run.sh`).** Part of [the extensions guide](README.md). After the judged baseline cleared all acceptance criteria, the team built an isolated demonstration of this design under `src/last_minute/coding_challenge_4/ext/` (`ext.capacity-hold` and `ext.http-ring` on Jetty 12, tested in `test/last_minute/coding_challenge_4/ext_capacity_hold_and_http_test.clj` and `test-ext/last_minute/coding_challenge_4/ext_capacity_hold_adversarial_test.clj`) behind `mise exec -- bb ext:story-demo`, `mise exec -- bb ext:demo`, and `mise exec -- bb ext:serve 8080`. Extension code never alters `./run.sh` stdin/stdout output. For the shared rule-placement decision and earlier prototype benchmarks across all five policy extensions, see [ADR 0009](../decisions/0009-where-business-rules-live.md), [rule-representation comparison](../experiments/rule-representation-comparison.md), and the runnable prototype in [dev/spikes/rule-representation/capacity-hold/](../../dev/spikes/rule-representation/capacity-hold/). Checkout price guarantees interact with holds in [price-lock window](price-lock-window.md).

## Business requirement

A merchant or shopper requests a quote and reserves hub capacity for `N` minutes before booking. If checkout finishes before expiry, the reserved weight becomes permanent. Otherwise, capacity returns to the hub. The logistics operator pays for abandoned holds in two ways. Empty day-1 truck space remains after later parcels slip to day 2, and bots can hoard scarce motorbike slots without a refundable fee or account cap.

## Recommendation and effort

Model capacity holds as a pure state machine (`requested`, `held`, `booked`, `expired`, `released`) backed by `plain-edn-tables` (Clojure data notation (EDN) transition map with pure functions), with `data-dsl-interpreter` (a small domain-specific language (DSL) interpreter) left open as a taste call. On the real `100,000`-order 11.11 slice, the plain table prototype ran at `2.87 µs/order` on a per-hub `atom`, `4.09 µs/order` on `dosync` refs, and `2.53 µs/order` on write-ahead log (WAL) replay with zero oversells (observed). By contrast, the Fulcro statecharts prototype (`com.fulcrologic/statecharts` `1.4.0`) ran `62x` slower at `178.82 µs/order` (observed). With holds disabled, the full `1,000,000`-order stream matched SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,949.3 ms` (observed). Estimated build effort is `2–3` engineer-days (estimate).

## One metric to watch

Watch **hold-expiry abandonment rate** (`expired_holds / total_holds` per hub-day). A spike flags either bot hoarding or checkout friction that slips other parcels to day + 1.

## Day-one seam for `last_minute/`

Include the `HubCapacityBook` protocol (`used-weight` and `record-weight!` in `last-minute.coding-challenge-4.core.dispatch-state`; estimated cost `15–20` minutes inside the 6–8 hour box, already planned in [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) and [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md)). Skip any `HoldStore` protocol, `now` parameter, or lease fields on day one because the brief has no booking step or wall clock.

## Open questions for Thomas and Grace

- How much is pure-data DSL readability worth compared to the `1.48x` speed margin and simpler code of `plain-edn-tables`?
- How many minutes (`N`) should a hold last, and should holds stay free with a per-account cap or carry a small refundable hold fee?
- Must `confirmed_g + active_held_g <= daily_cap_g` stay strict (zero oversell), or may the operator overbook by a fixed share of expected abandonments?
- When a day-1 hold expires after a later parcel already slipped to day 2, should day 2 stay fixed to keep promised dates stable, or should new orders backfill the day-1 hole?

## What real products do

The norm in online grocery is a free checkout hold, capped per account, with no deliberate oversell on van capacity. [Instacart Connect](https://docs.instacart.com/connect/fulfillment_guide/concepts/service_options) holds standard delivery slots for `10` minutes and Priority estimated time of arrival (ETA) slots for `7` minutes, with `1` active hold per account (`reported`). [Walmart](https://www.walmart.com/help/article/temporary-holds-and-charges/e5dcfc1ca83e49d4999fb510c7fe13af) holds a checkout slot for roughly `15` minutes before asking the shopper to pick again (`reported`). Expired holds return to the open slot pool.

Hold lengths range from `7` minutes on rapid delivery to `2` hours on basket-first UK supermarkets. [Sainsbury's](https://help.sainsburys.co.uk/help/ordering/time-and-day) holds a chosen delivery or collection slot for `2` hours (`opened`). [Ocado](https://help.ocadoretail.com/article/How-do-I-book-a-delivery) holds slots for `60` minutes (`reported`), and [Tesco](https://www.tesco.com/help/pages/online-grocery-faqs/ordering-online/booking-a-delivery-or-click-collect-slot) holds slots for `2` hours (`reported`).

Parcel and freight quote endpoints hold no hub or vehicle capacity at all. [Giao Hang Tiet Kiem (GHTK)](https://api.ghtk.vn/docs/submit-order/calculate-shipping-fee/) returns a stateless fee (`opened`). [EasyPost Pickups](https://docs.easypost.com/docs/pickups) schedules a driver window only after `POST /pickups/:id/buy` (`opened`). [Giao Hang Nhanh (GHN)](https://developer.ghn.vn/en/docs) and [MyDHL](https://developer.dhl.com/api-reference/dhl-express-mydhl-api?language_content_entity=en) attach pickup shifts or cargo space only at booking (`reported`).

Travel stands out as the main outlier because airlines and hotels overbook against predicted no-shows and compensate bumped guests. The [U.S. Department of Transportation (DOT) 24-hour rule](https://www.transportation.gov/individuals/aviation-consumer-protection/buying-ticket) requires a free `24`-hour hold or a penalty-free `24`-hour refund on flights booked `7+` days ahead (`reported`). [United FareLock](https://www.united.com/en/us/fly/reservations/farelock.html) sells non-refundable `3`, `7`, or `14`-day seat holds (`reported`). Parcel operators avoid deliberate oversell because a missed cut-off breaks promised dates, and released room opens to new orders rather than pulling promised day-2 orders backward (`reported`).

Decision for Thomas and Grace: should this engine follow the grocery norm (a short free per-account hold with strict zero oversell and open-pool backfill), the parcel-API norm (no hold before booking), or the travel outlier (paid longer holds or controlled overbooking)?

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
