# Extension proposal: Price-lock window

> **Not part of the submission.** Proposal for later (part of [the extensions guide](README.md)). Nothing here enters `src/`, `test/`, or `run.sh`. For the shared rule-placement decision and runnable prototype, see [ADR 0009](../decisions/0009-where-business-rules-live.md), [rule-representation comparison](../experiments/rule-representation-comparison.md), and [dev/spikes/rule-representation/time-and-calendar/](../../dev/spikes/rule-representation/time-and-calendar/). Checkout locks interact directly with [capacity holds](capacity-hold.md) (whether a lock also reserves hub space) and [late fuel-board correction](late-board-correction.md) (backdated boards arriving during a lock).

## Business requirement

A customer requests a shipping quote during checkout and finishes payment up to `N` hours later, even when a fuel price board changes in between. Commercial operations and merchant platforms pay for a price-lock window because a price jump between cart and payment causes checkout drop-off and support disputes.

## Recommendation and effort

Model `price-lock-window` as a decision table using `plain-edn-tables` (Clojure data notation (EDN) rows evaluated by pure functions), paired with a `signed-quote-token` (256-bit Hash-based Message Authentication Code (HMAC)) at the API edge. On the real `100,000`-order slice, the plain table prototype ran at `1.28 µs/order` combined with cut-off and calendar (observed). By contrast, the `data-dsl-interpreter` (a small domain-specific language (DSL) interpreter) ran at `2.35 µs/order`, and `odoyle-rules` `1.3.1` ran `73x` slower at `93.27 µs/order` (observed). With the policy disabled, the full `1,000,000`-order stream matched SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,700.5 ms` (observed). Estimated build effort is `1–2` engineering days for `signed-quote-token` (`3–5` days for `quote-store-row`, estimate).

## One metric to watch

Watch `expired_quote_reprice_rate`, the share of checkout bookings whose lock expired and changed price.

## Day-one seam for `last_minute/`

Include the clock-free `temporal.clj` core ([ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)) and the `SeenOrders` protocol in `last-minute.coding-challenge-4.core.dispatch-state` ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)) at `0` extra minutes beyond the planned ADRs (estimate). Skip any `expires_at` field, signing secret, or timestamp input on day one because the brief supplies date-only `created_at` values.

## Open questions for Thomas and Grace

- How much is data-DSL ergonomics worth when a new rule adds a brand-new input column (`7` EDN-only lines in `data-dsl-interpreter` vs `3` EDN + `4` code lines in `plain-edn-tables`)?
- Does a price lock freeze fuel and base fees only, or must a price lock also reserve hub daily capacity before payment?
- Which lock duration (`15` minutes, `2` hours, or `24` hours) matches merchant checkout behaviour?
- Should an expired lock with changed fuel prices re-quote automatically with a notice, or fail closed and reject until the customer requests a fresh quote?

## What real products do

The norm across parcel and courier APIs is an indicative quote that locks neither price nor hub capacity. Booking re-evaluates the rate if tariffs or fuel surcharges move. [Giao Hang Tiet Kiem (GHTK)](https://api.ghtk.vn/docs/submit-order/calculate-shipping-fee/) returns a stateless Vietnamese dong (VND) fee with no quote ID or expiry timestamp (`opened`). [Giao Hang Nhanh (GHN)](https://developer.ghn.vn/vi/docs/order/calculate-fee) (`reported`), Viettel Post (`reported`), and [MyDHL](https://developer.dhl.com/api-reference/dhl-express-mydhl-api?language_content_entity=en), United Parcel Service (UPS), and FedEx rating APIs (`reported`) follow the same indicative pattern with zero capacity reservation.

Explicit quote windows range from minutes on on-demand couriers to days on parcel aggregators. [Lalamove API v3](https://developers.lalamove.com/) returns a `quotationId` and `expiresAt` valid for `5` minutes (`opened`). Lalamove honours the quoted price if rates rise, passes through drops, reserves no vehicle capacity, and rejects orders past `5` minutes even when the price stayed unchanged (`opened`). Ahamove quotes expire quickly under surge pricing, and GrabExpress keeps exact quote time-to-live (TTL) values in private partner docs (`reported`).

Multi-day rate retention is the main outlier, and those stored rates still reserve no capacity. [EasyPost](https://www.easypost.com/blog/2024-02-13-updates-to-our-data-retention-policy/) retains unpurchased rate objects for `7` days, cut from `28` days in 2024 (`opened`). [EasyPost Rates](https://docs.easypost.com/docs/shipments/rates) exposes `POST /shipments/:id/rerate` when a stale rate fails purchase (`opened`). [Shippo](https://support.goshippo.com/hc/en-us/articles/204914735-How-to-Change-Shipment-Dates-in-Shippo) limits future shipment dates to `5` days ahead because expired carrier rates cannot be purchased (`opened`).

Decision for Thomas and Grace: should quotes stay indicative until booking (the parcel-API norm), lock price for a few minutes and fail closed on expiry (the on-demand courier pattern), or retain unpurchased rates for days with an explicit re-rate step (the aggregator outlier)?

<details>
<summary>Detailed shape, seams, four-level test list, three-representation benchmark, edge options, and non-functional qualities</summary>

### Shape classification and seams in the current design

The price-lock policy is a stateless decision table mapping `(request-time vs expires-at, fuel-changed?, expired-policy)` to `honour`, `re-quote`, or `reject`. None of the three time/calendar policies justifies a forward-chaining rule engine under developer-owned Git rules.

Four boundaries make this cheap to add later. Quote evaluation stays pure in `last-minute.coding-challenge-4.core.pricing/evaluate-order` (`observed`). Dates stay clock-free in `last-minute.coding-challenge-4.core.temporal` ([ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)). Deduplication sits behind `SeenOrders` in `last-minute.coding-challenge-4.core.dispatch-state` ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)), and trace assembly in `core.dispatch` / `shell.stream` already records `fuel_board_date`, `base`, `surcharge`, and `total` (`observed`).

### Four-level test list and architectural constraints

- Level 1 (Example Mapping): all six outcomes (no lock, active unchanged, active fuel-changed, expired unchanged, expired fuel-changed `re-quote`, expired fuel-changed `reject`).
- Level 2 (Rule coverage): `100%` of the `6` price-lock rows (`17/17` combined across all three policies) including exact expiry boundary `request-time == expires-at` (inclusive, honoured) and `+1 s` expired.
- Level 3 (Properties): expiry compares `request-time` against `expires-at` with zero wall-clock calls, append-only write-ahead log (WAL) replay is byte-identical, and disabling the policy (`:enabled? false`) matched `1,000,000`-order SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,700.5 ms` (observed).
- Level 4 (11.11 scale scenario): first `100,000` real orders from `load/orders-1m.jsonl.gz` (`77,174` honoured, `22,826` re-quoted, identical across all three representations, observed).
- Constraints: price-lock uses no time-to-live (TTL) timer, no sweeper, and no wall clock. Concurrency uses one `atom` per hub, or `refs` in one `dosync` for hub+dedup (no `agent`). Persistence uses an append-only WAL replayed through the same pure functions.

