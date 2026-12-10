# Extension analysis: Splitting truck linehaul and motorbike last mile

> **Post-submission analysis (isolated from `./run.sh`).** Part of [the extensions guide](README.md). The challenge scope stays fixed: nothing in this document changes `src/`, `test/`, or the judged `./run.sh` stdin/stdout output. The analysis below helps Thomas and Grace decide whether a future production engine should split a parcel's trip into truck linehaul plus motorbike last mile. Related extensions cover street-level alley access and truck bans ([real geography](geography.md)), parcel sizing and tour batching ([vehicle fit](vehicle-fit.md)), day-level transit learning ([promise accuracy](promise-accuracy.md)), and checkout reservations ([capacity holds](capacity-hold.md)).

## Decision summary

**Problem.** The [challenge brief](../../README.md) assigns each order one vehicle by lane or road distance (sections 2.2, 2.3, and 2.5) and simulates only origin pickup capacity. Delivery to the door is not modelled. In practice, every national parcel carrier in Vietnam moves inter-province parcels in two vehicle legs: trucks haul consolidated bags between sorting hubs, and motorbikes deliver standard parcels from a destination post office to the door. Meanwhile, [vehicle fit](vehicle-fit.md) measured `2–6` heavy parcels per `120`-parcel hub day landing inside narrow alleys that a truck cannot enter (`observed`).

**Recommendation.** Keep single-leg quoting in the judged baseline (`judgement`). If Mini Delivery/works later builds a production quote engine, adopt **`dest-hub-split`** as the default for inter-hub orders (`distance_km > motorbike_max_km`) that fit motorbike limits (`<= 20 kg`, `<= 50 × 40 × 50 cm`), paired with a **separate destination-hub capacity board** and **`hub-pickup`** (or curb-side handover) for heavy parcels in truck-blocked alleys.

One finding from our historical `1,000,000`-order 11.11 simulation drives that pairing (`reported`; see [split-linehaul-last-mile experiment](../experiments/split-linehaul-last-mile.md) for the recovered `1,000`-order reproducible check): `606,878` of `940,437` valid orders (`64.53%`) are truck orders that physically fit on a motorbike. Routing those inbound parcels through the existing origin motorbike pools in `capacity.json` pushes destination queues to `54` days in Đà Nẵng and `35` days in Hà Nội, because the brief sized those hubs for outbound pickup only. So adding a dedicated destination capacity board sized to the 7-day inbound rate is mandatory; doing so cuts destination slip back to `0` days at `p99` (`max 1` day).

**Decisions only Thomas and Grace can make:**

- Scope boundary: keep the quote engine pickup-only (matching national parcel APIs such as Giao Hàng Nhanh (GHN) and Giao Hàng Tiết Kiệm (GHTK) that price from ward tables and leave leg splitting to dispatch), or model destination-hub capacity and transfer time in quotes?
- Split trigger policy: apply `dest-hub-split` to every bike-eligible inter-hub parcel (`all-truck-interhub`, `64.53%` of 11.11 load), or only when the destination sits in an alley or active ban window (`alley-only` `24.23%`, `alley-or-ban` `30.69%`)?
- Heavy-in-alley fallback: when a parcel exceeds the motorbike cap (`20 kg`, `30 kg`, or `50 kg`) and lands inside a narrow alley, should operations require `hub-pickup`, require curb-side handover at the alley entrance, or reject the order?
- Transfer buffer and pricing visibility: add a `+1` day destination-hub transfer buffer to `promised_date` (safer for Service Level Objectives (SLOs)) or `+0` days (assuming overnight linehaul and morning sort), and keep one blended customer price while logging per-leg costs only in `--trace`?
- Second-leg overflow: when a destination motorbike hub is full on the parcel's arrival day, should the engine slip delivery to the next open day, cap maximum slip and offer `hub-pickup`, or reject?

---

## 1. Current state versus real-world carrier practice

Splitting a parcel's trip across vehicles is the **industry norm** for every hub-and-spoke parcel network, not an exception. Direct single-vehicle point-to-point delivery survives only on short intra-city on-demand courier runs (such as Ahamove, Lalamove, or GrabExpress, documented in [vehicle fit](vehicle-fit.md)) or full-truckload freight.

