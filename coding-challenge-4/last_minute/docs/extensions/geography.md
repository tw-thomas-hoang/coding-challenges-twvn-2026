# Extension proposal: Real geography and vehicle-aware routing

> **Not part of the submission.** Proposal for later (part of [the extensions guide](README.md)). Nothing here enters `src/`, `test/`, or `run.sh`, and the judged `1,000,000`-order SHA-256 baseline stays untouched. Upstream free-text parsing lives in [Vietnamese address parsing](address-nlp.md), parcel-to-vehicle sizing and tour batching live in [vehicle fit and multi-stop tours](vehicle-fit.md), and day-level transit feedback lives in [promise accuracy and lane transit learning](promise-accuracy.md).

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

- Should the quote engine build street-level last-mile routing at all? National Vietnamese parcel carriers (Giao Hàng Nhanh (GHN) and Giao Hàng Tiết Kiệm (GHTK)) price from administrative ward tables and leave street routing to dispatch.
- Should production pay for a commercial Vietnam map API (such as Vietmap Route v4) with managed alley and ban rules? The alternative is offline OpenStreetMap plus an internal ban-polygon overlay and human review for the `52–53%` untagged alleys (`observed`).
- Which arrival-time percentile fits the customer promise: `p50` (`49.66%` late, `3.7 min` slack) or `p90` (`9.86%` late, `12.0 min` slack, `observed` on synthetic trips)? Should day-level promises in [promise accuracy](promise-accuracy.md) use the same target?
- When a truck order lands inside an active ban zone (`33/50` Hanoi sample pairs blocked in our prototype, `observed`), should the engine reject (`NO_ROUTE`), slip pickup to the next open window, or split the trip into truck linehaul plus motorbike last mile (see [vehicle fit](vehicle-fit.md))?

## What production routing systems do

Production routing and dispatch systems separate three concerns that our challenge engine collapses into one shortest-path call: vehicle-aware street graphs, time-dependent access restrictions, and statistical arrival-time prediction.

National parcel carriers in Vietnam price from administrative unit tables rather than live street graphs. [GHN Create Order](https://developer.ghn.vn/en/docs/order/create) (`opened`) and [GHTK's December 2025 fee schedule](https://s.giaohangtietkiem.vn/files/templates/Bieuphi_Giaohangtietkiem.pdf) (`opened`, covering Vietnam's post-merger `34` provinces and `> 3,000` wards/communes) price by province, ward or commune, and chargeable weight. On-demand urban couriers take the opposite path and require street coordinates up front. [Ahamove Create Order API](https://developers.ahamove.com/docs/api-reference/order-apis/create-order) (`opened`) requires `lat`/`lng` per stop and a `service_id`. [Lalamove API](https://developers.lalamove.com/) (`opened`) requires stop coordinates, `serviceType`, and `scheduleAt`. For Vietnam street-level truck bans and alleys, [Vietmap Route v4](https://maps.vietmap.vn/docs/map-api/route-version/route-v4/) (`opened`) accepts `motorcycle`, `car`, `truck`, and `container` profiles with truck gross weight `capacity` and ISO-8601 departure `time`.

Three open-source engines dominate self-hosted OpenStreetMap routing, and each handles dynamic constraints differently:

- With GraphHopper, operators write JSON [custom models](https://raw.githubusercontent.com/graphhopper/graphhopper/master/docs/core/custom-models.md) (`opened`) evaluated at query time over pre-encoded edge values (`road_class`, `hgv`, `max_width`, `max_weight`, `car_access`). The weighting formula is `edge_weight = edge_distance / (speed * priority) + edge_distance * distance_influence + turn_penalty`, and GeoJSON `areas` polygons encode zone bans.
- With Valhalla, operators serve one set of hierarchical memory-mapped tiles and apply dynamic costing per request via [costing options](https://raw.githubusercontent.com/valhalla/valhalla/master/docs/docs/api/route/api-reference.md) (`opened`), including `truck` dimensions, `motorcycle` costing (marked `BETA`), and `exclude_polygons`.
- With Open Source Routing Machine (OSRM), operators compile Lua profiles (`profile.lua`) ahead of time ([OSRM README](https://raw.githubusercontent.com/Project-OSRM/osrm-backend/master/README.md), [profiles guide](https://raw.githubusercontent.com/Project-OSRM/osrm-backend/master/docs/profiles.md), `opened`). Contraction Hierarchies (CH) gives the lowest query latency on static weights, whereas Multi-Level Dijkstra (MLD) allows faster weight updates via `osrm-customize` without full re-contraction.

Large fleets also build their own map overlays and statistical ETA layers. For maps, [GrabMaps](https://engineering.grab.com/building-hyperlocal-grabmaps) (`opened`) starts from Geofabrik's Asia OpenStreetMap `.pbf` extract and layers driver probe data, street imagery, and local map-ops edits because Southeast Asian road restrictions change faster than volunteer edits. For arrival times, [Uber DeepETA](https://www.uber.com/us/en/blog/deepeta-how-uber-predicts-arrival-times/) (`opened`) uses a routing engine only for a baseline duration, then runs a millisecond neural network to predict the residual against real-world outcomes with Asymmetric Huber Loss so late-sensitive products can target upper-tail promises. [Grab's Catwalk ETA platform](https://www.grab.com/inside-grab/how-we-got-more-accurate-estimated-time-of-arrivals-in-the-app-while-pushing-down-tech-costs/) (`opened`) consolidated regional traffic and weather ETA models down to `16` unified models, cutting compute cost by `95%` while raising accuracy by `5%`.

Official municipal truck-ban decisions set the legal boundaries in both major cities. In Hanoi, People's Committee (UBND) [Decision 01/2026/QĐ-UBND](https://datafiles.hanoi.gov.vn/gov-hni/6249/VanBanCongBao/2026/4/7/QDPQ-01-2026_signed.pdf) (`opened`, signed `2026-01-04`, effective `2026-01-15`) replaced Decisions `06/2013/QĐ-UBND` and `24/2020/QĐ-UBND` (Article 9). Inside the ring boundary in Article 4 (Phạm Văn Đồng, Ring Road `3.5`, Ring Road `3`, Nguyễn Văn Linh, Đông Trù), general trucks under `2 tonnes` gross weight may run only outside peak hours (`06:00–09:00` and `16:00–19:30` daily, Articles 2 and 5.2a). Trucks of `2 tonnes` or more may run only at night (`21:00–06:00`, Article 5.2b) without written police or construction-department approval. In Ho Chi Minh City, [Decision 23/2018/QĐ-UBND](https://congbao.hochiminhcity.gov.vn/cong-bao/van-ban/quyet-dinh/so/23-2018-qd-ubnd/ngay/19-07-2018/43178) and [Decision 23/2019/QĐ-UBND](https://congbao.hochiminhcity.gov.vn/cong-bao/van-ban/quyet-dinh/so/23-2019-qd-ubnd/ngay/16-09-2019/43687) (`opened` via the official Ho Chi Minh City Gazette) govern inner-city trucks. Light trucks (`<= 2,500 kg` payload, excluding pickups and cargo vans `< 950 kg` under the 2019 amendment, `reported`) are banned `06:00–09:00` and `16:00–20:00` daily. Heavy trucks (`> 2,500 kg` payload) are banned `06:00–22:00` daily inside the inner ring, while the boundary ring roads stay open `24/7`.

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

</details>
