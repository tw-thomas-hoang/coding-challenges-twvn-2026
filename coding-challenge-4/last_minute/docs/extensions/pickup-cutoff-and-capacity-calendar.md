# Extension proposal: Pickup cut-off and capacity calendar

> **Not part of the submission.** Proposal for later (part of [the extensions guide](README.md)). Nothing here enters `src/`, `test/`, or `run.sh`. For the shared rule-placement decision and runnable prototype, see [ADR 0009](../decisions/0009-where-business-rules-live.md), [rule-representation comparison](../experiments/rule-representation-comparison.md), and [dev/spikes/rule-representation/time-and-calendar/](../../dev/spikes/rule-representation/time-and-calendar/). Post-cut-off date rollovers interact with [price-lock window](price-lock-window.md), and storm overrides pair with [promise accuracy](promise-accuracy.md).

## Business requirement

Orders placed after a hub's daily pickup cut-off time (for example `17:00` local time) must start capacity allocation on the next calendar day. Hub capacity must also drop to zero or a reduced limit on Tết holidays, typhoon days, and unplanned hub closures. Line-haul and hub operations pay for this feature because promising same-day pickup after dispatch departs guarantees missed Service Level Agreements (SLAs).

## Recommendation and effort

Model both `pickup-cutoff` and `capacity-calendar` as decision tables using `plain-edn-tables` (Clojure data notation (EDN) rows evaluated by pure functions), backed by a flat `calendar-overlay-map` file generated offline for annual holidays such as Tết. On the real `100,000`-order slice, the plain table prototype ran at `1.28 µs/order` combined (`2` EDN lines and `0` code edits to add a typhoon cap, observed). By contrast, `data-dsl-interpreter` (a small domain-specific language (DSL) interpreter) ran at `2.35 µs/order`, and `odoyle-rules` `1.3.1` ran `73x` slower at `93.27 µs/order` (observed). With both policies disabled, the full `1,000,000`-order stream matched SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,791.5 ms` (observed). Estimated build effort is `2–3` engineering days (estimate).

## One metric to watch

Watch `calendar_slip_days_p95`, the 95th-percentile pickup delay caused by cut-offs and calendar closures per hub.

## Day-one seam for `last_minute/`

Include one `capacity-for-day` helper wrapping `board-on-or-before` and bind the dispatch loop's start date to a local `first-eligible-day` value (estimated cost `10` minutes inside the 6–8 hour box). Skip `ZonedDateTime` parsing, cut-off clocks, and holiday exception files on day one because the brief supplies `YYYY-MM-DD` dates only.

## Open questions for Thomas and Grace

- How much is data-DSL ergonomics worth if future calendar rules need new predicate fields beyond hub, date, and slip count?
- Does a post-cut-off order lock fuel prices on its original `created_at` date, or on the rolled `first_eligible_day`?
- Should cut-off times be set once per region (for example `17:00 Asia/Ho_Chi_Minh`) or set separately per hub and vehicle type?
- During a multi-day holiday such as Tết, should the engine reject orders when slip exceeds a limit (for example `10` days) or keep sliding `pickup_date` forward?

## What real products do

**Norm.** Daily cut-offs push late orders to the next operating day, and multi-day holidays pause pickup and delivery before auto-resuming on the published return date. Global carriers lock transit guarantees and weekly surcharges to the physical pickup or tender date rather than the label-creation date ([United Parcel Service (UPS)](https://www.ups.com/us/en/support/shipping-support/shipping-costs-rates/fuel-surcharges.page), [FedEx](https://www.fedex.com/en-us/shipping/fuel-surcharge.html), `reported`; direct fetches hit anti-bot gates).

**Range seen across Vietnam and global carriers:**
- **Daily pickup cut-offs:** [Giao Hàng Nhanh (GHN)](https://ghn.vn/blogs/thong-tin-giao-hang/chi-tiet-thoi-gian-giao-hang-cua-cac-don-vi-van-chuyen) runs `08:00–12:00` and `13:00–18:00` shifts daily (`opened`), rolling late orders to the next day (`reported`). [Viettel Post](https://viettelpost.com.vn/cau-hoi-thuong-gap-faqs/quy-dinh-nhan-hang/thoi-gian-viettel-post-den-lay-hang-tai-nha/) splits urban pickups at `10:00` and `16:00` and moves post-`16:00` orders to `N+1` (`reported`). [Giao Hàng Tiết Kiệm (GHTK)](https://ghtk.vn/blog/chuyen-phat-nhanh-may-ngay-toi/) rolls orders placed after `12:00` to the next day (`reported`) while showing the active fuel surcharge at order creation ([GHTK fuel notice](https://ghtk.vn/tin-cho-nha-ban/ghtk-thong-bao-ve-viec-dieu-chinh-giam-phu-phi-xang-dau-co-hieu-luc-tu-12h-ngay-04-12-2026/), `opened`). J&T Express Vietnam operates `08:00–20:00` (`17:00–18:00` in rural districts, `reported`). Ninja Van Vietnam exited domestic express in September 2025 (`reported`).
- **Tết and holiday closures:** [GHTK](https://ghtk.vn/tin-cho-nha-ban/ghtk-thong-bao-lich-lam-viec-tet-nguyen-dan-xuan-at-ty/) closed for `7` days (`28` Chạp to `05` Giêng) with pre-Tết pickup cut-offs tiered from `16:00` on `22` Chạp (inter-regional) to `12:00` on `26` Chạp (Hồ Chí Minh and Hà Nội Xfast) (`opened`). [J&T Express Vietnam](https://jtexpress.vn/en/news-detail/thong-bao-lich-lam-viec-tet-ty-2025) closed for `6` days (`28` Tết to `04` Tết) and queued orders created on `23–27` Tết for priority handling after reopening (`opened`).

**Outliers.** Viettel Post keeps selected major post offices open `08:00–17:00` during Tết for counter drop-offs while holding line-haul dispatch until reopening, and restricts perishables and parcels longer than `1.5 m` (`reported`). Global carriers suspend standard pickup on public holidays and levy seasonal Demand Surcharges during peak weeks instead of hard-rejecting late orders (`reported`).

Decision for Thomas and Grace: when an order misses a daily cut-off or lands on a Tết closure, should fuel pricing follow `created_at` or the rolled pickup date, and should multi-day closures keep sliding automatically or reject past a slip cap?

<details>
<summary>Detailed shape, seams, four-level test list, three-representation benchmark, storage options, and non-functional qualities</summary>

### Shape classification and seams in the current design

Both policies are single-pass decision tables: `pickup-cutoff` maps `(hub/region, vehicle, request-time vs cutoff-time)` to `same-day` or `next-day`, and `capacity-calendar` maps `(hub, candidate-day, exception-kind, slip-days)` to `normal`, `scaled-cap`, `closed-slide`, or `closed-reject`. Neither needs a forward-chaining rule engine under developer-owned Git rules.

Three code boundaries keep integration local: `:created_at` parsing in `last-minute.coding-challenge-4.core.normalize/parse-order` (`observed`), `O(log n)` capacity lookup in `last-minute.coding-challenge-4.core.temporal/board-on-or-before` ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)), and the `(.plusDays day 1)` allocation loop in `last-minute.coding-challenge-4.core.dispatch/find-and-book-pickup-day!` (`observed`). The loop can slip past zero-capacity days automatically once a future calendar extension adds a `max-slip-days` guard.

### Four-level test list and architectural constraints

- Level 1 (Example Mapping): hub/vehicle cut-offs (Hồ Chí Minh motorbike `17:00`, truck `15:00`; Hà Nội motorbike `16:30`; defaults `15:30` truck, `17:00` motorbike) and calendar exceptions (Tết closure, Đà Nẵng `50%` typhoon cap, Hà Nội unplanned closure, normal day).
- Level 2 (Rule coverage): `100%` of the `11` cut-off and calendar rows (`17/17` combined), including `request-time == cutoff` (`same-day`), `+1` minute (`next-day`), and `slip-days == max-slip-days` (`closed-reject`).
- Level 3 (Properties): cut-off compares request time as pure data with zero wall-clock calls, append-only write-ahead log (WAL) replay is byte-identical, and disabling both policies (`:enabled? false`) matched `1,000,000`-order SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` in `7,791.5 ms` (observed).
- Level 4 (11.11 scale scenario): first `100,000` real orders from `load/orders-1m.jsonl.gz` (`67,581` same-day, `32,419` next-day, `100,000` allocated, identical across all three representations, observed).
- Constraints: cut-off and calendar rules use no time-to-live (TTL) timer, no sweeper, and no wall clock. Concurrency uses one `atom` per hub, or `refs` in one `dosync` for hub+dedup (no `agent`). Persistence uses append-only WAL replay through the same pure functions.