Primary carrier documentation across five Vietnamese networks and one global postal network confirms the same four-stage chain: first-mile pickup, automated sort centre, consolidated truck linehaul, and destination last-mile delivery.

| Carrier | First mile | Sort centre | Linehaul | Last mile | Primary source and label |
| --- | --- | --- | --- | --- | --- |
| **GHN** | Rider pickup or shop drop-off at local post office (`bưu cục`) | Automated regional sorting centre (e.g. `40,000 m²` Hà Nội 02 hub); recipients cannot collect there directly | Trucks load sorted bags at export gates and haul to destination ward or commune post offices | Motorbike riders (`shipper`) load sorted parcels at the destination post office and deliver to the door | [GHN Hà Nội 02 hub](https://ghn.vn/blogs/thong-tin-giao-hang/kho-trung-chuyen-ha-noi-02-ghn), [GHN post office guide](https://ghn.vn/blogs/thong-tin-giao-hang/buu-cuc-la-gi-tim-hieu-ve-buu-cuc-giao-nhan-hang-hoa), [GHN transport modes](https://ghn.vn/blogs/tip-ban-hang/cac-phuong-thuc-van-chuyen-va-cach-chon) (`opened`) |
| **GHTK** | Pickup staff collect at the shop or receive at a post office (`Bước 3`) | Local warehouse intake, automated weight-and-dimension scale, and route sorting (`Bước 4`) | Trucks or air freight move inter-province and heavy loads between transfer warehouses (`Bước 5`) | Destination hub (`kho đích`) hands parcels to local riders; motorbikes handle urban deliveries (`Bước 5–6`) | [GHTK 7-step express process](https://ghtk.vn/blog/quy-trinh-chuyen-phat-nhanh/) (`opened`) |
| **J&T Express** | Delivery staff collect from the sender's address or receive at a local post office (`Bước 1`) | Automated transit hub (`trung tâm trung chuyển`) weighs, measures, and routes parcels to the nearest destination post office | Consolidated linehaul trucks connect regional transit hubs north to south | Destination post-office staff dispatch parcels to local riders for door delivery (`Bước 2`) | [J&T transit hub guide](https://jtexpress.vn/news-detail/ban-co-biet-trung-tam-trung-chuyen-hang-hoa-la-gi), [J&T shipping flow](https://jtexpress.vn/vi/quy-trinh-van-chuyen-hang-hoa) (`opened`) |
| **Ninja Van** | Seller drops off at a collection point or driver picks up at the shop | Regional warehouse and sorting facility closest to the delivery address preps parcels for the final leg | Consolidated warehouse-to-warehouse movement across the network | Local driver dispatches from the destination sorting facility (`Out for delivery`) | [Ninja Van Vietnam parcel status FAQ](https://www.ninjavan.co/en-vn/recipient-faq/track-and-trace/what-does-my-parcel-status-mean) (`opened`; note: Ninja Van later ceased Vietnam express operations, `reported`) |
| **Viettel Post** | `2,200+` post offices and pickup staff collect parcels across all `63` provinces | Regional exploitation centres (`Trung tâm khai thác`) run automated sorters and autonomous robots | Dedicated truck fleet and daily air cargo connect regional hubs nationwide | Local post offices and postal carriers (`bưu tá`) execute final delivery to households and offices | [Viettel Post Southern Logistics Centre](https://viettelpost.com.vn/tin-tuc/viettel-post-khai-truong-trung-tam-logistics-mien-nam/) (`reported`; client-side page shell returned empty HTML to automated fetch) |
| **USPS** (global reference) | Local retail offices and carrier collection feed regional facilities | `60` Regional Processing and Distribution Centers (RPDCs) aggregate inbound and outbound regional volume | Long-distance surface and air linehaul runs strictly between RPDCs, feeding `~220` Local Processing Centers (LPCs) as destination transfer hubs | `400+` Sorting and Delivery Centers (S&DCs) and local delivery units dispatch last-mile carrier vehicles | [USPS Postmaster General 2023 network strategy](https://about.usps.com/newsroom/national-releases/2023/0524-organizational-strategy-pmg-louis-dejoys-keynote-address-2023-npf.htm) (`opened`) |

**What the brief's one-vehicle model hides.** The challenge brief intentionally simplifies a four-stage network into one origin pickup event so the engine stays deterministic inside a 6–8 hour timebox ([architectural drivers](../drivers.md)). Still, the one-vehicle model hides five real operational forces:

1. Destination last-mile capacity: `capacity.json` models origin pickup hubs only (`4` post-merger motorbike hubs and `3` regional truck hubs in the load fixture, `observed`). No hub tracks inbound delivery room at the destination.
2. Destination sort and transfer dwell: unloading a linehaul truck, scanning bags, and staging parcels for morning riders takes hours and often crosses a daily cut-off.
3. Alley access and municipal truck bans: sending a `truck` all the way to a residential door fails on `32.2%` of central Hanoi streets and `53.0%` of central Ho Chi Minh City streets (`observed` in [real geography](geography.md)), and violates peak truck bans under Hanoi Decision `01/2026/QĐ-UBND` and Ho Chi Minh City Decisions `23/2018` and `23/2019`.
4. Mixed fuel exposure: a split parcel burns diesel on the highway linehaul and petrol on the urban last mile, whereas the brief ties the whole fuel surcharge to one vehicle's fuel board.
5. Dual-leg failure risk: a parcel can leave the origin hub on time and still arrive late because the destination hub backed up or a street drop failed.

**Brief single-leg model versus real-world hub-and-spoke flow (process level, one inter-province parcel):**

```mermaid
flowchart LR
  shop["Shop order"] -->|"brief: distance > 35 km"| orig["Origin truck hub (pickup cap)"]
  orig -->|"brief: pickup + transit + extra days"| b_end["Brief promised date (no door)"]
  shop -->|"real: first-mile pickup"| sort["Origin sort centre"]
  sort -->|"real: truck linehaul (diesel)"| dest["Destination hub (sort + dwell)"]
  dest -->|"real: motorbike (petrol) or van"| door["Recipient door or hub pickup"]
```

Not shown: address normalisation ([GLOSSARY.md](../../GLOSSARY.md)), fuel-board lookup ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)), cash-on-delivery settlement, and multi-stop tour batching ([vehicle fit](vehicle-fit.md)).

---

## 2. Stakeholders and their stakes

| Stakeholder | What they gain or lose from a split |
| --- | --- |
| **Shop (sender)** | Gains reliable door delivery into narrow alleys and fewer failed-drop returns; loses checkout conversion if a split adds a `+1` day transfer buffer or a visible transfer surcharge. |
| **Recipient** | Gains actual doorstep delivery in `ngõ` and `hẻm` instead of walking to a main road; loses one day of speed when destination-hub transfer crosses a cut-off, or must travel to a hub for heavy items. |
| **Rider** | Gains safe, legal loads (`<= 20 kg`, `<= 50 × 40 × 50 cm`) batched into dense local tours (`65–70%` less riding distance in [vehicle fit](vehicle-fit.md), `observed`); loses earnings or faces fatigue if destination hubs dump unscheduled inbound surges onto local shifts. |
| **Hub operator** | Gains high truck fill rates on inter-province corridors and legal compliance during city truck bans; loses floor space and sort throughput unless destination hubs hold explicit inbound capacity and clear cut-off rules. |
| **Finance** | Gains lower linehaul cost per kilogram through consolidation and fewer failed-delivery redelivery costs; loses margin visibility if one flat lane fee hides a second handling touch and mixed diesel-plus-petrol fuel exposure. |

---

## 3. Business rules (Example Mapping)

The Example Mapping below specifies the rules a developer would need if Thomas and Grace approve `dest-hub-split` after the challenge. Each rule states its concrete examples and the open questions that still need a business answer.

### Rule 1: When a split applies

A parcel splits into `[:vehicle/truck :vehicle/motorbike]` when all three conditions hold: the linehaul distance exceeds `motorbike_max_km` (`35 km` in `roads.json`), the parcel fits the motorbike last-mile limits (`chargeable_g <= 20,000 g`, `actual_g <= 20,000 g`, sorted dimensions `<= 40 × 50 × 50 cm`), and the chosen trigger policy matches (`all-truck-interhub`, `alley-only`, or `alley-or-ban`). A parcel heavier than the motorbike cap cannot take a motorbike last mile. If its destination is a main road outside active ban hours, the truck completes delivery; otherwise the parcel routes to `hub-pickup` or curb-side handover.

- Standard inter-province split: a `2,500 g` box (`30 × 20 × 20 cm`) from Hồ Chí Minh to Hoàn Kiếm, Hà Nội (`1,145 km`, `> 35 km`) qualifies for `dest-hub-split` (truck linehaul from `Nam`, motorbike last mile from `Hà Nội`).
- Short motorbike run (no split): a `1,500 g` parcel from Đồng Nai to Hồ Chí Minh (`35 km`, `<= 35 km`) stays single-leg `motorbike`.
- Heavy parcel on main road (no split): a `45 kg` boxed appliance (`80 × 60 × 60 cm`) going to a wide main street in Đà Nẵng outside ban hours stays single-leg `truck`.
- Heavy parcel in narrow alley (cannot split to bike): a `45 kg` appliance going to a `1.5 m` Hanoi `ngách` exceeds the motorbike cap and cannot take a truck to the door; the engine offers `hub-pickup` (or rejects with `ALLEY_EXCEEDS_BIKE_CAP` if `hub-pickup` is disabled).
- Open question: should the motorbike cap stay at `20 kg` (national parcel norm at GHN and GHTK) or move to `30 kg` (on-demand courier norm at Ahamove and Lalamove)?

### Rule 2: What the quote shows

The customer-facing quote keeps **one total price** (preserving the lane tariff model shops expect from GHN and GHTK), while `--trace` records the per-leg breakdown (`linehaul_vehicle`, `last_mile_vehicle`, `dest_hub`, `transfer_days`, `dest_slip_days`). The surcharge follows the linehaul fuel board (`diesel`) unless Finance approves a blended fuel formula.

- Blended customer quote: a split order from Hồ Chí Minh to Hà Nội returns one `base`, one `surcharge`, and one `total` rounded half up to `1,000 VND`; `--trace` logs `legs: [truck, motorbike]`, `origin_hub: "Nam"`, `dest_hub: "Hà Nội"`.
- Optional handling surcharge: if Finance adds a fixed transfer fee (for example `3,000 VND` per split parcel), the fee folds into `base` on the quote and appears as `transfer_fee` in `--trace`.
- Open question: does Finance absorb last-mile transfer handling inside existing `SAME_REGION` and `CROSS_REGION` lane fees (which already price higher than `SAME_PROVINCE`), or add an explicit split-leg fee?

### Rule 3: How the promised date changes

For a split order, `promised_date` adds destination-hub transfer time (`transfer_days`) and any destination last-mile capacity slip (`dest_slip_days`) after linehaul arrival:

```text
arrival_date  = pickup_date + lane_transit_days + extra_days
dest_day      = first day >= (arrival_date + transfer_days) with room at dest_hub
promised_date = dest_day
```

- On-time destination hub with `+1` day transfer: order `2025-11-11` picks up `2025-11-11`, `CROSS_REGION` (`3` days) + `2` extra days (`1,145 km / 500 km`) = arrives `2025-11-16`. With `transfer_days = 1` and open room at `Hà Nội` on `2025-11-17`, `promised_date` is `2025-11-17` (`+1` day over baseline `2025-11-16`).
- Overnight sort with `+0` day transfer: the same order with `transfer_days = 0` and open room on `2025-11-16` keeps `promised_date = 2025-11-16`.
- Open question: does `lane_transit_days` in `fees.json` (`2` days `SAME_REGION`, `3` days `CROSS_REGION`) already include destination sort time (`transfer_days = 0`), or does a split require an extra `+1` day?

### Rule 4: Which hub capacity each leg consumes

Leg 1 consumes the origin regional truck hub (`truck_kg_per_day`) on `pickup_date`, exactly as in the baseline engine. Leg 2 consumes a **separate destination last-mile capacity board** (`dest_motorbike_kg_per_day`) keyed by the destination's post-merger province on `dest_day`. Keeping destination last-mile capacity separate from origin pickup capacity prevents inbound truck waves from starving local outbound shops.

- Two distinct hub reservations: a `3,000 g` split parcel from Hồ Chí Minh to Đà Nẵng reserves `3,000 g` on `[:truck "Nam" pickup_date]` and `3,000 g` on `[:dest-motorbike "Đà Nẵng" dest_day]`.
- Post-merger destination hub: a parcel addressed to `Hội An, Quảng Nam` after `2025-07-01` maps to post-merger province `Đà Nẵng` and consumes `[:dest-motorbike "Đà Nẵng" dest_day]`.
- Open question: in a multi-machine future ([ADR 0007](../decisions/0007-from-1m-to-20m-orders.md)), reserving two hubs atomically crosses partition keys (`origin_hub` and `dest_hub`). Should the engine keep one writer ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)) or accept asynchronous second-leg reservation?

### Rule 5: What happens when the second leg has no room

When the destination hub is full on `arrival_date + transfer_days`, the engine scans forward day by day until a day has room for `chargeable_g`, updating `promised_date`. If the slip exceeds a configured cap (`max_dest_slip_days`, for example `3` days), operations must choose between slipping further, offering `hub-pickup` at the arrival hub, or rejecting with `DEST_HUB_FULL`.

- One-day destination slip: a parcel arrives at `Đà Nẵng` on `2025-11-17`; `2025-11-17` is full, `2025-11-18` has room. Leg 2 reserves `2025-11-18` and `promised_date` shifts to `2025-11-18`.
- Slip cap reached, offer `hub-pickup`: a parcel would slip `5` days (`> max_dest_slip_days = 3`). If `hub-pickup` is enabled, the quote offers counter collection at the destination post office on `2025-11-17`; otherwise the quote either returns the `5`-day slipped date or rejects.
- Open question: when a parcel slips at the destination hub, does the engine keep the origin pickup reservation on day 1 (holding freight at the destination warehouse) or delay origin pickup too (backpressure)?

---

## 4. Options with forces

Four design options answer the split question. Every option assumes the judged `./run.sh` baseline stays untouched.

| Option | Customer impact | Operational cost | Effect on brief outputs | Undoability and forces | Build effort (`estimate`) |
| --- | --- | --- | --- | --- | --- |
| **`no-split`** (reject alley/ban orders or force truck to curb) | High friction: recipients in alleys (`32–53%` of urban streets) either face rejection or walk to a main road to meet a truck. | Lowest software and hub-handling cost; high hidden cost from failed deliveries, truck parking fines, and redelivery loops. | Zero schema or output changes; stays identical to the brief's single-leg model. | Easy to undo later because it adds no state; fails real urban operations as soon as door delivery starts. | `0` days (status quo) |
| **`dest-hub-split`** (truck linehaul + destination hub transfer + motorbike last mile) | Best doorstep experience for standard parcels (`<= 20 kg`); adds `+0` to `+1` day transfer buffer unless `transit_days` already absorbs it. | Adds destination sort handling and requires a dedicated `dest_motorbike_kg_per_day` capacity board; unlocks `65–70%` urban distance savings via multi-stop motorbike tours ([vehicle fit](vehicle-fit.md)). | Changes `promised_date` when transfer time or destination slip is non-zero; adds optional second-leg fields to `--trace`; needs a new capacity table in `data/`. | Moderate to undo: adding a second capacity reservation couples origin and destination hubs inside `HubCapacityBook` ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md)). | `1–2` engineering weeks (board schema, two-leg booking, trace fields, tests) |
| **`hub-pickup`** (recipient collects at destination post office or locker) | Acceptable fallback for heavy-in-alley parcels (`2–6` per `120`-parcel hub day) or peak overflow; poor default for everyday e-commerce parcels. | Lowest last-mile cost per parcel (eliminates rider drop and failed-attempt loops); requires post-office storage space and recipient notification. | Leaves `promised_date` at arrival + sort ready day; requires a `delivery_mode: "hub_pickup"` flag outside the brief's JSON contract. | Easy to undo or combine as a fallback option alongside `dest-hub-split`. | `3–5` engineering days (collection-point lookup and fallback rule, excluding customer UI) |
| **`van-third-tier`** (inner-city cargo van `< 950 kg`, exempt from Ho Chi Minh City peak truck bans) | Covers heavy parcels (`20–950 kg`) on wide streets and `3–4 m` alleys during peak hours without splitting; still cannot enter `1.5 m` Hanoi `ngách`. | Higher vehicle capex and lower drop density than motorbikes; avoids peak-hour ban stops in Ho Chi Minh City (Decision `23/2019/QĐ-UBND`, `reported`). | Adds a third vehicle keyword (`:vehicle/van`) to `fees.json` and `capacity.json`; does not change JSON quote keys. | Moderate to undo once tariff boards publish van rates; complements `dest-hub-split` rather than replacing it for small parcels. | `1` engineering week (vehicle-fit table, third fuel/capacity slot, van profile) |

