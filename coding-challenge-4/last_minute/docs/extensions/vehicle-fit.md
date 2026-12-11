# Vehicle fit (`ext.vehicle-fit`) and future tour batching

> **Built 2-vehicle gate; third `van` tier and tour batching remain cut as future proposals (isolated from `./run.sh`).** Part of [the extensions guide](README.md). The data-driven 2-vehicle fit gate (`src/last_minute/coding_challenge_4/ext/vehicle_fit.clj`) is built and verified against dated boards in `data/ext/vehicle-fit-boards.json`. Extension code never enters `./run.sh`, and the judged `1,000,000`-order SHA-256 baseline stays untouched.

## Current behavior, entry points, and limits

`ext.vehicle-fit` evaluates parcel chargeable weight, actual weight, dimensions (with axis-aligned rotation), alley access, linehaul distance, and city truck-ban windows against dated `data/ext/vehicle-fit-boards.json` (queried via `core.temporal/board-on-or-before`). It returns either `{:decision :assign :vehicle ...}` for `:vehicle/motorbike` or `:vehicle/truck`, or `{:decision :flag :reason ...}` when no single-leg vehicle qualifies.

- **Confirmed demo defaults (Thomas, 2026-12-11):** `20 kg` and `50 × 40 × 50 cm` motorbike carry cap (matching national parcel carriers Giao Hàng Tiết Kiệm (GHTK) Express and Giao Hàng Nhanh (GHN)); heavy parcels inside truck-blocked alleys are flagged with an explicit reason rather than split or routed to curb-side handover.
- **Entry points and tests:** `mise exec -- bb check:engine` (`ext_data_loader_test.clj`, `ext_vehicle_fit_and_routing_test.clj`), `mise exec -- bb test:routing`, `mise exec -- bb ext:routing-demo`, and Acts 2 and 5 of `mise exec -- bb ext:story-demo` (Act 5 rehearses raising the motorbike cap from `20 kg` to `30 kg` in a temp JSON copy with zero code edits).
- **Current limits:** Not wired into `./run.sh`; classifies `:light` vs `:heavy` trucks from parcel chargeable weight as a demo proxy rather than legal truck gross-weight metadata, and checks `>= 2,500,000 g` inclusively for Hồ Chí Minh City (`> 2,500 kg` in legal text, `inferred`). Third `van` tier (`< 950 kg`) and multi-stop tour batching are cut and unbuilt.

## Business requirement and metric to watch

The challenge engine assigns a vehicle from lane or road distance alone (`core.pricing/stage-price-and-check-order-day-limit`, `observed`), never from parcel weight, dimensions, or alley access. Watch **vehicle-reassignment rate at pickup** (share of quoted orders that a dispatcher must downgrade, upgrade, or split; target under `1%`, `inferred`).

## Future proposal (unbuilt): third `van` tier and multi-stop tour batching

Beyond the built 2-vehicle gate, earlier prototype exploration evaluated a **third vehicle tier** (inner-city van under `950 kg` payload, exempt from Hồ Chí Minh City peak truck bans) and offline multi-stop motorbike tour batching using a Vehicle Routing Problem with Time Windows (VRPTW) solver (`ortools-cvrptw` or JVM `jsprit`). Both remain cut as future proposals (estimated `1–2` engineering weeks if approved later). Three historical prototype findings from that exploration (`observed`):

- Stock routing-engine profiles fail on Vietnamese streets out of the box. GraphHopper `11.1`'s bundled `motorcycle.json` blocks every road where `!car_access` (`opened` in the JAR), locking motorbikes out of `motorcar=no, motorcycle=yes` alleys, while its bundled `truck.json` assumes an `18`-tonne, `3 m`-wide European semi-truck. Custom Vietnam profiles (`vn_motorbike`, `vn_truck`) changed `24/50` (`48%`) central Hanoi routes by `> 50 m` (mean truck detour `+364 m`, max `+1,402 m`) and forced `5/50` (`10%`) truck routes to snap `> 50 m` outside narrow alleys.
- The motorbike carry limit shifts both fleet mix and alley conflicts. Across `120` seeded hub-day parcels (`70%` `1–5 kg`, `15%` `6–20 kg`, `10%` `21–50 kg`, `5%` `55–220 kg`, `30%` in alleys), raising the motorbike carry cap from `20 kg` to `30 kg` to `50 kg` drops the parcels needing a truck or split from `18` (`6` in alleys) to `15` (`4` in alleys) to `6` (`2` in alleys).
- Multi-stop tour batching cuts urban motorbike distance by roughly two-thirds. Solving the same `120`-parcel hub day with Google OR-Tools `9.15` under `2`-hour delivery time windows cut total distance by `65.1%` at a `20 kg` cap (`768.2 km` to `267.9 km`, `22` tours), `69.1%` at a `30 kg` cap (`795.8 km` to `246.0 km`, `18` tours), and `70.2%` at a `50 kg` cap (`865.5 km` to `258.2 km`, `19` tours), each solving in `2.0 s`.

