# CC4 Routing Extension TDD Journal

Started: 2026-12-10
Branch: `coding-challenge-4/last_minute`
Target: deepen routing and vehicle-fit extensions behind isolated `ext:*` commands without touching `core/`, `shell/`, ADRs, or the 1M baseline SHA-256 (`320e51cf...`).

> **Update 2026-12-11:** Thomas confirmed every delegated default in this journal as recorded, together with the later run's defaults: `p90` internal SLO, SLA grace `10 min` and credit `15,000 VND`, per-city promise slope and buffer (Hà Nội `2.20x + 7.0 min`, Hồ Chí Minh City `2.05x + 8.1 min`), the split kept as a flag, and server-owned hold time. The entries below keep their original wording as the historical record.

## Delegated defaults (Thomas to confirm)

All policy thresholds below are drawn from carrier and legal figures in `docs/extensions/vehicle-fit.md` and `docs/extensions/geography.md`. Every one is a **delegated default, Thomas to confirm**:

1. **Motorbike hard weight cap**: `20,000 g` (`20 kg`, GHTK/GHN standard tier) — delegated default, Thomas to confirm (alternatives: `30 kg` Ahamove/Lalamove/Grab standard, `50 kg` bulky bike).
2. **Motorbike max dimensions**: `[50 40 50]` cm (sorted `[50 50 40]` cm, Ahamove/Lalamove/Grab standard) — delegated default, Thomas to confirm.
3. **Motorbike max single-leg distance**: `25 km` (when linehaul distance is provided; short last-mile drops default to `0 km` linehaul) — delegated default, Thomas to confirm.
4. **Van tier (`:vehicle/van`)**: `:enabled? false` by default in the EDN policy table, cap `950,000 g` (`950 kg` payload, HCMC Decision `23/2019/QĐ-UBND` exemption threshold), max dimensions `[200 130 130]` cm, `:allowed-in-alley? false`, exempt from peak truck bans when enabled — delegated default, Thomas to confirm.
5. **Truck tier (`:vehicle/truck`)**: max `5,000,000 g` (`5 tonnes`, GHN heavy tier), max dimensions `[400 200 200]` cm, `:allowed-in-alley? false`, Hanoi Decision `01/2026/QĐ-UBND` ban windows:
   - Light truck (`< 2,000,000 g` gross class, default for parcels `<= 2,000,000 g`): banned `06:00–09:00` and `16:00–19:30` inside ban zone — delegated default, Thomas to confirm.
   - Heavy truck (`>= 2,000,000 g` gross class): banned `06:00–21:00` inside ban zone — delegated default, Thomas to confirm.
6. **Split-leg policy (truck linehaul + motorbike last mile)**: when a parcel fits motorbike weight/dims for the last mile (or when `:allow-split-for-alley?` / `:allow-split-for-ban?` is enabled) and a truck is blocked by an alley or active ban window, split into `[truck linehaul, motorbike last-mile]`; when the parcel exceeds the motorbike last-mile cap (`20 kg` / `[50 40 50]` cm) and lands in a truck-blocked alley or ban zone, reject with `:reason/alley-too-heavy-for-bike` or `:reason/truck-ban-active` (surface policy choice: reject vs slip vs curb handover) — delegated default, Thomas to confirm.
7. **Silent-snap guard threshold**: `50.0 m` (`geography.md` Experiment 4) — delegated default, Thomas to confirm (prototyped at `25 m`, `50 m`, `100 m`).
8. **Last-mile ETA percentile**: `:p90` (`2.04x` multiplier over base shortest-path route time, `geography.md` Experiment 7; `:p50` `1.47x` also supported) — delegated default, Thomas to confirm.
9. **Route cache key**: `100 m` grid cell (`0.001` degree rounding, ~111 m lat / ~104 m lon in Hanoi) + vehicle + ban-window bucket — prototyped against exact coord, `250 m` cell, and ward-id.

## Core seams noted for Thomas (no `core/` or `shell/` edits made)