**How the options fit together.** `dest-hub-split` and `hub-pickup` solve different parts of the same distribution. Standard parcels (`<= 20 kg`) belong on `dest-hub-split` because motorbikes handle urban alleys and multi-stop density far better than trucks. Heavy parcels (`> 20 kg`) in wide streets during peak hours belong on `van-third-tier`, while heavy parcels inside `1.5 m` alleys fall back to `hub-pickup` or curb-side handover.

---

## 5. Seeded experiment on the 1,000,000-order load set

To move the split decision from guesswork to numbers, an earlier Python simulation ran in `$TMPDIR` against the full `load/orders-1m.jsonl.gz` fixture and `load/data/` (`1,000,000` input lines, `940,437` unique valid orders, `49,884` duplicates, `9,679` rejected, all dated `2025-11-11`; `reported`). Because that `$TMPDIR` script was not committed at the time, its `1,000,000`-order figures stay labelled `reported`. The recovered runnable simulator and new `1,000`-order verification live in [split-linehaul-last-mile experiment](../experiments/split-linehaul-last-mile.md) (new verification checks `1,000` orders, not `1,000,000`).

### Parcel profile and split volume under three rule candidates

Every valid order in the 11.11 load set weighed `<= 7,200 g` chargeable weight (`p50 = 2,619 g`, `p90 = 4,526 g`, `p99 = 4,966 g`, `0` orders `> 20 kg`, `0` orders exceeding `50 × 40 × 50 cm`; `reported`). In other words, `100%` of the 11.11 load set physically fits on a motorbike, yet `606,878` orders (`64.53%`) are assigned to `truck` because `distance_km > 35 km`.