Estimated build effort if approved later is `1–2` engineering weeks (`estimate`). Plan `2–3` days for the data-driven vehicle-fit table (`max_weight_g`, `max_dims_cm`, third vehicle tier) and breaking the `stage-route` / `stage-price-and-check-order-day-limit` cycle; `3–5` days for custom Vietnam vehicle profiles; and `3–4` days for an offline hub-day tour batcher outside the `1,000,000`-order quote hot path.

## One metric to watch

Watch **vehicle-reassignment rate at pickup** (share of quoted orders that a rider or hub dispatcher must downgrade from truck to motorbike, upgrade from motorbike to van or truck, or split because of weight, dimensions, or alley width). Target under `1%` once the vehicle-fit table and alley-access overlay are active (`inferred`).

## Day-one seam for `last_minute/`

Read vehicle names from `fees.json` and `capacity.json` rather than hardcoding two-way `if` checks across pricing. In the rebuilt `last_minute/src/`, `core.domain/wire->vehicle`, `shell.data/fees-schema` (`[:enum "motorbike" "truck"]`), and `core.dispatch/hub-slot` (`(if (= vehicle :vehicle/motorbike) :motorbike :truck)`) are the only three places that assume two vehicles (`observed` in `core/domain.clj`, `shell/data.clj`, and `core/dispatch.clj`). Replacing the `if` in `hub-slot` and `daily-capacity-g` with a map lookup by vehicle keyword costs `10–15` minutes (`estimate`) and adds zero dependencies. Leave `fees-schema` and `capacity.json` unchanged on day one so the judged baseline stays untouched.

## Decisions confirmed by Thomas (2026-12-11)

Two-leg split policy (truck linehaul plus motorbike last mile) is analysed separately in [split linehaul and last mile](split-linehaul-last-mile.md), and the minimal demo keeps only the two baseline vehicles (motorbike and truck) with no van tier or tour solver.

- **Motorbike carry limit:** `20 kg` and `50 × 40 × 50 cm`, the standard tier of the national parcel carriers Giao Hàng Tiết Kiệm (GHTK) Express and Giao Hàng Nhanh (GHN). On-demand couriers allow `30 kg` standard and `50–80 kg` bulky with surcharges (`opened`); that remains the evidence for revisiting the limit.
- **A heavy parcel inside a truck-blocked alley** (`2–6` such parcels per `120`-parcel hub-day in our prototype, `observed`): the gate flags it with an explicit reason rather than choosing curb-side handover or a split.

## What Vietnamese carriers and law publish

Vietnamese carriers separate standard motorbike parcels from heavy or bulky freight by both weight and three-dimensional size. Every carrier also applies a volumetric divisor (`L × W × H / divisor`) identical in structure to the challenge brief (`L × W × H / 5` in grams):

