# Extension proposal: Late fuel-board correction

> **Not part of the submission.** Proposal for later (part of [the extensions guide](README.md)). Nothing here enters `src/`, `test/`, or `run.sh`. For the shared rule-placement decision and runnable prototype, see [ADR 0009](../decisions/0009-where-business-rules-live.md), [rule-representation comparison](../experiments/rule-representation-comparison.md), and [dev/spikes/rule-representation/late-board/](../../dev/spikes/rule-representation/late-board/). Backdated fuel changes also interact with [price-lock window](price-lock-window.md) when quotes were locked before the revision landed.

## Business requirement

A fuel supplier or regulator publishes a fuel price board late and backdates `effective_from` to an earlier day `T`, so the engine must reproduce any quote as originally issued and compute the exact Vietnamese dong (VND) delta for orders priced before the late board arrived. Under an `honour` policy the carrier absorbs the margin shortfall, while under a `re-quote` policy finance operations pay the cost of issuing credit or debit notes.

## Recommendation and effort

Model late fuel-board corrections as a decision table over `(valid-time, recorded-time, policy, delta-vnd)` using `plain-edn-tables` (Clojure data notation (EDN) rows evaluated by pure functions), backed by an append-only write-ahead log (WAL) of board revisions and a 2D `(effective_from, published_at)` index. On the real `100,000`-order slice (`98,988` quoted orders), `plain-edn-tables` ran at `192.1 ns/order` (`19.01 ms` total) versus `459.0 ns/order` for `data-dsl-interpreter` (a small domain-specific language (DSL) interpreter) and `18,249.0 ns/order` (`95x` slower) for `odoyle-rules` `1.3.1` (observed). With no late revisions recorded, the full `1,000,000`-order stream matched SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,754.8 ms` (observed). Estimated build effort is `1–2` engineering days (estimate).

## One metric to watch

Watch `retroactive_quote_delta_vnd`, the summed VND drift between original and re-evaluated quotes for each late board publication.

## Day-one seam for `last_minute/`

Include `single-board-lookup-seam`: route every fuel-board read through one `board-on-or-before` function in `core.temporal` and keep `fuel-board-schema` open (no `{:closed true}`) so an optional `published_at` key can join later (estimated cost `5` minutes inside the 6–8 hour box, already planned in [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)). Skip the 2D `as-of` index and `published_at` parameter on day one because the brief supplies one static data folder.

## Open questions for Thomas and Grace

- How much is DSL taste worth here: is the `2.39x` slower `data-dsl-interpreter` worth maintaining to avoid touching `match-delta?` when new operators appear, or is `plain-edn-tables` cleaner?
- Which business policy applies by default when a fuel board arrives late: `honour` or `re-quote` (credit/debit notes)?
- If `re-quote` applies, what minimum per-order VND threshold justifies issuing a note instead of waiving small deltas (for example, `<= 2,000` VND waived `84.05%` of orders on the `100,000`-order 11.11 slice, observed)?
- Can `capacity.json` also receive retroactive corrections, or does bitemporal history apply only to `fuel-prices.json`?

## What real products do

**Norm.** Carriers publish fuel surcharges on a forward-only schedule and avoid retroactive fuel rebilling. When an external fuel index arrives late, [Dalsey, Hillblom and Lynn (DHL) Express](https://www.dhl.com/us-en/home/express/products-and-solutions/products-and-services-overview/surcharges/fuel-surcharge.html) uses the most recently available weekly index from an earlier week (`opened`). Global express carriers adjust weekly against U.S. Energy Information Administration (EIA) jet fuel and diesel benchmarks ([DHL Express](https://www.dhl.com/us-en/home/express/products-and-solutions/products-and-services-overview/surcharges/fuel-surcharge.html), `opened`). [United Parcel Service (UPS)](https://www.ups.com/us/en/support/shipping-support/shipping-costs-rates/fuel-surcharges.page) and [FedEx](https://www.fedex.com/en-us/shipping/fuel-surcharge.html) update Mondays with a two-week lag (`reported`; direct fetches hit anti-bot gates).

**Range seen in Vietnam.** All four active domestic carriers charge a separate percentage fuel surcharge (`Phụ phí Xăng dầu`) on top of base freight. Forward-looking notices follow Petrolimex and Ministry of Industry and Trade and Ministry of Finance fuel cycles:
- [Giao Hàng Tiết Kiệm (GHTK)](https://ghtk.vn/tin-cho-nha-ban/ghtk-thong-bao-ve-viec-dieu-chinh-giam-phu-phi-xang-dau-co-hieu-luc-tu-12h-ngay-04-12-2026/) sets `5.5%` (Express and Xfast) and `8%` (heavy-parcel service) from `12:00` on `2026-12-04`, shown on the order at creation (`opened`).
- [J&T Express Vietnam](https://jtexpress.vn/vi/news-detail/thong-bao-ve-viec-phu-phi-nhien-lieu-thang-32026) (`10%`, effective `2026-03-27`, `opened`) and [Giao Hàng Nhanh (GHN)](https://ghn.vn/pages/bang-gia-moi-sieu-tiet-kiem) (`10%`, effective `2026-03-20`, `opened`) publish flat percentage notices until further update.
- Viettel Post lowered its surcharge from `12%` to `10%` effective `2026-11-24` ([Báo Gia Lai](https://baogialai.com.vn/xang-dau-lien-tuc-giam-doanh-nghiep-chuyen-phat-dieu-chinh-phi-giao-hang-ra-sao-post606438.html), `reported`; primary `viettelpost.com.vn` pages rendered empty without JavaScript).

**Outliers and waivers.** UPS and FedEx re-bill fuel proportionally after shipment only when hub audits correct weight, dimensions, zone, or accessorials, rather than when a fuel table arrives late (`reported`). Public parcel tariffs publish no small-delta waiver (`reported`); minimum invoice-adjustment thresholds appear only in negotiated enterprise freight contracts (`reported`).

Decision for Thomas and Grace: should late fuel boards stay forward-only (falling back to the latest published board and honouring issued quotes, as carriers do publicly), or support retroactive `re-quote` adjustments with a small-delta waiver for enterprise contracts?

<details>
<summary>Detailed diagram, seams, four-level test list, three-representation benchmark, and non-functional qualities</summary>

### Flow and seams in the current design

```mermaid
flowchart LR
  log["Append-only board log"] -->|replay pure index| idx["2D bitemporal index"]
  idx -->|lookup at original as-of| orig["Original quote total"]
  idx -->|lookup at reconcile as-of| rev["Revised quote total"]
  orig -->|compute signed delta-vnd| tbl["EDN decision table"]
  rev -->|compute signed delta-vnd| tbl
  tbl -->|in-window false| nc["no-change"]
  tbl -->|policy honour| hq["honour-as-quoted"]
  tbl -->|delta equals 0| ar["absorb-rounding"]
  tbl -->|delta positive or negative| note["debit-note or credit-note"]