Because `orders-1m.jsonl.gz` carries ward-level addresses without street coordinates, we overlaid deterministic per-`order_id` flags using the observed urban rates from [real geography](geography.md): alley shares of `53.0%` in Hồ Chí Minh, `32.2%` in Hà Nội, and `30.0%` elsewhere (Experiment 1), plus an inner-ring peak truck-ban hit rate of `35.6%` in Hà Nội and Hồ Chí Minh (`66%` ban-zone overlap from Experiment 4 across `6.5` peak hours of a `12`-hour daytime delivery window, `inferred`).

| Rule candidate | Definition | Split orders on 1M load set | Share of valid orders (`940,437`) | Heavy-in-alley exceptions (1M load vs `vehicle-fit.md` 120-parcel mix) |
| --- | --- | ---: | ---: | --- |
| **`all-truck-interhub`** | Every `truck` order (`> 35 km`) fitting `<= 20 kg` and `<= 50 × 40 × 50 cm` | `606,878` | `64.53%` | `0` in 1M load (`reported`); `2–6` per `120` parcels (`1.7–5.0%`) in `vehicle-fit.md` (`observed`) |
| **`alley-only`** | Bike-eligible `truck` orders landing in a seeded narrow alley | `227,876` | `24.23%` | Same (`0` in 1M load; `2–6` per `120` parcels in heavy mix) |
| **`alley-or-ban`** | Bike-eligible `truck` orders landing in a seeded alley or peak truck ban | `288,599` | `30.69%` | Same (`0` in 1M load; `2–6` per `120` parcels in heavy mix) |

