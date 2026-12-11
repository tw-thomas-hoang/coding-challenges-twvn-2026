# Extension proposal: Real geography and vehicle-aware routing

> **Post-baseline extension slice (isolated from `./run.sh`).** Part of [the extensions guide](README.md). After the judged baseline passed all acceptance checks, the team built a city-agnostic in-process routing slice under `src/last_minute/coding_challenge_4/ext/` (`ext.data`, `ext.routing-graphhopper`, `ext.routing-cache`, `ext.routing-address`, `ext.routing-promise`, and `ext.routing-demo`). Committed extension datasets live in `data/ext/` (validated once at startup with Malli) for both Hà Nội and Hồ Chí Minh City; downloaded OpenStreetMap extracts and graph caches stay gitignored in `.map-cache/`. Tests live in `test/last_minute/coding_challenge_4/ext_data_loader_test.clj`, `ext_vehicle_fit_and_routing_test.clj`, and `test-ext/last_minute/coding_challenge_4/ext_routing_graphhopper_test.clj`, wired behind `mise exec -- bb ext:fetch-osm`, `mise exec -- bb test:routing`, and `mise exec -- bb ext:routing-demo`. GraphHopper lives in the `:ext-routing` alias in `deps.edn`, so the judged uberjar and the `1,000,000`-order SHA-256 baseline stay unchanged. Upstream free-text parsing lives in [Vietnamese address parsing](address-nlp.md), parcel-to-vehicle sizing and tour batching live in [vehicle fit and multi-stop tours](vehicle-fit.md), and day-level transit feedback lives in [promise accuracy and lane transit learning](promise-accuracy.md).

## Business requirement

The challenge brief stops at the pickup hub and at ward granularity. In `roads.json`, the example network holds `16` old-province depots and `22` undirected inter-province edges (`observed`). In `mapping.csv`, the table maps `12` old wards to `10` new wards (`observed`). Delivery to the customer's door is not simulated, parcels never route hub to hub, and orders carry only a `LocalDate` with no pickup hour or street coordinates.