### Three-representation comparison (Clojure 1.12.7, observed)

Median of 3 measured runs after 5,000-order warmup on the real `100,000`-order slice. Rehearsed rule change adds `typhoon-50pct-cap` for Hồ Chí Minh on `2025-11-13`:

| Representation | Tests passing | Rule row coverage | Add `typhoon-50pct-cap` | 100k slice median | Cost per order | Hardest test to express |
| --- | --- | --- | --- | --- | --- | --- |
| `plain-edn-tables` | 31/31 + 100k match | 100% (17/17) | 2 lines (2 EDN + 0 code), ~2 min (estimate) | `128.0 ms` (`118.6–157.9 ms`) | `1.28 µs/order` | Composing cut-off rollover with a closed-day slip requires end-to-end dispatch loop replay tests. |
| `data-dsl-interpreter` | 31/31 + 100k match | 100% (17/17) | 3 lines (3 EDN + 0 code), ~2 min (estimate) | `234.8 ms` (`229.5–248.1 ms`) | `2.35 µs/order` | Each hub/vehicle cut-off needs two rows (`<=` and `>`) unless the interpreter adds a branch action. |
| `odoyle-rules` (`1.3.1`) | 31/31 + 100k match | 100% (17/17) | 9 lines (8 new rule + 1 guard), ~10 min (estimate) | `9,326.5 ms` (`9,296.4–9,408.2 ms`) | `93.27 µs/order` | Fallback rules (`co-default-*`, `cal-normal`) require explicit negative guards for every new exception. |