### Destination hub overload: why origin `capacity.json` cannot be reused

The sharpest finding came from comparing each destination province's inbound truck weight against the motorbike daily capacity already listed in `load/data/capacity.json` (`reported`):

| Destination province | `capacity.json` daily motorbike cap | Outbound motorbike load (11.11) | Inbound truck load (11.11) | Inbound truck orders | Inbound load / daily cap |
| --- | ---: | ---: | ---: | ---: | ---: |
| **Đà Nẵng** | `8,000 kg` | `50,097 kg` (`6.3 d`) | `444,722 kg` | `170,575` | `55.6 days` |
| **Hà Nội** | `8,000 kg` | `52,454 kg` (`6.6 d`) | `307,908 kg` | `118,261` | `38.5 days` |
| **Đồng Nai** | `23,000 kg` | `160,680 kg` (`7.0 d`) | `333,116 kg` | `128,092` | `14.5 days` |
| **Hồ Chí Minh** | `87,000 kg` | `606,170 kg` (`7.0 d`) | `495,591 kg` | `189,950` | `5.7 days` |

The brief sized `capacity.json` so every origin hub drains the 11.11 surge in `6–7` days (`baseline origin pickup slip: mean 2.98 d, p50 3 d, p90 6 d, max 6 d`, `reported`). Reusing those origin motorbike caps for inbound truck splits floods Đà Nẵng and Hà Nội with `38–56` days of freight:

| Rule candidate and destination pool | Split orders | Dest slip mean | Dest slip `p50` | Dest slip `p90` | Dest slip `p99` | Dest slip max (worst hub) |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| `all-truck-interhub` + shared origin motorbike pool | `606,878` | `10.61 d` | `4 d` | `32 d` | `49 d` | `54 d` (`Đà Nẵng`), `35 d` (`Hà Nội`) |
| `all-truck-interhub` + dedicated pool (same cap as origin) | `606,878` | `9.41 d` | `3 d` | `30 d` | `45 d` | `49 d` (`Đà Nẵng`), `32 d` (`Hà Nội`) |
| `alley-or-ban` + shared origin motorbike pool | `288,599` | `2.48 d` | `0 d` | `9 d` | `15 d` | `18 d` (`Hà Nội`), `15 d` (`Đà Nẵng`) |
| `alley-or-ban` + dedicated pool (same cap as origin) | `288,599` | `2.23 d` | `0 d` | `8 d` | `13 d` | `16 d` (`Hà Nội`), `12 d` (`Đà Nẵng`) |
| `alley-only` + shared origin motorbike pool | `227,876` | `1.59 d` | `0 d` | `6 d` | `12 d` | `15 d` (`Đà Nẵng`), `8 d` (`Hà Nội`) |
| `alley-only` + dedicated pool (same cap as origin) | `227,876` | `1.36 d` | `0 d` | `5 d` | `9 d` | `12 d` (`Đà Nẵng`), `7 d` (`Hà Nội`) |
| **`all-truck-interhub` + right-sized 7-day dedicated pool** | `606,878` | `0.00 d` | `0 d` | `0 d` | `0 d` | **`1 d`** (all four hubs) |