- `core.pricing/evaluation-stages` runs `stage-route` before `stage-price-and-check-order-day-limit` (where vehicle is picked from `distance_km <= motorbike_max_km`). To integrate street-level vehicle-aware routing into core later, a `stage-vehicle-fit` step must run ahead of `stage-route` and pass `:vehicle` into `:route-resolver`.
- `core.domain/wire->vehicle`, `shell.data/fees-schema`, and `core.dispatch/hub-slot` currently hardcode two vehicles (`:vehicle/motorbike`, `:vehicle/truck`). Enabling `:vehicle/van` in core later requires generalizing those three places to map lookups.

## TDD Slices

### Slice 1: Vehicle-fit gate as EDN data (`ext.vehicle-fit`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/vehicle_fit.clj`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 66ms, errors: 0, warnings: 0` / `Ran 24 tests containing 205 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/vehicle_fit.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 2: Ward-level address-to-point bridge (`ext.routing-address`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/routing_address.clj`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 67ms, errors: 0, warnings: 0` / `Ran 25 tests containing 214 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/routing_address.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 3: Route cache (`ext.routing-cache`) and percentile last-mile promise (`ext.routing-promise`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/routing_cache.clj`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 71ms, errors: 0, warnings: 0` / `Ran 27 tests containing 229 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/routing_cache.clj`, `src/last_minute/coding_challenge_4/ext/routing_promise.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 4: In-process GraphHopper 11.1 adapter, OSM fetch task, and property tests (`ext.routing-graphhopper`)
- **Red command**: `mise exec -- bb test:routing`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/routing_graphhopper.clj`
- **Intermediate real catch**: First run of `silent-snap-guard-blocks-truck-inside-hanoi-ban-zone-during-peak` failed on the `11:00` midday case (`:snap-rejected`) because the initial Hoàn Kiếm centroid `(21.0288, 105.8522)` sat inside Hoàn Kiếm Lake (> 50 m from the nearest truck road). Moving the centroid onto a street in Hoàn Kiếm `(21.0265, 105.8485)` made `11:00` pass while `07:30` stayed `:snap-rejected`.
- **Green command**: `mise exec -- bb test:routing && mise exec -- bb check:engine`
- **Green output**: `Ran 3 tests containing 104 assertions. 0 failures, 0 errors.` / `linting took 108ms, errors: 0, warnings: 0` / `Ran 27 tests containing 229 assertions. 0 failures, 0 errors.`
- **Files**: `.gitignore`, `deps.edn`, `bb.edn`, `src/last_minute/coding_challenge_4/ext/routing_graphhopper.clj`, `test-ext/last_minute/coding_challenge_4/ext_routing_graphhopper_test.clj`, `src/last_minute/coding_challenge_4/ext/routing_address.clj`

### Slice 5: Benchmark spike (`dev/spikes/routing-inprocess-and-cache/bench_routing.clj`) and end-to-end demo (`ext.routing-demo`)
- **Spike command**: `mise exec -- clojure -M:ext-routing dev/spikes/routing-inprocess-and-cache/bench_routing.clj`
- **Observed measurements (18-core host, load avg 1.22)**:
  - GraphHopper 11.1 in-process open/load (`hanoi-center.osm.pbf`): `618.6 ms`
  - Uncached in-process `vn_motorbike` (500 routes/run, 7 warmed runs after 2 warmup passes): median `126.26 ms` (`0.253 ms/route`, `3,960 routes/s`), range `123.80..134.73 ms`, work check `ok=480 err=20 total_dist_km=1348.8` (`8.2x` faster than localhost HTTP `2.08 ms/route`).
  - Cache key design on 1,000 cold seeded Hanoi hub-day orders:
    - `:exact`: `4.1%` hit (`959` entries), `451.8 ms`, p50 `321.0 µs`, p99 `2,766.2 µs`, `0 m` dist error
    - `:cell-100m`: `6.0%` hit (`940` entries), `461.6 ms`, p50 `318.8 µs`, p99 `3,088.2 µs`, `0 m` dist error
    - `:cell-250m`: `23.4%` hit (`766` entries), `373.5 ms`, p50 `245.0 µs`, p99 `2,733.3 µs`, dist error p50 `0 m` / p95 `335 m`
    - `:ward`: `72.0%` hit (`280` entries), `200.9 ms`, p50 `0.6 µs`, p99 `2,668.0 µs`, dist error p50 `222 m` / p95 `970 m`
  - Silent-snap threshold sweep (50 seeded Hanoi pairs):
    - `25 m`: `vn_motorbike` rejects `17/50` (`34%` false rejections inside blocks)
    - `50 m`: `vn_motorbike` `48/50` ok (`2/50` rejected in lakes/parks), `vn_truck` `26/50` ok / `24/50` rejected, `vn_truck_ban` `5/50` ok / `45/50` rejected
    - `100 m`: `vn_truck_ban` drops to `37/50` rejected (`8` extra banned drops leak across the ban boundary)
- **Demo command**: `mise exec -- bb ext:routing-demo`
- **Demo output**: 4 sample quotes (`DEMO-BIKE-01`, `DEMO-TRUCK-PEAK-02` snap-rejected at `584 m`, `DEMO-TRUCK-MIDDAY-03`, `DEMO-SPLIT-LINEHAUL-04`) + 5,000-order ward-keyed hub-day (`92.16%` hit rate, `392` entries, `482.8 ms`, p50 `0.4 µs`, p99 `2,335.8 µs`).
- **Files**: `dev/spikes/routing-inprocess-and-cache/bench_routing.clj`, `src/last_minute/coding_challenge_4/ext/routing_demo.clj`

### Slice 6: Docs update and full verification
- **Checks run**:
  - `mise exec -- bb check:engine`: PASS (`clj-kondo` 0 errors/0 warnings, 27 tests, 229 assertions, 0 reflection warnings)
  - `mise exec -- bb test:routing`: PASS (3 tests, 104 assertions, 0 reflection warnings, all 3 property tests green)
  - `mise exec -- bb ext:routing-demo`: PASS (4 sample quotes + 5,000-order ward-keyed hub-day)
  - `mise exec -- bb bench:load`: PASS (`1,000,000` lines in `9.91s`, SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`, uberjar `9.4M`)
  - `mise exec -- bb check:docs`: PASS (`50` docs, `382` local links)
  - `mise exec -- bb check:public-safe-generic`: PASS (`0` hits)
  - `w-thomas-score --reader team-in-public` on `docs/extensions/geography.md` (1 advisory rhythm FAIL `CV < 0.40`, 0 slop/clause-density FAILs) and `docs/extensions/vehicle-fit.md` (2 heuristic H1/H2 FAILs, 0 acronym/clause-density FAILs).