```

*Scope: retroactive reconciliation pipeline at logical component level. Not shown: input validation, address mapping, routing, and hub capacity dispatch.*

The current engine models `fuel-prices.json` as a 1D Slowly Changing Dimension (SCD) Type 2 table keyed only by `effective_from` ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)). Four sites form the seam: `last-minute.coding-challenge-4.core.temporal/board-on-or-before` (`Arrays/binarySearch` over `LocalDate[]`, no tie-breaker on duplicate `effective_from`, observed), `last-minute.coding-challenge-4.core.pricing/stage-fuel-board` (passes only `:created-at`, observed), trace assembly in `core.dispatch` and `shell.stream` (logs `fuel_board_date` without `published_at`, observed), and `last-minute.coding-challenge-4.shell.data` (validates `fuel-prices.json` once at startup, observed).

### Four-level test list and architectural constraints

- Level 1 (Example Mapping): late fuel board on day `T+2` backdated to day `T`, covering day `T-1` (`no-change`), `honour`, `+1,000` VND `debit-note`, `-1,000` VND `credit-note`, and a `26,000` VND base fee absorbed by nearest-`1,000` VND rounding (`absorb-rounding`).
- Level 2 (Rule coverage): `100%` of the `5` base rows and `6` extended rows (adding `small-delta-waiver` for `0 < |delta-vnd| <= 2,000` VND).
- Level 3 (Properties): zero wall-clock calls (explicit `(valid-date, as-of-recorded)` inputs), byte-identical WAL replay, 2D-matches-1D with no late revisions, and `1,000,000`-order baseline SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,754.8 ms` (observed).
- Level 4 (11.11 scale scenario): real first `100,000` orders (`98,988` quoted) replayed across a retroactive fuel board effective `2025-11-10`, published `2025-11-13` (`+3%` surcharge): `93,886` debit notes (`94.85%`), `5,102` rounding-absorbed (`5.15%`), net `+156,733,000` VND (observed). With `small-delta-waiver` (`<= 2,000` VND), `83,201` orders (`84.05%`) were waived (observed).
- Constraints: clock-free date pairs, append-only WAL replayed through the pure index builder, and `dosync` refs only if a live service swaps board snapshots atomically with dedup/audit state (never `agent` for request/response).