The right-sized dedicated pool set daily destination caps to each hub's 7-day inbound rate (`Hà Nội 44 t`, `Hồ Chí Minh 71 t`, `Đà Nẵng 64 t`, `Đồng Nai 48 t`) with `transfer_days = 1`. Because origin truck hubs already spread the 11.11 surge across `7` pickup days, inbound arrivals smooth out naturally and destination slip collapses to `0` days at `p99` (`max 1` day). The only net shift to `promised_date` is the explicit `+1` day transfer buffer.

**What this experiment does not prove.** The 11.11 load set contains no heavy parcels (`> 7.2 kg`) and no street coordinates, so heavy-in-alley counts still rely on [vehicle fit](vehicle-fit.md)'s `120`-parcel hub-day mix (`2–6` parcels, `observed`) and OpenStreetMap (OSM) alley percentages from [real geography](geography.md). In addition, the recovered Rule-C simulator in [split-linehaul-last-mile experiment](../experiments/split-linehaul-last-mile.md) omits the motorbike-fit weight and dimension gate (`<= 20 kg`, `<= 50 × 40 × 50 cm`), so its split counts apply only to the original all-bike-fit load and cannot be extrapolated directly to heavier parcel mixes.

---

## 6. Acceptance criteria for the recommended option (`dest-hub-split`)

The Given/When/Then examples below specify the behaviour a developer can build test-first if Thomas and Grace approve `dest-hub-split` post-submission.

### Scenario 1: Standard inter-hub parcel splits into truck linehaul and motorbike last mile

- **Given** `roads.json` with `motorbike_max_km = 35`, a `dest_motorbike_kg_per_day` board with `44,000 kg` for `Hà Nội`, `transfer_days = 1`, and empty hubs
- **When** an order dated `2025-11-11` weighs `2,500 g` (`30 × 20 × 20 cm`) from `Sài Gòn, Hồ Chí Minh` to `Hoàn Kiếm, Hà Nội` (`1,145 km`, `CROSS_REGION`, `transit_days = 3`, `extra_days = 2`)
- **Then** the engine reserves `2,500 g` on `[:truck "Nam" 2025-11-11]` and `2,500 g` on `[:dest-motorbike "Hà Nội" 2025-11-17]`
- **And** `pickup_date` is `2025-11-11`, `promised_date` is `2025-11-17`, the quote returns one blended `total`, and `--trace` records `legs: [:vehicle/truck :vehicle/motorbike]`, `transfer_days: 1`, and `dest_slip_days: 0`.