- **Files**: `docs/extensions/geography.md`, `docs/extensions/vehicle-fit.md`
### Slice 7 (scope correction): Trim vehicle-fit gate to minimal 2-vehicle demo (motorbike + truck, no van tier)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `FAIL in (vehicle-fit-default-policy-assigns-motorbike-truck-and-splits) ... actual: [:vehicle/motorbike :vehicle/van :vehicle/truck]`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 78ms, errors: 0, warnings: 0` / `Ran 27 tests containing 228 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/vehicle_fit.clj`, `src/last_minute/coding_challenge_4/ext/routing_graphhopper.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 8: SLI/SLO/SLA evaluator and regime sensitivity simulator (`ext.routing-promise`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Syntax error compiling ... No such var: rprom/evaluate-sli`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 87ms, errors: 0, warnings: 0` / `Ran 28 tests containing 243 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/routing_promise.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 9 (ownership note): Remove split from minimal vehicle-fit gate; return motorbike, truck, or `:flag` only
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `FAIL in (vehicle-fit-default-policy-assigns-motorbike-truck-and-splits) ... expected (= :flag (:decision res)), actual: :split` (8 failures)
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 85ms, errors: 0, warnings: 0` / `Ran 28 tests containing 243 assertions. 0 failures, 0 errors.`
- **Files**: `src/last_minute/coding_challenge_4/ext/vehicle_fit.clj`, `src/last_minute/coding_challenge_4/ext/routing_demo.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Slice 10: Calibrated linear+buffer promise model (`fit-promise-model`) and Hanoi SLI/SLO/SLA sensitivity benchmark
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Syntax error compiling ... No such var: rprom/fit-promise-model`
- **Green command**: `mise exec -- bb check:engine && mise exec -- bb ext:routing-demo`
- **Green output**: `Ran 28 tests containing 245 assertions. 0 failures, 0 errors.`
- **Key finding (`observed` on 10,000 held-out Hanoi trips)**:
  - Naive `2.04x` multiplier fails on short central Hanoi legs (`40.91%` SLI, `58/1k` SLA breaches = `870k VND/day`) because fixed curb/handover time dominates short rides.
  - Calibrated `1.45x + buffer`: `p50` (`+3.0m`) = `50.32%` SLI / `38/1k` SLA breaches (`570k VND/day`); `p90` (`+11.2m`) = `90.33%` SLI / `1/1k` SLA breach (`15k VND/day`, `100/1k` error budget); `p95` (`+12.7m`) = `95.41%` SLI / `0/1k` SLA breaches (`50/1k` error budget).
  - Regime sensitivity under `p90`: `normal` `100.00%` (`0.0x` burn), `rush-hour` `96.28%` (`0.4x`), `rain` `96.24%` (`0.4x`), `ban-window` `20.08%` (`8.0x` burn, `3/1k` SLA breaches).
- **Files**: `src/last_minute/coding_challenge_4/ext/routing_promise.clj`, `src/last_minute/coding_challenge_4/ext/routing_demo.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`

### Final verification after scope corrections (minimal 2-vehicle gate, no split, free-only, deepened SLI/SLO/SLA)
- `mise exec -- bb check:engine`: PASS (`clj-kondo` 0 errors/0 warnings, 28 tests, 245 assertions, 0 reflection warnings)
- `mise exec -- bb test:routing`: PASS (3 tests, 104 assertions, 0 reflection warnings)
- `mise exec -- bb ext:routing-demo`: PASS (4 sample quotes, 5,000-order ward cache, 10,000-trip calibrated SLI/SLO/SLA + regime sensitivity)
- `mise exec -- bb bench:load`: PASS (`1,000,000` lines in `10.53s`, SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`)
- `mise exec -- bb check:docs`: PASS (`50` docs, `383` local links)
- `mise exec -- bb check:public-safe-generic`: PASS (`0` hits)
- `w-thomas-score --reader team-in-public docs/extensions/geography.md`: `0` FAILs.
- `w-thomas-score --reader team-in-public docs/extensions/vehicle-fit.md`: `0` acronym/clause-density FAILs (`2` pre-existing heuristic H1/H2 FAILs).