### Three-representation comparison (Clojure 1.12.7, observed)

| Metric | `plain-edn-tables` | `data-dsl-interpreter` | `odoyle-rules` `1.3.1` |
| --- | --- | --- | --- |
| Tests passing (Levels 1–3) | 12/12 + 4/4 props | 12/12 + 4/4 props | 12/12 + 4/4 props |
| Rule coverage (base / extended) | 5/5 (100%) / 6/6 (100%) | 5/5 (100%) / 6/6 (100%) | 5/5 (100%) / 6/6 (100%) |
| Rehearsed `small-delta-waiver` | +5 EDN + 2 matcher lines, ~2 min | +4 EDN lines (0 code), ~1 min | +8 rule lines + 2 narrowed guards, ~4 min |
| 100k slice median (`98,988` orders) | `19.01 ms` (`192.1 ns/order`) | `45.43 ms` (`459.0 ns/order`, `2.39x`) | `1,806.43 ms` (`18,249.0 ns/order`, `95.0x`) |
| Projected `1,000,000`-order cost (inferred) | `~190 ms` | `~454 ms` | `~18.1 s` |

Testing friction and cold-read findings (observed): `plain-edn-tables` needed a two-line `[:abs-le N]` branch in `match-delta?` for `small-delta-waiver`; `data-dsl-interpreter` needed zero code edits; `odoyle-rules` required narrowing `:when` clauses on both `re-quote-debit` and `re-quote-credit` to stop overlapping rule firings. A same-model blind reader predicted `10/10` outcomes from the standalone EDN table alone (outside judge still pending: Grace or another vendor's model).

Undo cost: all three share `(fact -> {:rule-id :action :delta-vnd})`, so swapping representations replaces one namespace without changing `core.temporal`, the WAL, or callers.

### Non-functional qualities

| Quality | How late corrections exercise the engine |
| --- | --- |
| Auditability | Immutable board events with `published_at` prevent silent overwrites and prove which board priced any past quote. |
| Reliability | Replay stays deterministic because `core.temporal` never reads the system clock ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)); callers pass `as-of` explicitly. |
| Latency | The `plain-edn-tables` check adds `~192 ns/order` (`~190 ms` per `1,000,000` orders, inferred). |
| Observability | Recording `fuel_board_published_at` beside `fuel_board_date` and `:rule-id` in traces removes guesswork during dispute triage. |

</details>