A same-model blind reader predicted `5/6` cut-off and calendar cases from the standalone EDN tables alone (outside judge still pending: Grace or another vendor's model). The single miss occurred on the typhoon partial-capacity row because the table omitted an explicit `:action :scaled-cap` keyword (the reader still predicted the exact `4,000,000 g` cap). Swapping representations behind `(cutoff input)` and `(calendar input)` touches one module.

### Storage options and non-functional qualities

| Option | Mechanism | Forces |
| --- | --- | --- |
| `calendar-overlay-map` | Layer a flat `calendar-exceptions.edn` (or JSON) overlay of explicit `YYYY-MM-DD` dates over `board-on-or-before`. | Keeps `capacity.json` for long-lived step changes; short holiday or storm exceptions never need a matching restore board. |
| `dense-capacity-boards` | Encode every holiday as two entries in `capacity.json` (drop on day D, restore on day D+1). | Zero new files; leaves a hub closed indefinitely if an operator forgets the restore row. |
| `rule-engine-calendar` | Embed a lunar-calendar library (for Tết) inside the quote engine. | Automates annual dates; pulls calendar complexity and timezone edge cases into the hot path. |

Non-functional qualities keep the rollout safe. Reliability needs a bounded `max-slip-days` guard. Latency adds `1.28 µs/order` (observed). Observability logs `cutoff_rolled` and `calendar_override_reason` in `--trace`. Security rejects malformed exception files at startup via Malli schemas ([ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)).

</details>