| Carrier | Standard motorbike cap | Oversized / heavy tier | Volumetric formula | Source and label |
| --- | --- | --- | --- | --- |
| **GHTK** | `< 20 kg`, max `100 cm` per side (`Express`) | `BBS`: `20–300 kg` order total, max `50 kg` per box, max `100 cm` per side | `Express`: `/ 6,000`; `BBS`: `/ 4,000` | [GHTK fee schedule PDF (Dec 2025)](https://s.giaohangtietkiem.vn/files/templates/Bieuphi_Giaohangtietkiem.pdf) (`opened`) |
| **GHN** | Standard tier `< 20 kg` (`reported`); Road Traffic Law bike overhang: `<= 0.3 m` each side, `<= 0.5 m` rear, `<= 1.5 m` height | Heavy service: up to `50 kg` per box, up to `5 tonnes` combined via truck | `/ 5,000` (same ratio as challenge brief) | [GHN pricing](https://ghn.vn/pages/bang-gia-moi-sieu-tiet-kiem), [GHN bulky guide](https://ghn.vn/blogs/thong-tin-giao-hang/cap-nhat-quy-dinh-cho-hang-cong-kenh) (`opened`) |
| **Ahamove** | `< 30 kg` and `< 50 × 40 × 50 cm` | Bulky bike surcharge: `2H` up to `60 kg` (`70 × 60 × 70 cm`); `Siêu Tốc` up to `80 kg` (`90 × 70 × 90 cm`); above `80 kg` requires `Xe Tải Van` | Tiered by size class (`M`, `XL`, `2XL`) | [Ahamove motorbike guide](https://ahamove.com/huong-dan-dat-don-dich-vu-giao-hang-bang-xe-may-ahamove) (`opened`) |
| **Lalamove** | Regular motorcycle: max `30 kg`, `50 × 40 × 50 cm` | Oversized motorcycle: max `50 kg`, `60 × 50 × 60 cm`; heavier shifts to `500 kg` van or truck | Tiered by vehicle class | [Lalamove Vietnam T&C](https://www.lalamove.com/en-vn/terms-and-conditions) (`opened`) |
| **GrabExpress** | Economy `5 kg` (`20 × 25 × 20 cm`); Standard/Instant `30 kg` (`50 × 40 × 50 cm`) | Large bike `50 kg` (`60 × 70 × 60 cm`); heavier shifts to three-wheeler, van, or truck (`400–1,000 kg`) | Tiered by service class | [Grab Vietnam Help Centre](https://help.grab.com/passenger/vi-vn/360000169087-Toi-co-the-yeu-cau-giao-nhung-hang-hoa-nao) (`reported`) |

No Vietnamese carrier allows a `200 kg` single parcel on a motorbike. Every carrier splits at `20 kg` or `30 kg` for standard bike service and moves to a van or truck above `50–80 kg`.

## Vehicle-fit gate and split-leg flow

**Breaking the vehicle-distance cycle (component level, quote and dispatch split):**

```mermaid
flowchart LR
  order["order: weight, dims, from, to, hour"] -->|"actual + vol weight"| gate["vehicle-fit gate (EDN table)"]
  gate -->|"<= bike cap & dims"| router["route resolver (geography.md)"]
  gate -->|"> bike cap or dims"| heavy["van (<950 kg) or truck only"]
  heavy -->|"check alley snap & ban"| router
  router -->|"reachable"| quote["price + reserve hub capacity"]
  router -->|"alley blocked"| split["two-leg split or curb handover"]
  quote -.->|"post-cutoff batch"| vrp["offline hub-day VRPTW builder"]
```

Not shown: fuel-board and merger-date resolution ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)), single-writer capacity booking ([ADR 0006](../decisions/0006-one-writer-and-ordered-output.md)), and rule-placement trade-offs ([ADR 0009](../decisions/0009-where-business-rules-live.md)).

<details>
<summary>Measured prototype results (Experiments 3 and 6), property tests, and codebase seams</summary>

All prototypes ran in `$TMPDIR` using Geofabrik `vietnam-261209.osm.pbf` (central Hanoi slice), GraphHopper `11.1`, Valhalla `3.9.3`, and Google OR-Tools `9.15.6755`. Scripts stay in `$TMPDIR` and can be copied to `dev/spikes/` if approved later.

### Experiment 3: Motorbike vs truck profiles on 50 real Hanoi pairs

We routed `50` seeded origin-destination pairs (`30` main-to-main, `20` main-to-alley) on central Hanoi OpenStreetMap data (`51,965` nodes, `14,922` ways; `observed`):

| Engine and profile pair | Pairs changing `> 50 m` | Mean truck distance delta | Truck hard-blocked | Truck blocked or forced `> 50 m` alley snap |
| --- | ---: | ---: | ---: | ---: |
| GraphHopper `11.1` (`vn_motorbike` vs `vn_truck`) | `24/50` (`48%`) | `+364 m` (max `+1,402 m`) | `0/50` | `5/50` (`10%`) |
| Valhalla `3.9.3` (`motorcycle` vs `truck` `2.5 t` / `2.1 m`) | `20/50` (`40%`) | `+138 m` | `0/50` | Not snapped-measured separately |

Opening `com/graphhopper/custom_models/motorcycle.json` and `truck.json` inside `graphhopper-web-11.1.jar` (`opened`) showed why stock profiles fail in Vietnam. Stock `motorcycle.json` blocks `!car_access` and penalizes `MOTORWAY || TRUNK` (`0.1`) for European leisure touring, while stock `truck.json` blocks `max_width < 3` and `max_weight < 18` for heavy semi-trucks. Our custom `vn_motorbike` allowed `SERVICE` and `LIVING_STREET` at `15 km/h` while blocking `MOTORWAY`. Our custom `vn_truck` blocked `SERVICE`, `LIVING_STREET`, `hgv == NO`, `max_width < 2.2`, and `max_weight < 2.5`.

Even with `vn_truck` blocking `service=alley`, only `5/50` pairs forced a `> 50 m` snap because many central Hanoi alleys are short (`< 50 m` to a residential street) or untagged (`53.34%` carry no width or access tag, Experiment 1 in [geography.md](geography.md)). Detecting narrow `ngách` reliably therefore needs either a local alley-width overlay or a carrier-maintained level-4 address table (as GHTK uses, [address-nlp.md](address-nlp.md)).

### Experiment 6: Hub-day multi-stop tours (Google OR-Tools `9.15`) vs one-parcel-per-trip

We generated one hub-day of `120` seeded parcels (`seed=42`) in a `6 km × 6 km` urban service zone (`0.4–4.5 km` from the hub, Manhattan × `1.25` circuity, `20 km/h` riding speed, `4 min` stop service time, `2`-hour delivery time windows across `08:00–18:00`, `30%` in narrow alleys). Weight distribution was `70%` `1–5 kg`, `15%` `6–20 kg`, `10%` `21–50 kg`, and `5%` `55–220 kg`. Each policy ran Google OR-Tools `9.15` Capacitated VRPTW (`PATH_CHEAPEST_ARC` plus `GUIDED_LOCAL_SEARCH`, `2 s` limit; `observed`):

| Bike carry limit policy | Bike-eligible parcels | Need truck or split (of which in alleys) | One-parcel-per-trip distance | OR-Tools CVRPTW tours & distance | Distance saved |
| --- | ---: | ---: | ---: | ---: | ---: |
| `20 kg` (GHTK / GHN standard) | `102` | `18` (`6` in alleys) | `102` trips, `768.2 km` | `22` tours (max `20 kg`), `267.9 km` | `65.1%` |
| `30 kg` (Ahamove / Lalamove / Grab standard) | `105` | `15` (`4` in alleys) | `105` trips, `795.8 km` | `18` tours (max `30 kg`), `246.0 km` | `69.1%` |
| `50 kg` (Grab Large / Lalamove Oversized / GHN box max) | `114` | `6` (`2` in alleys) | `114` trips, `865.5 km` | `19` tours (max `50 kg`), `258.2 km` | `70.2%` |

Two operational lessons stand out (`observed`). Raising the cap from `20 kg` to `30 kg` moves only `3` parcels, whereas raising it from `30 kg` to `50 kg` cuts truck or split exceptions by `60%` (`15` down to `6`) at the cost of rider safety. Every policy still leaves `2–6` heavy parcels inside truck-blocked alleys, so a vehicle-fit gate alone cannot deliver a `120 kg` appliance down a `1.5 m` `ngách`. Operations must pair the gate with either a two-leg split or curb-side handover.

### Property tests

- Across all three carry-limit runs (`20 kg`, `30 kg`, `50 kg`) in Experiment 6, assertions verified `route_load <= bike_limit_kg` on every tour, `tw_start <= arrival <= tw_end` at every stop, and `100%` of bike-eligible parcels visited (`PASS`).
- Across Experiment 3, `50/50` GraphHopper `vn_truck` routes contained zero `service` or `living_street` segments (`PASS`).

### Seams in `last_minute/src/` and rule placement

In `src/last_minute/coding_challenge_4/core/pricing.clj`, `stage-price-and-check-order-day-limit` chooses `vehicle` after `stage-route` using only `distance_km <= motorbike_max_km` (post-roads) or `(:vehicle lane-cfg)` (pre-roads) (`observed`). Moving vehicle eligibility ahead of `stage-route` adds a `stage-vehicle-fit` step that reads `chargeable-weight-g` and raw dimensions, emits eligible vehicle tiers, and passes the chosen vehicle into `route-resolver`.

Adding a third vehicle tier (`:vehicle/van`) touches `core.domain/wire->vehicle`, `shell.data/fees-schema` (`[:enum "motorbike" "van" "truck"]`), `shell.data/load-rules` (`fuel-cfg` and `cap-boards`), and `core.dispatch/hub-slot` (keyword lookup instead of a binary `if`).

Per [ADR 0009](../decisions/0009-where-business-rules-live.md), storing the vehicle-fit policy table (`vehicle`, `max_actual_g`, `max_chargeable_g`, `max_side_cm`, `max_sum_cm`, `allowed_in_alley?`, `ban_class`) as plain Extensible Data Notation (EDN) data loaded once at startup keeps online quoting deterministic and sub-microsecond. Multi-stop tour optimization (`ortools-cvrptw` or JVM `jsprit`) runs offline per hub-day after pickup cut-off so solver time (`~2 s` per hub-day) never enters the `1,000,000`-order quoting loop.

### Implemented minimal `ext.vehicle-fit` data-driven gate

To fit inside an 8-hour box alongside the dual-city routing demo, `src/last_minute/coding_challenge_4/ext/vehicle_fit.clj` implements only the two baseline vehicles (`:vehicle/motorbike` and `:vehicle/truck`) with no van tier, no tour solver, and no split-leg routing. It evaluates chargeable weight, actual weight, orientation-independent dimensions, road access (`:main` or `:alley`), city, departure hour/minute, ban-zone membership, and linehaul distance against dated JSON boards loaded from `data/ext/vehicle-fit-boards.json` via `ext.data/load-ext-data` and `core.temporal/board-on-or-before`. No city names or policy constants live in Clojure source.

Defaults in `data/ext/vehicle-fit-boards.json`, confirmed by Thomas on 2026-12-11:

- **Motorbike**: `<= 20,000 g` chargeable and actual weight, `<= 50 × 40 × 50 cm` dimensions, `<= 25 km` single-leg linehaul, allowed in alleys, exempt from truck bans.
- **Truck**: `<= 5,000,000 g`, `<= 400 × 200 × 200 cm` on main roads; enforces dated municipal ban windows (`06/2013/QĐ-UBND` to `01/2026/QĐ-UBND` in Hà Nội; `23/2018/QĐ-UBND` to `23/2019/QĐ-UBND` in Hồ Chí Minh City).
- **Flagging**: parcels that cannot finish on a single motorbike or truck leg (heavy parcels in alleys, alleys beyond motorbike range, or trucks inside an active ban window) return `:decision :flag` with an explicit reason keyword rather than assigning an illegal vehicle.

### How the vehicle-fit limits were tuned

Following David Sweet, *Experimentation for Engineers: From A/B testing to Bayesian optimization* (Manning, 2023; book claims below are `NotebookLM-reported, chapter not verified`), the motorbike carry-limit sweep separates a primary optimizing metric from safety guardrails (*Chapter 7: Managing business metrics*). `max_chargeable_g` and `max_dims_cm` control the split between motorbike and truck assignments, which moves total urban riding distance (the primary metric) alongside rider-safety and alley-reassignment risk (the guardrail metrics). We varied the motorbike cap across `20 kg`, `30 kg`, and `50 kg` on `120` seeded hub-day parcels (`seed=42`, `30%` in alleys) with Google OR-Tools `9.15` (`observed`). Raising the cap from `20 kg` to `30 kg` shifted only `3` parcels (`18` to `15` truck or split exceptions), whereas `50 kg` cut exceptions to `6` at the cost of rider overload risk. So we proposed `20 kg` (`50 × 40 × 50 cm`, `25 km` max linehaul) as the conservative limit matching the GHTK and GHN standard tiers, and Thomas confirmed it on 2026-12-11.

Still, an offline VRPTW simulation cannot stand in for a live hub pilot because historical or synthetic inputs lack real behavioral counterfactuals such as rider fatigue, curb loading time, and street-level alley refusals (*Chapter 1: Optimizing systems by experiment*). Confirm any cap increase above `20 kg` with a live pilot tracking pickup reassignment rate as a guardrail (*Chapter 8: Practical considerations*).

</details>