---

## Continuation: Extension Data, HCMC Dataset, and Python Address NLP (2026-12-10, takeover from `cc4-route2`)

### Inherited work audit
Read all inherited working-tree files from `cc4-route2` before editing (`data/ext/*`, `ext/data.clj`, `ext_data_loader_test.clj`, and modified `capacity_hold.clj`, `routing_address.clj`, `routing_graphhopper.clj`, `routing_promise.clj`, `vehicle_fit.clj`).
- None of the inherited edits had a recorded red run in this journal, and `bb check:engine` failed with 24 `clj-kondo` errors and 7 warnings (`routing_demo.clj` and tests still called old signatures; `load-vehicle-fit-boards` returned a raw vector instead of `temporal/BoardIndex`, causing `ClassCastException` in `board-on-or-before`).
- Kept the sound structure of `data/ext/` (5 files) and `ext/data.clj` Malli schemas, and redid the missing pieces test-first in Slice 11: added `23/2019/QĐ-UBND` (verified from HCMC Gazette, effective `2019-09-26`), wrapped dated boards and truck-ban GeoJSON features in `temporal/make-board-index`, removed remaining hardcoded fallback literals in `vehicle_fit.clj` and `routing_promise.clj`, made `routing_demo.clj` 100% city-agnostic, and renamed `data-ext/` to `.map-cache/`.