### Three-representation comparison (Clojure 1.12.7, observed)

Median of 3 measured runs after 5,000-order warmup on the real `100,000`-order slice. Rehearsed rule change adds `vip-extended-lock` (`:tier` and `:grace-until`):

| Representation | Tests passing | Rule row coverage | Add `vip-extended-lock` | 100k slice median | Cost per order | Hardest test to express |
| --- | --- | --- | --- | --- | --- | --- |
| `plain-edn-tables` | 31/31 + 100k match | 100% (17/17) | 7 lines (3 EDN + 4 code), ~5 min (estimate) | `128.0 ms` (`118.6–157.9 ms`) | `1.28 µs/order` | Adding a rule with novel input columns requires editing the matcher function alongside the EDN table. |
| `data-dsl-interpreter` | 31/31 + 100k match | 100% (17/17) | 7 lines (7 EDN + 0 code), ~3 min (estimate) | `234.8 ms` (`229.5–248.1 ms`) | `2.35 µs/order` | Proving exhaustive coverage requires testing row order and `:ref` field comparisons carefully. |
| `odoyle-rules` (`1.3.1`) | 31/31 + 100k match | 100% (17/17) | 19 lines (11 rule + 6 guards + 2 insert), ~15 min (estimate) | `9,326.5 ms` (`9,296.4–9,408.2 ms`) | `93.27 µs/order` | Sibling rules need explicit negative guards so two rules do not fire together. |

A same-model blind reader predicted `4/4` price-lock cases from the standalone EDN table alone (outside judge still pending: Grace or another vendor's model). Extrapolating to `1,000,000` orders puts `plain-edn-tables` at `~1.3 s`, `data-dsl-interpreter` at `~2.3 s`, and `odoyle-rules` at `~93.3 s` (inferred). Swapping representations behind `(price-lock input)` touches one module.

### Edge transport options and non-functional qualities

| Option | Mechanism | Forces |
| --- | --- | --- |
| `signed-quote-token` | Compact JSON quote with `expires_at` and key ID (`kid`), signed with HMAC-SHA256 (`295` bytes, `352k` sign/s, `417k` verify/s in prior Python prototype, observed). | Zero storage for abandoned quotes; cannot revoke early or reserve hub capacity. |
| `quote-store-row` | Persist every issued quote with `expires_at` behind a `QuoteStore` protocol. | Supports early revocation and soft holds; writes `~28.6 GB/day` at `20,000,000` orders/day and `80%` cart abandonment (inferred). |
| `hybrid-token-plus-hold` | Issue `signed-quote-token` in cart, then write `quote-store-row` when entering payment. | Avoids abandoned-cart storage while protecting payment; adds two code paths. |

Non-functional qualities stay bounded. Security requires `kid` key rotation and constant-time HMAC verification. Reliability stays clock-free. Latency adds `1.28 µs/order` (observed). Observability logs `lock_status`, `lock_reason`, and Vietnamese dong (VND) delta on booking traces.

</details>