### Scenario 2: Destination hub full on arrival day slips the second leg

- **Given** `Đà Nẵng` has `1,000 g` remaining on `2025-11-17` and `64,000,000 g` remaining on `2025-11-18`, with `transfer_days = 1` and `max_dest_slip_days = 3`
- **When** a `3,000 g` split parcel arrives at `Đà Nẵng` on `2025-11-16` (earliest last-mile day `2025-11-17`)
- **Then** the engine leaves `2025-11-17` untouched, reserves `3,000 g` on `[:dest-motorbike "Đà Nẵng" 2025-11-18]`, sets `promised_date` to `2025-11-18`, and records `dest_slip_days: 1` in `--trace`.

### Scenario 3: Heavy parcel in a truck-blocked alley routes to `hub-pickup` fallback

- **Given** a motorbike cap of `20,000 g`, `hub-pickup` enabled as the heavy-in-alley fallback, and destination address flagged `:road-access :alley`
- **When** a `45,000 g` parcel (`80 × 60 × 60 cm`) ships from `Hồ Chí Minh` to a narrow `Hà Nội` alley (`1,145 km`)
- **Then** the engine does not assign `:vehicle/motorbike`, reserves only the origin truck hub, marks the trace `delivery_mode: :hub-pickup`, and sets `promised_date` to `arrival_date + transfer_days` (ready for counter collection).

### Scenario 4: Short-distance parcel stays single-leg motorbike

- **Given** `roads.json` with `motorbike_max_km = 35`
- **When** a `1,500 g` parcel ships from `Trấn Biên, Đồng Nai` to `Sài Gòn, Hồ Chí Minh` (`35 km`)
- **Then** the engine assigns single-leg `:vehicle/motorbike`, reserves only the origin `Đồng Nai` motorbike hub, adds `0` transfer days, and makes no destination hub reservation.

### Scenario 5: Split extension disabled preserves judged baseline parity

- **Given** the split extension is disabled (default for `./run.sh`)
- **When** `load/orders-1m.jsonl.gz` streams through `./run.sh`
- **Then** stdout stays byte-identical to the baseline SHA-256 checksum recorded in [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) and finishes under `60 s`.

---

## 7. Non-functional consequences: promise SLO and observability

Splitting a trip into two legs directly changes the promise Service Level Objective (SLO) that [real geography](geography.md) (minute-level `p90` last-mile arrival, `9.86%` late rate) and [promise accuracy](promise-accuracy.md) (day-level `ewma-p90-round`, `9.86%` total late rate) define.

**Compounding late rate and error budget.** On a single-leg promise with a `10%` late rate (`p90` target), `90%` of parcels arrive on time. When a parcel must clear two independent legs (linehaul arrival before the destination sort cut-off, `p_linehaul_late`, and destination last-mile delivery, `p_last_mile_late`), the combined late rate rises to roughly `1 - (1 - p_linehaul_late) × (1 - p_last_mile_late)` (`inferred`). So two independent `10%` legs produce a `19%` combined late rate, nearly doubling error-budget burn unless `transfer_days` absorbs linehaul variance or linehaul targets a tighter percentile (such as `p95`, `5%` late) before the sort cut-off.

**Latency and state coupling.** Adding a second capacity lookup inside the single-writer loop ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)) adds one extra `HubCapacityBook` probe per split order (sub-microsecond in RAM). The real cost appears only under multi-machine partitioning ([ADR 0007](../decisions/0007-from-1m-to-20m-orders.md)), where origin and destination hubs live on different partitions and require either a single writer or an asynchronous saga for the second leg.

**One metric to observe.** Watch **`split_handoff_late_rate`**: the share of split parcels that miss their destination-hub sort cut-off or slip past their quoted destination last-mile day (paired with median hub-transfer dwell hours). If `split_handoff_late_rate` rises while single-leg `on_time_promise_rate` stays flat, the bottleneck is destination sort capacity or cut-off timing rather than highway transit or urban traffic.