### Slice 11: Committed `data/ext/` loader, dated `BoardIndex` lookups, city-agnostic modules, and `.map-cache/`
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-data-loader-test`
- **Red output**: `Syntax error compiling at (last_minute/coding_challenge_4/ext_data_loader_test.clj:18:21). No such var: ext-data/truck-ban-area-on` (and subsequently `ClassCastException: PersistentVector cannot be cast to BoardIndex` in `core.temporal/board-on-or-before`)
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 97ms, errors: 0, warnings: 0` / `Ran 31 tests containing 276 assertions. 0 failures, 0 errors.`
- **Files**: `data/ext/wards.csv`, `data/ext/truck-ban-areas.geojson`, `data/ext/vehicle-fit-boards.json`, `data/ext/promise-policy.json`, `data/ext/capacity-hold-policy.json`, `src/last_minute/coding_challenge_4/ext/data.clj`, `ext/capacity_hold.clj`, `ext/routing_address.clj`, `ext/routing_graphhopper.clj`, `ext/routing_promise.clj`, `ext/vehicle_fit.clj`, `ext/routing_demo.clj`, `test/last_minute/coding_challenge_4/ext_data_loader_test.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`, `.gitignore`

### Slice 12: HCMC dataset, pinned OSM slice in `.map-cache/`, and dual-city GraphHopper tests + demo
- **Red command**: `mise exec -- bb test:routing`
- **Red output**: `Syntax error compiling at (last_minute/coding_challenge_4/ext_routing_graphhopper_test.clj:31:16). No such var: raddr/default-hanoi-wards` (then after updating tests for HCMC, 50 m snap guard caught Bến Thành `59.1 m` and Phạm Ngũ Lão `56.5 m` centroids landing off-street)
- **Green command**: `mise exec -- bb ext:fetch-osm && mise exec -- bb test:routing && mise exec -- bb ext:routing-demo`
- **Green output**: `SHA-256 verified` for Vietnam + Hanoi + HCMC `.osm.pbf`; `Ran 3 tests containing 223 assertions. 0 failures, 0 errors.` Dual-city demo ran both Hà Nội (`01/2026/QĐ-UBND`) and Hồ Chí Minh (`23/2019/QĐ-UBND`).
- **Files**: `data/ext/wards.csv`, `data/ext/truck-ban-areas.geojson`, `data/ext/vehicle-fit-boards.json`, `bb.edn`, `test-ext/last_minute/coding_challenge_4/ext_routing_graphhopper_test.clj`, `src/last_minute/coding_challenge_4/ext/routing_demo.clj`

### Slice 13: Deterministic Vietnamese address gazetteer and PII redactor (`ext.address-nlp`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-address-nlp-test`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/address_nlp.clj`
- **Green command**: `mise exec -- bb check:engine`
- **Green output**: `linting took 114ms, errors: 0, warnings: 0` / `Ran 33 tests containing 295 assertions. 0 failures, 0 errors.`
- **Files**: `data/ext/address-aliases.json`, `src/last_minute/coding_challenge_4/ext/address_nlp.clj`, `test/last_minute/coding_challenge_4/ext_address_nlp_test.clj`

### Slice 14: `libpython-clj` Vietnamese NLP fallback (`underthesea 9.5.0` + `rapidfuzz 3.14.7`) and 42-case evaluation
- **Red command**: `mise exec -- bb test:address`
- **Red output**: `Execution error (FileNotFoundException) ... Could not locate last_minute/coding_challenge_4/ext/address_nlp_python.clj`
- **Green command**: `mise exec -- bb test:address && mise exec -- bb ext:address-eval`
- **Green output**: `Ran 2 tests containing 16 assertions. 0 failures, 0 errors.` Evaluation on 42 labelled cases (`threshold=0.85`): deterministic-only `33/42` (`78.6%`) full match, `32/42` (`76.2%`) auto-accepted at `100.0%` precision (`32,765 addr/s`); hybrid (+Python fallback) `39/42` (`92.9%`) full match, `34/42` (`81.0%`) auto-accepted at `100.0%` precision (`1,690 addr/s`), `6` newly recovered exact matches, zero house/phone PII logged.
- **Files**: `mise.toml`, `.gitignore`, `deps.edn`, `bb.edn`, `data/ext/address-nlp-requirements.txt`, `data/ext/address-eval-set.json`, `src/last_minute/coding_challenge_4/ext/address_nlp_python.clj`, `test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj`