Real parcel operations in Hanoi and Ho Chi Minh City hit three street-level failures that a depot graph hides. Narrow alleys (`ngõ`, `ngách`, `hẻm`) make up `32.2%` of mapped highways in central Hanoi and `53.0%` in central Ho Chi Minh City (`observed` in Geofabrik's Vietnam OpenStreetMap (OSM) extract), blocking trucks from door-to-door drops. City truck-ban windows close inner-city rings to trucks during rush hours or all day. Shortest-path travel times ignore traffic variance, so quoting raw routing durations guarantees late arrivals. Operations and commercial pricing teams pay for map curation, routing compute, and tighter promise buffers in exchange for fewer failed deliveries and fewer missed Service Level Agreements (SLAs).

## Recommendation and effort

Keep inter-province linehaul as a precomputed all-pairs table. Put last-mile street routing behind a ward-or-cell cache fed by an offline embedded engine (`embedded-graphhopper` in the Java Virtual Machine (JVM) or `embedded-valhalla` as a C++ library). Pair that router with an explicit truck-ban polygon overlay and a `snap_distance <= 50 m` guard.

Four measurements on central Hanoi OpenStreetMap data (Geofabrik `vietnam-261209.osm.pbf`, `observed`) settle that split:

- Precomputing all `136` undirected pairs from the brief's `16`-depot `roads.json` took `0.168 ms` and `5.2 KiB` RAM (`20.8M` lookups/s). A full `63`-province, `120`-edge Vietnam graph (`2,016` pairs) precomputed in `4.076 ms` and `250.2 KiB` RAM.
- Uncached street routing breaks the `60 s` budget by two orders of magnitude. On a `51,965`-node, `14,922`-way central Hanoi extract (`0.79 MB`), in-process Valhalla `3.9.3` ran at `2.75 ms/route` (`363 routes/s`) and localhost GraphHopper `11.1` ran at `2.08 ms/route` (`482 routes/s`). Uncached per-order street routing across `1,000,000` orders would take `35–46` minutes (`inferred`).
- Raw OpenStreetMap tags cannot enforce alley width or city truck bans alone. Over half of mapped alleys (`53.34%` in central Hanoi, `52.32%` in central Ho Chi Minh City) carry no `width`, `maxwidth`, `maxweight`, or vehicle access tag. City-wide `hgv:conditional` tags cover only `0.01%` of central Hanoi highways and `0.39%` of central Ho Chi Minh City highways.
- Shortest-path estimated time of arrival (ETA) promises fail almost every trip. On `10,000` seeded urban trips with realistic congestion, quoting raw shortest-path time produced `100.00%` late deliveries (`12.2 min` mean lateness). Quoting `p50` missed `49.66%` of trips, while quoting `p90` cut lateness to `9.86%` at a cost of `12.0 min` mean slack when early.

Estimated build effort if approved later is `2–3` engineering weeks (`estimate`). Plan `4` days for pinned OpenStreetMap ingestion, custom Vietnam profiles, and official ban-zone polygons. Plan `4` days to split linehaul from last-mile routing and break the `evaluate-order` cycle. Plan `3–5` days for cell caching, `snap_distance` guards, and trace metadata.

## One metric to watch

Watch **p99 last-mile route-cache miss rate** alongside **silent-snap rejection rate** (share of truck quotes where the router snaps `> 50 m` away from the requested coordinate). Keep cache misses under `1%` after warmup to stay inside the `60 s` batch budget (`inferred`). Treat any silent snap above `50 m` as a blocked or split-delivery event rather than a valid truck route.

## Day-one seam for `last_minute/`

Keep the thin `(fn [from-depot to-depot] -> DistanceKm or nil)` lookup boundary already built in `last-minute.coding-challenge-4.core.routes/make-route-resolver` and injected into `last-minute.coding-challenge-4.core.pricing/evaluate-order` (`observed` in `src/last_minute/coding_challenge_4/core/routes.clj` and `core/pricing.clj`). Day-one incremental cost is `0` extra minutes because the rebuilt codebase already isolates route lookup behind `:route-resolver` in `core.dispatch/make-stream-state` (`observed`). Skip passing `:vehicle`, street coordinates, or departure hour into `stage-route` on day one, because the brief picks the vehicle after distance in `stage-price-and-check-order-day-limit`.

## Open questions for Thomas and Grace

Commercial map APIs and paid map data are out of scope for cost and offline-determinism reasons; this extension uses free OpenStreetMap data and open-source GraphHopper only. Two-leg split policy (truck linehaul plus motorbike last mile) is tracked separately in `split-linehaul-last-mile.md`.

- Should the quote engine build street-level last-mile routing at all? National Vietnamese parcel carriers (Giao Hàng Nhanh (GHN) and Giao Hàng Tiết Kiệm (GHTK)) price from administrative ward tables and leave street routing to dispatch.
- Which arrival-time percentile fits the internal Service Level Objective (SLO): `p50` (`50.32%` on-time, unusable error budget), `p90` (`90.33%` on-time, `100` late parcels per `1,000`-order hub-day), or `p95` (`95.41%` on-time, `50` late parcels per `1,000`-order hub-day)? Should customer-facing Service Level Agreement (SLA) terms add a grace window (for example `+10 min`) with a fixed fee credit, and should day-level promises in [promise accuracy](promise-accuracy.md) share the same target percentile?
- When a truck order lands inside an active Hanoi ban window (`45/50` seeded pairs rejected at `50 m`, `observed`), should the minimal engine reject (`NO_ROUTE`) or slip pickup to the next open window?

## What production routing systems do

Production routing and dispatch systems separate three concerns that our challenge engine collapses into one shortest-path call: vehicle-aware street graphs, time-dependent access restrictions, and statistical arrival-time prediction.

National parcel carriers in Vietnam price from administrative unit tables rather than live street graphs. [GHN Create Order](https://developer.ghn.vn/en/docs/order/create) (`opened`) and [GHTK's December 2025 fee schedule](https://s.giaohangtietkiem.vn/files/templates/Bieuphi_Giaohangtietkiem.pdf) (`opened`, covering Vietnam's post-merger `34` provinces and `> 3,000` wards/communes) price by province, ward or commune, and chargeable weight. On-demand urban couriers take the opposite path and require street coordinates up front. [Ahamove Create Order API](https://developers.ahamove.com/docs/api-reference/order-apis/create-order) (`opened`) requires `lat`/`lng` per stop and a `service_id`. [Lalamove API](https://developers.lalamove.com/) (`opened`) requires stop coordinates, `serviceType`, and `scheduleAt`. For Vietnam street-level truck bans and alleys, [Vietmap Route v4](https://maps.vietmap.vn/docs/map-api/route-version/route-v4/) (`opened`) accepts `motorcycle`, `car`, `truck`, and `container` profiles with truck gross weight `capacity` and ISO-8601 departure `time`.

Three open-source engines dominate self-hosted OpenStreetMap routing, and each handles dynamic constraints differently:

- With GraphHopper, operators write JSON [custom models](https://raw.githubusercontent.com/graphhopper/graphhopper/master/docs/core/custom-models.md) (`opened`) evaluated at query time over pre-encoded edge values (`road_class`, `hgv`, `max_width`, `max_weight`, `car_access`). The weighting formula is `edge_weight = edge_distance / (speed * priority) + edge_distance * distance_influence + turn_penalty`, and GeoJSON `areas` polygons encode zone bans.
- With Valhalla, operators serve one set of hierarchical memory-mapped tiles and apply dynamic costing per request via [costing options](https://raw.githubusercontent.com/valhalla/valhalla/master/docs/docs/api/route/api-reference.md) (`opened`), including `truck` dimensions, `motorcycle` costing (marked `BETA`), and `exclude_polygons`.
- With Open Source Routing Machine (OSRM), operators compile Lua profiles (`profile.lua`) ahead of time ([OSRM README](https://raw.githubusercontent.com/Project-OSRM/osrm-backend/master/README.md), [profiles guide](https://raw.githubusercontent.com/Project-OSRM/osrm-backend/master/docs/profiles.md), `opened`). Contraction Hierarchies (CH) gives the lowest query latency on static weights, whereas Multi-Level Dijkstra (MLD) allows faster weight updates via `osrm-customize` without full re-contraction.

Large fleets also build their own map overlays and statistical ETA layers. For maps, [GrabMaps](https://engineering.grab.com/building-hyperlocal-grabmaps) (`opened`) starts from Geofabrik's Asia OpenStreetMap `.pbf` extract and layers driver probe data, street imagery, and local map-ops edits because Southeast Asian road restrictions change faster than volunteer edits. For arrival times, [Uber DeepETA](https://www.uber.com/us/en/blog/deepeta-how-uber-predicts-arrival-times/) (`opened`) uses a routing engine only for a baseline duration, then runs a millisecond neural network to predict the residual against real-world outcomes with Asymmetric Huber Loss so late-sensitive products can target upper-tail promises. [Grab's Catwalk ETA platform](https://www.grab.com/inside-grab/how-we-got-more-accurate-estimated-time-of-arrivals-in-the-app-while-pushing-down-tech-costs/) (`opened`) consolidated regional traffic and weather ETA models down to `16` unified models, cutting compute cost by `95%` while raising accuracy by `5%`.

Official municipal truck-ban decisions set the legal boundaries in both major cities. In Hanoi, People's Committee (UBND) [Decision 01/2026/QĐ-UBND](https://datafiles.hanoi.gov.vn/gov-hni/6249/VanBanCongBao/2026/4/7/QDPQ-01-2026_signed.pdf) (`opened`, signed `2026-01-04`, effective `2026-01-15`) replaced Decisions `06/2013/QĐ-UBND` and `24/2020/QĐ-UBND` (Article 9). Inside the ring boundary in Article 4 (Phạm Văn Đồng, Ring Road `3.5`, Ring Road `3`, Nguyễn Văn Linh, Đông Trù), general trucks under `2 tonnes` gross weight may run only outside peak hours (`06:00–09:00` and `16:00–19:30` daily, Articles 2 and 5.2a). Trucks of `2 tonnes` or more may run only at night (`21:00–06:00`, Article 5.2b) without written police or construction-department approval. In Ho Chi Minh City, [Decision 23/2018/QĐ-UBND](https://congbao.hochiminhcity.gov.vn/cong-bao/van-ban/quyet-dinh/so/23-2018-qd-ubnd/ngay/19-07-2018/43178) (`opened`, issued `2018-07-19`, effective `2018-08-01`) and [Decision 23/2019/QĐ-UBND](https://congbao.hochiminhcity.gov.vn/cong-bao/van-ban/quyet-dinh/so/23-2019-qd-ubnd/ngay/16-09-2019/43687) (`opened`, issued `2019-09-16`, effective `2019-09-26`, currently in force) govern inner-city trucks via the official Ho Chi Minh City Gazette. Light trucks (`<= 2,500 kg` payload, excluding pickups and cargo vans `< 950 kg` under the 2019 amendment) are banned `06:00–09:00` and `16:00–20:00` daily. Heavy trucks (`> 2,500 kg` payload) are banned `06:00–22:00` daily inside the inner ring, while the boundary ring roads stay open `24/7`.

## Two-tier routing architecture

**Linehaul versus cached last-mile routing (component level, one quote service):**

```mermaid
flowchart LR
  order["order: address, coords, hour, weight"] -->|"from_depot, to_depot"| linehaul["in-memory depot table (roads.json)"]
  order -->|"weight + dims"| vfit["vehicle-fit gate (vehicle-fit.md)"]
  vfit -->|"vehicle + time bucket"| cache{"last-mile cell cache"}
  cache -->|"hit: dist + base ETA"| eta["percentile ETA adjuster (p50 or p90)"]
  cache -->|"miss"| street["embedded OSM router + ban polygon"]
  street -->|"snap <= 50 m"| cache
  street -->|"snap > 50 m or blocked"| fallback["reject, slip window, or split"]
  linehaul -->|"linehaul_km"| eta
```

Not shown: upstream address parsing ([address-nlp.md](address-nlp.md)), multi-stop hub-day tour batching ([vehicle-fit.md](vehicle-fit.md)), offline OpenStreetMap `.osm.pbf` snapshot builds, and nightly transit-board learning ([promise-accuracy.md](promise-accuracy.md)).

<details>
<summary>Measured prototype results (Experiments 1, 2, 4, 5, 7), property tests, and codebase seams</summary>

All prototypes ran in `$TMPDIR` against Geofabrik's `vietnam-261209.osm.pbf` (`335 MB`), `data/roads.json`, GraphHopper `11.1` (OpenJDK 17), and Valhalla `3.9.3` (`pyvalhalla` in-process C++ `Actor`). Scripts remain in `$TMPDIR` and can be copied into `dev/spikes/` if approved later.

### Experiment 1: OpenStreetMap Vietnam tag coverage

We scanned two central urban bounding boxes directly from `vietnam-261209.osm.pbf` (`observed`): central Hanoi (`21.000–21.045, 105.815–105.865`, `14,922` highway ways) and central Ho Chi Minh City (`10.755–10.805, 106.670–106.715`, `12,730` highway ways). Alleys are ways tagged `service=alley`, `highway=living_street`, or named with `ngõ`, `ngách`, `hẻm`, or `kiệt`.

| Metric | Central Hanoi | Central Ho Chi Minh City |
| --- | ---: | ---: |
| Total mapped highway ways | `14,922` | `12,730` |
| Alley ways (% of highways) | `4,809` (`32.2%`) | `6,747` (`53.0%`) |
| Alleys with `width` or `maxwidth` | `279` (`5.80%`) | `31` (`0.46%`) |
| Alleys with any vehicle access tag | `2,197` (`45.69%`) | `3,195` (`47.35%`) |
| Alleys with `motorcar` / `motorcycle` / `hgv` | `26.91%` / `22.23%` / `6.95%` | `29.64%` / `20.33%` / `0.43%` |
| Alleys with `maxweight` | `3` (`0.06%`) | `17` (`0.25%`) |
| Alleys with NO width, access, or weight tag | `2,565` (`53.34%`) | `3,530` (`52.32%`) |
| All highways with `hgv:conditional` | `1` (`0.01%`) | `50` (`0.39%`) |

Explicit `motorcar=no` or `hgv=no` tags cover roughly `46–47%` of mapped alleys, and `service=alley` gives a conservative class rule for excluding trucks. Still, over `52%` of alleys carry no width or access tag at all. A router reading raw OSM alone cannot tell a `4 m` van-passable `hẻm` from a `1.2 m` motorbike-only `ngách`. Conditional tags in Hanoi mostly map weekend pedestrian streets around Hoàn Kiếm Lake (`Phố Mã Mây`, `Phố Tràng Tiền`, `Fr-Su 18:00-23:59`) rather than city-wide truck bans.

### Experiment 2: Linehaul precompute vs embedded street routing

| Tier and implementation | Graph size | Build time | Storage / RAM | Throughput (observed) | Projected `1,000,000` calls |
| --- | --- | ---: | ---: | ---: | ---: |
| Brief `roads.json` all-pairs table (Python) | `16` depots, `22` edges (`136` pairs) | `0.168 ms` | `5.2 KiB` RAM (`7.4 KiB` peak) | `20,815,283/s` (`48.0 ms` / 1M) | `0.048 s` (`observed`) |
| Full `63`-province all-pairs table (Python) | `63` depots, `120` edges (`2,016` pairs) | `4.076 ms` | `250.2 KiB` RAM | `~20M/s` (`inferred`) | `~0.05 s` (`inferred`) |
| Valhalla `3.9.3` in-process C++ `Actor` | Central Hanoi (`51,965` nodes, `14,922` ways) | `0.92 s` | `5.33 MB` tiles | `363 routes/s` (`2.75 ms/route`) | `2,755 s` uncached (`inferred`) |
| GraphHopper `11.1` localhost HTTP | Central Hanoi (`51,965` nodes, `14,922` ways) | `1.03 s` | `5.05 MB` graph cache | `482 routes/s` (`2.08 ms/route`) | `2,077 s` uncached (`inferred`) |

The speed gap is four to five orders of magnitude. Inter-province linehaul belongs in RAM at startup. Last-mile street routing survives `1,000,000`-order scale only behind a `(origin-cell, dest-cell, vehicle, time-bucket)` cache or outside the live quote loop.

### Experiment 4: Time-dependent truck bans and the silent-snap hazard

We applied a central Hanoi ban polygon (Hoàn Kiếm and inner Ba Đình/Đống Đa core, modelling Decision `01/2026/QĐ-UBND`) across `50` seeded origin-destination pairs (`30` main-to-main, `20` main-to-alley) on both engines (`observed`):

- Under Valhalla `exclude_polygons`, `30/50` (`60%`) pairs were blocked outright, `12/50` (`24%`) detoured `> 50 m`, and `8/50` (`16%`) stayed unchanged.
- Under GraphHopper `vn_truck_ban` without a snap guard, `0/50` pairs reported blocked and `37/50` detoured (`+3,575 m` mean). Setting `priority: 0` inside `areas` caused the engine to snap inner-city endpoints up to `1,133 m` outside the ban zone and return `200 OK` for a route ending at the ring road.
- Adding a `snap_distance <= 50 m` guard to GraphHopper `vn_truck_ban` flipped the result to `33/50` (`66%`) blocked, `9/50` (`18%`) valid detours around the core (mean detour `+3,440 m`), and `8/50` (`16%`) unchanged, closely matching Valhalla.

Mapped onto Hanoi Decision `01/2026/QĐ-UBND` departure hours (`observed` from the `50`-pair impact):

| Departure hour | `< 2 tonnes` truck (`06:00–09:00`, `16:00–19:30` ban) | `>= 2 tonnes` truck (`06:00–21:00` ban) |
| --- | --- | --- |
| `05:00` or `22:00` | `0` blocked, `0` detoured | `0` blocked, `0` detoured |
| `11:00` (midday) | `0` blocked, `0` detoured | `33/50` blocked, `9/50` detoured (`+3.4 km` mean) |
| `07:30` or `17:30` (peak) | `33/50` blocked, `9/50` detoured (`+3.4 km` mean) | `33/50` blocked, `9/50` detoured (`+3.4 km` mean) |

### Experiment 5: Engine agreement (GraphHopper `11.1` vs Valhalla `3.9.3`)

We routed the same `50` Hanoi pairs on GraphHopper `car` and Valhalla `auto` with a `10%` distance-agreement threshold (`observed`). Without `turn_costs` enabled in GraphHopper, only `25/50` (`50%`) agreed within `10%` (`GH/Valhalla` median ratio `0.926`, min `0.574`) because turn restrictions were ignored on one side. Enabling `turn_costs: { vehicle_types: [motorcar, motor_vehicle] }` raised agreement to `31/50` (`62%`) against Valhalla `auto` (fastest) and `46/50` (`92%`) against Valhalla `auto` (shortest).

Every remaining disagreement `> 10%` against Valhalla fastest (`19/50`) falls into three verified causes:

1. Arterial routing bias accounted for `14/19` disagreements. Valhalla's default `auto` profile penalizes turns heavily and stays on wider arterials, whereas GraphHopper `car.json` (`distance_influence: 15`) takes shorter residential cut-throughs (for example, pair `#22`: GraphHopper `2,536 m`, Valhalla shortest `2,536 m`, Valhalla fastest `2,855 m`).
2. Service-road shortcuts accounted for `3/19` disagreements, where GraphHopper `car.json` traversed `highway=service` ways that Valhalla penalized.
3. Narrow-alley snapping accounted for `2/19` disagreements, where endpoints inside alleys snapped to different nearby entry streets across the two engines.

### Experiment 7: Arrival-time honesty (shortest-path vs percentile promises)

We ran `10,000` held-out seeded urban trips (free-flow time `8–35 min` multiplied by right-skewed congestion, `25%` rush-hour spikes, and `10%` rain/alley delays, calibrated on `10,000` separate training trips; `observed`):

| Promise policy | Multiplier | Late delivery rate | Mean slack (when early) | Mean late (when late) | p90 late (when late) |
| --- | ---: | ---: | ---: | ---: | ---: |
| `shortest-path` | `1.00x` | `100.00%` | `0.0 min` | `12.2 min` | `24.7 min` |
| `mean-multiplier` | `1.57x` | `40.88%` | `5.1 min` | `7.3 min` | `16.3 min` |
| `p50` (median) | `1.47x` | `49.66%` | `3.7 min` | `7.9 min` | `17.5 min` |
| `p80` | `1.86x` | `19.84%` | `9.3 min` | `5.5 min` | `13.5 min` |
| `p90` | `2.04x` | `9.86%` | `12.0 min` | `5.5 min` | `12.6 min` |
| `p95` | `2.21x` | `5.09%` | `15.0 min` | `5.3 min` | `11.8 min` |

### Property tests

Three properties ran on the central Hanoi OpenStreetMap network (`observed`):

1. No forbidden road class for vehicle: `50/50` GraphHopper `vn_truck` routes contained zero `service` or `living_street` segments (`PASS`).
2. Route cost never beats the reference graph lower bound: compared against an independent Dijkstra graph built directly from `hanoi_center.osm.pbf`, `29/30` main-to-main `vn_motorbike` routes stayed within `35 m` of the lower bound. The single `39 m` gap (`4,553 m` vs `4,592 m`, `0.85%`) came from snapping to an adjacent parallel lane (`PASS` within `1%` snap tolerance).
3. Determinism: `20/20` pairs returned identical distance and duration across repeated calls on both GraphHopper and Valhalla (`PASS`).

### Seams in `last_minute/src/` and non-functional qualities

The linehaul seam in `core.routes/make-route-resolver` (`src/last_minute/coding_challenge_4/core/routes.clj`) memoizes undirected depot pairs in a `ConcurrentHashMap` and is injected into `core.pricing/evaluate-order` (`observed`). Swapping `roads.json` for a `63`-province table touches only `shell.data/load-rules`.

The harder seam is the vehicle-distance dependency cycle. In `core.pricing/evaluation-stages`, `stage-route` runs before `stage-price-and-check-order-day-limit`, where `vehicle` is picked from `distance_km <= motorbike_max_km` (`observed`). Street-level routing breaks that order because the router needs the vehicle profile and departure hour before computing distance (see [vehicle fit](vehicle-fit.md)).

Pinning `.osm.pbf` snapshots and ban-zone GeoJSON files in the data folder keeps quoting offline, deterministic, and immune to vendor outages while keeping customer street addresses inside the trust boundary. Every `--trace` entry must record the map snapshot digest, profile name, snap distance, and time bucket so operations can reproduce any quoted detour.

### Implemented minimal `ext.routing-*` demo and seed-data extension

Last-mile routing is treated here as a minimal viable demo whose purpose is to show how to extend the challenge's ward-level seed dataset (`mapping.csv` and `roads.json`) while keeping the work inside an 8-hour box. All extension data lives in committed files under `data/ext/` (validated once at startup with Malli via `ext.data/load-ext-data`, with zero hardcoded city names in Clojure source): `wards.csv` (`12` central Hà Nội wards and `12` central Hồ Chí Minh City wards), `truck-ban-areas.geojson` (one dated polygon feature per city and municipal decision, queried via `core.temporal/board-on-or-before`), `vehicle-fit-boards.json`, `promise-policy.json`, and `capacity-hold-policy.json`. Pinned free Geofabrik OpenStreetMap extracts (`vietnam-261209.osm.pbf`, `hanoi-center.osm.pbf`, and `hcmc-center.osm.pbf`) stay gitignored in `.map-cache/` and are SHA-256 verified by `mise exec -- bb ext:fetch-osm`.

The challenge brief stops at ward granularity; upstream free-text normalisation now lives in `ext.address-nlp` and `ext.address-nlp-python` ([address-nlp.md](address-nlp.md)). Every ward lookup in `ext.routing-address` returns explicit limitations (`:no-house-number-or-street-side`, `:no-alley-width-or-ngo-entry`, `:no-exact-ban-boundary-side`). The `50 m` silent-snap guard already paid for itself in both cities during test-driven development: initial centroids for Hoàn Kiếm in Hà Nội and Bến Thành and Phạm Ngũ Lão in Hồ Chí Minh City landed in a lake, market plaza, and park `> 50 m` from a truck-accessible road (`observed`).

**Dual-city comparison (`mise exec -- bb ext:routing-demo` on `.map-cache/hanoi-center.osm.pbf` and `.map-cache/hcmc-center.osm.pbf`, `observed`):**

| Metric | Central Hà Nội (`01/2026/QĐ-UBND`) | Central Hồ Chí Minh City (`23/2019/QĐ-UBND`) |
| --- | ---: | ---: |
| Mapped OSM highway ways / alley share | `14,922` ways / `32.2%` alleys | `12,730` ways / `53.0%` alleys |
| Alleys with `width` or `maxwidth` tag | `5.80%` | `0.46%` |
| Light-truck ban windows (inner ring) | `06:00–09:00`, `16:00–19:30` | `06:00–09:00`, `16:00–20:00` |
| Heavy-truck ban window (inner ring) | `06:00–21:00` (`>= 2,000 kg`) | `06:00–22:00` (`> 2,500 kg`) |
| Peak truck-ban impact (`50` pairs, `50 m` snap guard) | `42/50` (`84.0%`) blocked/snap-rejected | `47/50` (`94.0%`) blocked/snap-rejected |
| Ward-keyed cache (`5,000` orders, `12` wards) | `92.16%` hit (`425.7 ms`, `p99 2,279.8 µs`) | `92.16%` hit (`419.5 ms`, `p99 2,719.2 µs`) |
| Naive `2.04x` late rate (`10,000` held-out trips) | `57.61%` (`56/1k` SLA breaches) | `60.56%` (`57/1k` SLA breaches) |
| Calibrated `p90` (`1.45x + 11.2 min`) late rate | `9.72%` (`90.28%` SLI, `1/1k` SLA breaches) | `9.66%` (`90.34%` SLI, `1/1k` SLA breaches) |

Hồ Chí Minh City has a `+20.8` percentage-point higher alley share (`53.0%` vs `32.2%`), an extra `30` minutes on the evening light-truck ban, and a higher peak ban-zone block rate (`94.0%` vs `84.0%`, because `7/12` central wards sit inside the inner ban ring vs `5/12` in Hà Nội). Cache hit rates match at `92.16%` because both datasets have `12` wards and the same key cardinality, and calibrated `p90` (`1.45x + 11.2 min`) holds both cities inside the `90%` SLO target with `1` SLA breach per `1,000` orders (`observed`).

**Demo proxy and boundary limitations (`ext.vehicle-fit`):** `ext.vehicle-fit/truck-class-for-weight` classifies `:light` vs `:heavy` from parcel `:chargeable-weight-g` as a demonstration proxy, not from legal truck gross-weight or payload metadata, so this gate does not enforce legal vehicle-class compliance. In addition, the threshold comparison uses inclusive `>=` against `2500000 g` for Hồ Chí Minh City (`data/ext/vehicle-fit-boards.json`), so exactly `2,500 kg` receives the `:heavy` restriction rather than the legal `> 2,500 kg` boundary (inferred from source; Hà Nội's `>= 2,000 kg` boundary is inclusive as documented).

Runnable spike measurements in [dev/spikes/routing-inprocess-and-cache/bench_routing.clj](../../dev/spikes/routing-inprocess-and-cache/bench_routing.clj) on the central Hanoi extract (`51,965` nodes, `14,922` ways, 18-core host at load average `1.22`, `observed`):

- **In-process GraphHopper `11.1` vs localhost HTTP**: opening and loading the three turn-cost profiles (`vn_motorbike`, `vn_truck`, `vn_truck_ban`) took `618.6 ms`. Across `7` warmed runs of `500` uncached `vn_motorbike` routes (`480` ok and `20` snap-rejected per pass, `1,348.8 km` routed), median runtime was `126.26 ms` (`0.253 ms/route`, `3,960 routes/s`, range `123.80–134.73 ms`). Single-core graph search and `road_class` path-detail extraction bound that rate. Removing localhost HTTP and JSON serialization cut per-route latency by `8.2x` relative to Experiment 2 (`2.08 ms/route`). Even at that speed, `1,000,000` uncached calls would still take `~253 s` (`inferred`), so caching remains mandatory.
- **Cache key design on `1,000` cold seeded Hanoi hub-day orders** (`30` shops to `250` customer spots across `12` wards):

| Cache key mode | Hit rate | Entries | Total time | p50 latency | p99 latency | Distance error vs `:exact` (p50 / p95) |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `:exact` | `4.1%` | `959` | `451.8 ms` | `321.0 µs` | `2,766.2 µs` | `0 m` / `0 m` |
| `:cell-100m` | `6.0%` | `940` | `461.6 ms` | `318.8 µs` | `3,088.2 µs` | `0 m` / `0 m` |
| `:cell-250m` | `23.4%` | `766` | `373.5 ms` | `245.0 µs` | `2,733.3 µs` | `0 m` / `335 m` |
| `:ward` | `72.0%` | `280` | `200.9 ms` | `0.6 µs` | `2,668.0 µs` | `222 m` / `970 m` |

- On `5,000` ward-keyed hub-day orders in `bb ext:routing-demo`, cache hit rate reached `92.16%` (`4,608/5,000`, `392` entries) in `550.0 ms` total (`0.3 µs` p50, `2,757.8 µs` p99 on remaining misses, `observed`).
- **Silent-snap threshold sweep (`50` seeded Hanoi pairs)**: at `25 m`, `vn_motorbike` falsely rejected `17/50` (`34%`) of block-interior points. At `50 m`, `vn_motorbike` kept `48/50` (`96%`) while `vn_truck_ban` rejected `45/50` (`90%`). At `100 m`, `vn_truck_ban` dropped to `37/50`, letting `8` banned drops snap `50–100 m` onto boundary streets. Keep `50 m` as the default threshold.

### Last-mile SLI, SLO, SLA, and regime sensitivity (`ext.routing-promise`)

The promise percentile refines non-functional requirements into explicit reliability targets beside the brief's `promised_date` (never replacing it):

- **Service Level Indicator (SLI)**: share of delivered last-mile parcels whose actual arrival time is `<= promised_eta_min` (`delivered_on_time / total_delivered`).
- **Internal SLO and error budget**: the daily on-time target operations manages against. On a `1,000`-parcel hub-day, a `90%` SLO (`p90`) gives an error budget of `100` late parcels/day, and a `95%` SLO (`p95`) gives `50` late parcels/day. Exceeding the budget triggers operational action (re-calibrating buffers or flagging ban-window delays).
- **Customer-facing SLA**: a looser commercial promise with explicit breach compensation. We use an SLA at `promised_eta + 10 min` grace with a `15,000 VND` shipping-fee credit per breach, beside the `p90` internal SLO; Thomas confirmed both on 2026-12-11.

We evaluated `10,000` held-out synthetic Hanoi trips (`seed=42`) grounded in real GraphHopper central Hanoi base route durations (`ext.routing-demo`), calibrated on `10,000` separate training trips (`seed=101`). Explicit regime assumptions in `ext.routing-promise`: `normal` (`50%` of hub-day, log-normal median `1.28x`, sigma `0.18`, `+2.0 min` curb handover), `rush-hour` (`25%`, `1.78x`, sigma `0.26`, `+3.5 min`), `rain` (`15%`, `1.58x`, sigma `0.28`, `+5.0 min`), and `ban-window` (`10%`, `1.65x`, sigma `0.22`, `+11.5 min` detour/delay).

**SLO candidates on `10,000` held-out mixed hub-day trips (`observed`):**

| Promise policy | Mean promise | SLI (on-time) | Late rate | Early slack | p90 lateness | Error budget / `1k` | Projected late / `1k` | SLA (`+10 m`) breaches / `1k` | Illustrative SLA credit / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Naive `2.04x` (no fixed stop term) | `9.6 min` | `40.91%` | `59.09%` | `2.2 min` | `9.9 min` | `100` | `591` | `58` | `870,000 VND` |
| Calibrated `p50` (`1.45x + 3.0 m`) | `9.8 min` | `50.32%` | `49.68%` | `1.8 min` | `9.6 min` | `500` | `497` | `38` | `570,000 VND` |
| Calibrated `p90` (`1.45x + 11.2 m`) | `18.0 min` | `90.33%` | `9.67%` | `8.0 min` | `4.5 min` | `100` | `97` | `1` | `15,000 VND` |
| Calibrated `p95` (`1.45x + 12.7 m`) | `19.5 min` | `95.41%` | `4.59%` | `9.1 min` | `4.5 min` | `50` | `46` | `0` | `0 VND` |

**Regime sensitivity under the calibrated `p90` promise (`1.45x + 11.2 min`, `10,000` trips per regime, `observed`):**

| Operating regime | SLI (on-time) | Late rate | Burn of `100/1k` budget | p90 lateness | SLA (`+10 m`) breaches / `1k` | Illustrative credit / day |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `normal` | `100.00%` | `0.00%` | `0.0x` | `0.0 min` | `0` | `0 VND` |
| `rush-hour` | `96.28%` | `3.72%` | `0.4x` | `5.6 min` | `0` | `0 VND` |
| `rain` | `96.24%` | `3.76%` | `0.4x` | `5.3 min` | `0` | `0 VND` |
| `ban-window` | `20.08%` | `79.92%` | `8.0x` | `4.4 min` | `3` | `45,000 VND` |
| `mixed-hub-day` | `90.33%` | `9.67%` | `1.0x` | `4.5 min` | `1` | `15,000 VND` |

Two operational lessons stand out (`observed`). First, a purely multiplicative factor (`2.04x`) fails on short central Hanoi legs (`40.91%` SLI) because fixed curb and handover time dominates short rides; adding a calibrated additive buffer (`1.45x + 11.2 min`) restores `90.33%` SLI and cuts illustrative SLA credit exposure by `97.4%` versus `p50`. Second, a single mixed-day `p90` buffer absorbs rush-hour and rain (`0.4x` budget burn), whereas a truck-ban detour burns `8.0x` of the daily error budget.

**Recommendation and connection to [promise-accuracy.md](promise-accuracy.md):** start with `p90` (`>= 90%` SLI, `100` late parcels per `1,000`-order hub-day) as the internal SLO, separate the customer-facing SLA behind an explicit grace window, and add a regime-specific buffer for active truck-ban windows rather than padding normal hours. Both minute-level last-mile promises and day-level linehaul promises in [promise-accuracy.md](promise-accuracy.md) rely on a `p90` calibrated target paired with explicit overrides when step-change shocks (storms or truck bans) arrive.

### How the routing and promise numbers were tuned

Every tuned threshold in this extension balances a primary business metric against explicit guardrail metrics, following the experimental framework in David Sweet, *Experimentation for Engineers: From A/B testing to Bayesian optimization* (Manning, 2023; book claims below are `NotebookLM-reported, chapter not verified`). Rather than collapsing trade-offs into one opaque weighted score, Sweet recommends *satisficing*: optimize one business metric while requiring each guardrail metric to clear its own threshold (*Chapter 7: Managing business metrics*).

| Tuned parameter | What it controls | Primary metric vs guardrail metrics | Values varied and dataset | Chosen value and why |
| --- | --- | --- | --- | --- |
| Silent-snap threshold (`50 m`) | Max distance GraphHopper may move an endpoint onto a road | Primary: valid route coverage on `vn_motorbike`. Guardrail: truck ban-zone escape rate on `vn_truck_ban`. | `25 m`, `50 m`, `100 m` on `50` seeded central Hà Nội pairs (`observed`). | `50 m`. At `25 m`, motorbike routes falsely failed `34%` of block-interior points; at `100 m`, `8` banned truck drops snapped onto boundary streets. |
| Route cache key (`:ward`) | Granularity of cached street routes | Primary: hub-day lookup latency (`p50` / `p99`). Guardrail: `p95` distance error vs exact coordinates. | `:exact`, `:cell-100m`, `:cell-250m`, `:ward` on `1,000` cold Hà Nội orders (`observed`). | `:ward` for ward-level brief inputs (`92.16%` hit on `5,000` orders), switching to `:cell-250m` once street coordinates arrive. |
| Promise model (`slope` + `buffer-min`) | Checkout ETA length vs on-time reliability | Primary: minimize mean promise length and early slack. Guardrails (*satisficing*): `SLI >= 90%` and `SLA (+10 min) breaches <= 1/1k`. | One-factor-at-a-time (`1.45x` fixed) vs 2D joint `(slope, buffer)` grid (`1.00x–2.20x`) on `20,000` training trips (`5` seeds), tested on `100,000` held-out trips (`10` seeds) per city (`observed`). | Recommend joint `2.05x + 8.1 min` (HCMC) and `2.20x + 7.0 min` (Hà Nội) over `1.45x + 11.2 min`; shorter promises and fewer SLA breaches with non-overlapping `95%` confidence intervals. |
| Regime priors (`normal`, `rush-hour`, `rain`, `ban-window`) | Synthetic delay multipliers and additive stop times | Primary: stress-test SLO budget burn under traffic and ban shocks. | Four synthetic regimes (`50%` / `25%` / `15%` / `10%` hub-day mix) in `data/ext/promise-policy.json`. | Synthetic offline priors only; must be replaced by real delivery timestamps before production use. |

**One-factor-at-a-time (OFAT) vs 2D joint tuning with `95%` confidence intervals:** our first promise calibration froze `slope = 1.45` and tuned only `buffer-min` (`11.2 min`) on one seed. Sweet notes that varying one factor at a time generally misses the joint optimum when parameters interact (*Chapter 4: Response surface methodology: Optimizing continuous parameters*; *Appendix B: One factor at a time*). We tested this directly in [dev/spikes/routing-promise-joint-tuning/tune_promise.clj](../../dev/spikes/routing-promise-joint-tuning/tune_promise.clj) by searching `(slope, buffer-min)` jointly over `5` training seeds (`20,000` trips) under the `SLI >= 90%` and `SLA breaches <= 1/1k` guardrails, then evaluating both models across `10` independent held-out seeds (`100,000` trips per city, reporting `mean ± 2*SE` `95%` confidence intervals per *Chapters 2 and 4*, `observed`):

| City and tuning method | Model (`slope + buffer`) | Held-out mean promise (`95% CI`) | Early slack (`95% CI`) | Held-out SLI (`95% CI`) | SLA (`+10 m`) breaches / `1k` (`95% CI`) |
| --- | --- | ---: | ---: | ---: | ---: |
| Hà Nội OFAT baseline | `1.45x + 11.2 min` | `18.26 ± 0.03 min` | `8.03 ± 0.03 min` | `90.42 ± 0.17%` | `0.90 ± 0.20` |
| Hà Nội joint 2D optimum | `2.20x + 7.0 min` | `17.74 ± 0.03 min` | `7.48 ± 0.04 min` | `90.51 ± 0.17%` | `0.40 ± 0.33` |
| HCMC OFAT baseline | `1.45x + 11.2 min` | `17.84 ± 0.03 min` | `8.03 ± 0.03 min` | `90.55 ± 0.16%` | `1.00 ± 0.00` |
| HCMC joint 2D optimum | `2.05x + 8.1 min` | `17.49 ± 0.04 min` | `7.68 ± 0.03 min` | `90.71 ± 0.15%` | `0.10 ± 0.20` |

Varying `slope` and `buffer-min` together beats the fixed-slope baseline on every metric in both cities (`observed`). Traffic variance scales with route length, so freezing `slope = 1.45` under-scaled longer legs and forced an extra `3–4 min` of flat buffer onto every short leg. Shifting weight from the flat buffer into the slope cut mean checkout promises by `0.52 min` in Hà Nội and `0.35 min` in HCMC (non-overlapping `95%` confidence intervals) while cutting SLA breaches by `56–90%` at the same `> 90%` SLI. If promise tuning later grows past two continuous parameters (adding weather, time-of-day, and vehicle terms), replace the 2D grid with Bayesian optimization (*Chapter 6: Bayesian optimization: Automating experimental optimization*); if dispatch later adapts promises per order context online, use contextual bandits (*Chapter 5: Contextual bandits: Making targeted decisions*).

**Where offline simulation cannot stand in for a live experiment:** offline simulation is fast, repeatable, and produces narrow error bars, which makes it a strong filter for bad parameter choices (*Chapter 1: Optimizing systems by experiment*). Still, offline replay suffers from missing counterfactuals (the online-offline gap): synthetic trips cannot show whether a `0.5 min` longer checkout ETA reduces buyer conversion, nor how riders and dispatchers change behavior when truck-ban rules reject orders. So treat these numbers as offline candidates to validate in a live A/B test or holdout (*Chapter 8: Practical considerations*) before committing to customer-facing SLA terms.

</details>