### ADR writer notification note (`cc4-adr2`)
- Attempted `herdr agent prompt cc4-adr2 "..."` to record the JSON/GeoJSON/CSV format choice for `data/ext/` beside ADR 0009.
- Observed error: `{"error":{"code":"agent_not_found","message":"agent target cc4-adr2 not found"}}` (`cc4-adr2` exited before submission). Included the addendum note in the final report for the coordinator / ADR writer.

### Final verification (all three parts: `data/ext/`, HCMC dual-city routing, `libpython-clj` address NLP)
- `mise exec -- bb check:engine`: PASS (`clj-kondo` 0 errors/0 warnings, 33 tests, 296 assertions, 0 reflection warnings)
- `mise exec -- bb test:routing`: PASS (3 tests, 223 assertions, 0 reflection warnings — Hà Nội + HCMC)
- `mise exec -- bb test:address`: PASS (2 tests, 16 assertions, 0 reflection warnings — `libpython-clj` + `underthesea` + `rapidfuzz`)
- `mise exec -- bb ext:demo`: PASS (16-shop last-room race: 1 winner, 15 conflicts, `remaining_g=0`; `5,789 req/s` at 100:1)
- `mise exec -- bb ext:routing-demo`: PASS (Hà Nội `01/2026/QĐ-UBND` + HCMC `23/2019/QĐ-UBND`)
- `mise exec -- bb ext:address-eval`: PASS (`42` labelled cases, `92.9%` full match, `81.0%` auto-accept at `100.0%` precision)
- `mise exec -- bb bench:load`: PASS (`1,000,000` lines in `17.41s`, SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`)
- `mise exec -- bb check:docs`: PASS (`58` docs, `425` local links)
- `mise exec -- bb check:public-safe-generic`: PASS (`0` hits)
- `w-thomas-score --reader team-in-public`: `geography.md` `0` FAILs; `address-nlp.md` `0` FAILs; `vehicle-fit.md` `2` FAILs (1 pre-existing heuristic H1/H2, 1 `->` arrow).

---

## Addendum: Experimentation for Engineers (David Sweet) tuning review and joint 2D calibration

### Slice 15: Joint 2D `(slope, buffer)` promise tuning with satisficing guardrails and 10-seed `95% CI` (`ext.routing-promise`)
- **Red command**: `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-vehicle-fit-and-routing-test`
- **Red output**: `Syntax error compiling at (last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj:273:17). No such var: rprom/tune-promise-joint`
- **Green command**: `mise exec -- bb check:engine && mise exec -- clojure -M:ext-routing dev/spikes/routing-promise-joint-tuning/tune_promise.clj`
- **Green output**: `Ran 33 tests containing 302 assertions. 0 failures, 0 errors.` On `10` held-out seeds (`100,000` trips per city):
  - Hà Nội: joint `2.20x + 7.0 min` (`17.74 ± 0.03 min` promise, `7.48 ± 0.04 min` slack, `90.51 ± 0.17%` SLI, `0.40 ± 0.33/1k` SLA breaches) beat OFAT `1.45x + 11.2 min` (`18.26 ± 0.03 min`, `8.03 ± 0.03 min`, `90.42 ± 0.17%`, `0.90 ± 0.20/1k`).
  - HCMC: joint `2.05x + 8.1 min` (`17.49 ± 0.04 min` promise, `7.68 ± 0.03 min` slack, `90.71 ± 0.15%` SLI, `0.10 ± 0.20/1k` SLA breaches) beat OFAT `1.45x + 11.2 min` (`17.84 ± 0.03 min`, `8.03 ± 0.03 min`, `90.55 ± 0.16%`, `1.00 ± 0.00/1k`).
- **Verification**: `bb check:engine` PASS (33 tests, 302 assertions), `bb bench:load` PASS (`10.19s`, SHA `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`), `bb check:docs` PASS (58 docs, 426 links), `bb check:public-safe-generic` PASS (`0` hits).
- **Files**: `src/last_minute/coding_challenge_4/ext/routing_promise.clj`, `test/last_minute/coding_challenge_4/ext_vehicle_fit_and_routing_test.clj`, `dev/spikes/routing-promise-joint-tuning/tune_promise.clj`, `docs/extensions/geography.md`, `docs/extensions/vehicle-fit.md`
