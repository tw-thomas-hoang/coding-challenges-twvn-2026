# Fixture and test-suite plan for `last_minute/`

The fixture plan below sets out the test fixtures, verification levels, and test-first sequence for the from-scratch coding challenge 4 rebuild in `last_minute/` (namespace root `last-minute.coding-challenge-4`). No engine code, engine tests, or fixture datasets exist yet; baseline slices `S0` through `S8` clear every judged acceptance criterion first, and approved extension slices `S9` through `S14` follow without changing `./run.sh` stdin/stdout output.

## Sources read and baseline snapshot

Read on 2026-12-08 (local snapshot; ADRs and extension docs are actively maintained by `cc4-adr` and `cc4-ext`):

- Raw challenge contract: `coding-challenge-4/README.md` (sections 1.1–3.3), `examples/worked-examples.json` (19 blocks, 22 orders), `data/` (7 files), and load-set facts observed earlier (`1,000,000` lines, `950,116` unique IDs, `49,884` duplicates, `805,174` slipped orders, at most `6` slip days, and `7` real hubs: `4` motorbike in Hồ Chí Minh, Đồng Nai, Hà Nội, Đà Nẵng, plus `3` truck).
- Prototype evidence (not specification): the first prototype, kept in Git history at commit `8179b68` [editorial archive note: originally named the removed prototype folder] (`docs/ac-traceability.md`, `run.sh`, `scripts/check.sh`, `scripts/load-bench.sh`, `src/delivery/shell/stream.clj`, `src/delivery/shell/cli.clj`, `test/delivery/worked_examples_runner.clj`, and all `28` `deftest` forms across `test/delivery/*.clj`).
- Current `last_minute/` docs: `AGENTS.md`, `README.md`, `docs/drivers.md`, ADRs `0001`–`0009`, `docs/experiments/flush-policy-interactive-pipe.md`, `docs/experiments/independent-oracle-agrees.md`, `docs/experiments/rule-representation-comparison.md`, and `docs/extensions/README.md` plus all seven extension proposals.

## 1. Inventory of existing coverage and genuine gaps

Both `last_minute/src/` and `last_minute/test/` are empty. The earlier prototype has `28` tests across `7` test files covering AC-01 through AC-10, Malli startup validation, `clj-kondo` clock-free hooks, `test.check` properties, and a worked-examples runner. Checking that coverage directly against `coding-challenge-4/README.md` shows nine genuine gaps:

1. **Interactive per-line stdout flushing (`README.md` §2.7, §3.2; ADR 0006):** Direct inspection of `src/delivery/shell/stream.clj` in the first prototype, kept in Git history at commit `8179b68` [editorial archive note: originally named the removed prototype folder] (lines 34–39 and 55–63), confirms the prototype uses a 64 KB `BufferedWriter` and calls `(.flush wtr)` only at EOF. The interactive-pipe experiment (`flush-policy-interactive-pipe.md`) verified that a caller reading a live pipe receives `0` bytes until stdin closes. No automated test checks pre-EOF visibility for either a single complete order line or a complete order line followed immediately by a partial next line.
2. **JSON member order vs parsed-JSON equality (`README.md` §2.7; ADR 0006):** The independent-oracle record (`independent-oracle-agrees.md`) observed that Clojure hash maps emitted hash order while the Python oracle emitted brief §2.7 insertion order (`order_id, status, lane, chargeable_g, base, surcharge, total, distance_km, pickup_date, promised_date, duplicate, reason`). No test pins deterministic key order or separates parsed-JSON equality from raw byte equality.
3. **CLI invocation and boundary contract (`README.md` §2.7; `run.sh`):** No automated test covers invoking `./run.sh` with no arguments (defaulting to `./data` relative to the caller's working directory), empty stdin (`0` input lines producing `0` output lines with exit `0`), stdout cleanliness during setup or errors, or non-zero exits on bad flags or missing data folders.
4. **Shortest-route ties and same-depot orders absent from `roads.json` (`README.md` §2.5):** No test checks equal-length shortest-route ties or a same-depot order (`from == to`) whose depot does not appear in `roads.json` (brief §2.5 says the same depot is `0` km and an absent depot has no route to any *other* depot).
5. **Duplicate of a rejected order (`README.md` §2.8):** Brief §2.8 requires replaying the first output with `duplicate: true` whether the first order was quoted *or rejected*, even when the second body is valid. Existing tests focus on quoted-first duplicates; the rebuild suite must test rejected-first duplicates with valid replacement bodies.
6. **Multi-day slip across a capacity-board increase and `TOO_HEAVY` date pinning (`README.md` §2.1, §2.3):** No fixture tests an order rejected as `TOO_HEAVY` against its **order-date** capacity even when a later board has higher capacity, or an order slipping from a full day under board 1 into a larger day under board 2.
7. **OpenJDK 25.0.2 delivery verification (ADR 0001, ADR 0005):** Earlier prototype timings and oracle runs used OpenJDK 21 (`81.6 s` cold setup, dominated by downloads). A clean OpenJDK 25 bootstrap measured `61.68 s` (observed by the rework agent), which sits outside the 60-second quoting budget per Thomas's ADR 0001 reading, but the full rebuild has not yet been verified end to end on OpenJDK 25.0.2.
8. **Current `last_minute/` doc-control gaps:** Running `bb check:docs` currently reports `2` broken links in `docs/decisions/0008-linking-decisions-experiments-and-scratchpads.md` pointing to the deleted `.sh` scripts (owned by `cc4-adr`), and `bb check:heading-links` sees `0` heading anchors in existing docs (so it guards future anchors only).
9. **Exploratory policy evidence gaps:** Enabled-policy 1M-order timing is unverified (existing 1M parity runs disabled policies), and the `plain-edn-tables` vs `data-dsl-interpreter` blind-read trial used unmatched cases with a same-model reader rather than matched cases with an outside reader.

Full per-criterion traceability (every AC, cross-cutting baseline contract, and post-baseline extension row) sits in `coverage.tsv` beside this file.

## 2. Three-tier suite separation

### Tier 1: Baseline mandatory suites for the `last_minute/` rebuild

Design every fixture from `coding-challenge-4/README.md` before writing code:

- **Name normalization and lane matrix (AC-01):** Table-driven fixture covering Unicode NFD vs NFC (`Hồ Chí Minh` decomposed vs composed), repeated whitespace, Vietnamese case-folding, every single leading prefix (`Tỉnh`, `Thành phố`, `TP`, `Quận`, `Q`, `Huyện`, `H`, `Thị xã`, `TX`, `Phường`, `P`, `Xã`, `X`, `Thị trấn`, `TT`) with dot, space, or both, negative cases (prefix without separator, double prefix where only one strips, `"HCM"` != `"Hồ Chí Minh"`), and all four lanes.
- **Arithmetic, volume weight, and three independent roundings (AC-02, AC-03):** Synthetic non-round `fees.json` (for example base fees `15,111` and `22,333` VND, avoiding the sample `fees.json` trap where every base is a multiple of `1,000`). Boundary table for `/5` remainders `0..4`, block boundaries (`0`, `1`, `first_block_g`, `+1`, `+extra_block_g`, `+1`), fuel steps (`ref-1`, `ref`, `ref+999`, `ref+1000`, `cap-1`, `cap`, `cap+1`), and exact total half-up ties (`499`, `500`, `501` VND).
- **Exact JSON intake and validation precedence ladder (AC-04):** Raw JSON strings decoded through the real JSON reader (never pre-parsed Clojure maps) testing `1500`, `1500.0`, `1500.0000000000000001` (must reject `BAD_WEIGHT`), `0`, `-1`, `"1500"`, `true`, `null`, missing weight, `1` or `2` dimensions, and `null` dimension. Multi-fault precedence ladder proving `NO_PRICE_BOARD > UNKNOWN_PROVINCE > MISSING_DISTRICT (pre-merger only) > BAD_WEIGHT > BAD_DIMENSIONS > UNKNOWN_WARD / UNKNOWN_NEW_ADDRESS (from before to) > NO_ROUTE > TOO_HEAVY`, with both addresses checked before advancing to the next stage.
- **Dated boards, merger eras, and backward compatibility (AC-06, AC-07):** Mutated data folder with shifted transition dates (not `2025-07-01` or `2025-09-01`) proving zero hardcoded dates. Explicit deliverable tests for AC-07 Rule 1 (pre-merger order keeps exact lane, price, vehicle, and transit days when slipping past merger into a merged motorbike hub) and AC-07 Rule 2 (post-merger old, new, and mixed addresses produce identical quotes except `order_id` from equal hub state).
- **Shortest road route and distance rule boundaries (AC-10):** Minimal synthetic `roads.json` covering undirected 2-hop beating direct (`85 + 25 = 110` vs `120`), equal-length shortest-route tie, `motorbike_max_km` and `+1`, `extra_day_km` boundaries (`-1`, exact, `+1`), same depot equal to `0` km (including a depot absent from `roads.json`), disconnected pair (`NO_ROUTE`), and pre-rule order (`distance_km: null`, zero extra days).
- **Hub dispatch, slip calendars, and deduplication (AC-05, AC-08):** Tight-capacity fixture (`60 kg` day 1, `80 kg` day 2) testing exact fill, slip across a capacity-board increase, `TOO_HEAVY` checked against order-date capacity (`70 kg` rejected on day 1 despite `80 kg` day 2), rejected order taking zero room, quoted-first duplicate with mutated body, and rejected-first duplicate with valid body (both returning `duplicate: true` and taking zero room).
- **Output wire contract, key order, and per-line flush visibility (CLI-IO):** Four separate assertions:
  1. **Parsed-JSON equality** (exact integer values, `null` fields, `duplicate` boolean, `reason` string).
  2. **JSON member order** (brief §2.7 insertion order for stable diffs).
  3. **Line order and byte-level determinism** (two identical runs plus `--trace` runs produce byte-identical stdout).
  4. **Per-line flush visibility** (FIFO subprocess test: sending a single complete order line and asserting one quote appears before EOF; sending a complete order line plus the first 40 bytes of the next line and asserting the completed quote appears before EOF).
- **CLI setup, delivery, and worked examples (`README.md` §2.6, §2.7, §3.1):** Subprocess tests for default `./data` resolution, empty stdin, invalid flags, malformed data folder (non-zero exit, clean stderr, empty stdout), and one command running all `19` blocks (`22` orders) of `examples/worked-examples.json` through `./run.sh` from empty hubs per block.
- **Targeted 1,000,000-order performance acceptance procedure (AC-09):** Single offline benchmark command streaming `load/orders-1m.jsonl.gz` through `./run.sh load/data` after `--setup-only`, asserting `1,000,000` output lines, `< 60.0 s` wall clock on OpenJDK 25.0.2, and `0` parsed-JSON diffs against the independent Python oracle. Never copy the 1M dataset into test fixtures and never run it in the inner edit loop.

### Tier 2: Architectural checks and sensors

- **Available now (`last_minute/bb.edn`):** `mise exec -- bb check:docs`, `bb check:heading-links`, `bb check:public-safe` (external private denylist, matched lines redacted to `file:line`), `bb check:public-safe-generic` (partial only), `bb test:checks` (seeded `$TMPDIR` fixtures), and `w-thomas-score --reader <reader> <file>` (advisory prose sensor).
- **Added during baseline rebuild:** `clj-kondo` purity hook test (throwaway core namespace containing `LocalDate/now`, `Instant/now`, `System/currentTimeMillis`, `System/nanoTime`, `slurp`, `println`), Malli startup validation tests for all `7` data files, reflection-warning-as-error guard, offline mutation check (`dev/spikes/mutation-score-check/`), and offline differential oracle check (`dev/spikes/independent-oracle-agrees/`).

### Tier 3: Post-baseline extension and server suites (approved, sequenced after baseline)

Thomas approved all extensions, sequenced strictly **after** baseline slices `S0`–`S8` clear AC-01 through AC-10 and the 1M-under-60-second run. Past judging history matters here: earlier challenges penalized out-of-scope infrastructure and complexity that hurt correctness, while documented future proposals scored well. So every extension slice must carry its own acceptance check, keep `./run.sh` stdin/stdout output byte-identical when extensions are off, and leave all baseline suites green.

- **Service-layer concurrency, read/write ratio, and read-freshness suite (HTTP or gRPC extension layer):** Framed around Thomas's three domain questions rather than around a web framework:
  1. **Last-room race:** two concurrent shops racing for the last remaining weight on a hub-day must never oversell (`confirmed_g + active_held_g <= daily_cap_g`), using one `atom` per hub when only that hub changes and `dosync` refs when hub capacity and deduplication state change together (no `agent` for request/response, no wall clock, no TTL sweeper or Redis).
  2. **Parameterized read/write ratio load test:** replay synthetic quote-preview vs booking workloads at `1:1`, `10:1`, and `100:1` read/write ratios to measure contention on the single writer and busiest hub (`truck:Nam` carried `33.9%` of load volume in ADR 0007).
  3. **Read freshness against the single writer:** assert that a quote preview issued immediately after a confirmed booking observes the updated remaining capacity, and measure staleness bounds if read-only snapshots are introduced.
- **Policy suites (`plain-edn-tables` default; small DSL pending outside matched blind-read):**
  - **`capacity-hold`:** state-transition matrix (`requested` to `held`, then `booked`, `expired`, or `released`), explicit request-time expiry comparison (no wall clock), duplicate/stale release idempotency, and append-only WAL crash/ack replay parity through the same pure functions.
  - **`price-lock-window`:** decision-table priority (`request_time <= expires_at` vs expired, fuel changed vs unchanged, returning `honour`, `re-quote`, or `reject`), signed edge-token tamper/expiry rejection, and coupled hold interaction if chosen.
  - **`pickup-cutoff` and `capacity-calendar`:** explicit timezone cut-off boundary (`16:59:59` vs `17:00:00` `Asia/Ho_Chi_Minh`), holiday roll-forward (`first-eligible-day`), max-slip behavior, and fuel-date pinning once policy is chosen.
  - **`late-board-correction`:** bitemporal `(effective_from, published_at)` time-travel lookup (original quote as-of `T1`, recomputed as-of `T2`), `honour` vs `re-quote` delta-waiver boundary, and pinned-policy replay.
  - **`address-nlp` and `geography`:** labelled golden evaluation set for Vietnamese address normalization, confidence-gated fallback routing, and vehicle-dependent / rush-hour road access cycle tests.
  - **`promise-accuracy`:** offline DuckDB ASOF join parity against archived `--trace` quotes and confirmation-lag storm simulation (never online non-deterministic mutation).

## 3. Test techniques, naming, and honest limits

| Technique | Catches | Misses | Seed / isolation rule |
| --- | --- | --- | --- |
| Worked examples (`examples/worked-examples.json`) | Regressions on the 22 official cases and integer-only JSON formatting | Non-round base fees, exact `500` ties, shifted dates, live-pipe flush | Fresh `./run.sh` process per block |
| Table-driven boundaries | Off-by-one rounding, prefix rules, precedence order, `max_km`/`extra_day_km` edges | Multi-order stateful interactions | Pure data fixtures; shifted-date temp dirs in `$TMPDIR` |
| Property / metamorphic (`test.check`) | Capacity conservation, duplicate zero-leak, old-vs-new address parity, stream == pure reference | Shared misunderstandings of the brief; performance regressions | Fixed seed logged on failure; `100`–`200` trials in dev loop |
| Independent Python oracle diff | Rule-interpretation divergence across mutated data folders (`ds0..ds2`) and 1M load | Ambiguities in the brief that both implementations share | Offline command; parsed-JSON diff plus separate key-order check |
| Mutation / fault tests | Weak assertions that pass under mutated pricing/rounding operators | Faults outside the seeded mutant set (not a coverage metric) | Offline command after pricing/routing formula edits |
| Subprocess FIFO / CLI tests | Pre-EOF flush stalls, stdout pollution, broken `./data` resolution, bad exit codes | High-throughput GC/memory scaling | Temp FIFO and dirs in `$TMPDIR`, cleaned up in `finally` |

Avoid tautologies, source-text wiring tests, assertions on incidental prose, and robotic test-case labels (`Case A`, `Case B`, `T1`, `AC-01a`). Use descriptive plain-English scenario names that explain the business boundary and exhaust the cases.

## 4. Dependency-aware test-first (red/green) implementation sequence

Judges score the TDD bonus from real commit history: every slice starts with a real failing test run (`RED`) before production code is written (`GREEN`). Never backdate or fabricate red runs. Spike folders will be committed alongside their explaining experiment files in run order, and ADRs land in final text. Effort figures below are **estimates**.

### Baseline slices (mandatory first)

1. **Slice S0: Build skeleton and contract guards (~30 min, estimate):** Create `deps.edn`, `build.clj`, `mise.toml` (OpenJDK 25.0.2, Clojure, `clj-kondo`, Babashka), and `bb check:engine` with `clj-kondo` purity hook and reflection-warning guard. *Acceptance:* seeded throwaway clock call fails lint; empty test suite exits `0`.
2. **Slice S1: Name normalization and exact JSON whole-number intake (~45 min, estimate):** Write descriptive AC-01 normalization and AC-04 raw-JSON whole-number tests (including `1500.0000000000000001`). Implement `core.normalize` and checked value records (`MoneyVnd`, `WeightGrams`, `DistanceKm`, `HubKey`, confirmed by Thomas for ADR 0002). *Acceptance:* all normalization and intake boundaries pass; cross-unit mix-up probe fails loudly.
3. **Slice S2: Startup data loader and `board-on-or-before` lookup (~45 min, estimate):** Write Malli startup fault tests (all `7` files) and dated-board boundary tests (shifted dates). Implement `shell.data` and `core.temporal`. *Acceptance:* malformed data fails at startup; valid `data/` and shifted-date temp fixtures load cleanly.
4. **Slice S3: Pure pricing and three independent roundings (~45 min, estimate):** Write AC-01 lane, AC-02 volume/base-fee, and AC-03 fuel/total tests with synthetic non-round fees. Implement `core.pricing`. *Acceptance:* non-round rounding ties and cap boundaries pass.
5. **Slice S4: Merger-day address resolution and validation precedence (~45 min, estimate):** Write AC-04 full precedence ladder and AC-06 old/new/mixed mapping tests (`from` before `to`, shifted `effective_from`). Implement era resolution in `core.pricing`. *Acceptance:* all `9` rejection reasons fire in exact brief order.
6. **Slice S5: Shortest road route and distance rule (~45 min, estimate):** Write AC-10 triangle, equal-length tie, `max_km`, `extra_day_km`, `NO_ROUTE`, and same-depot-absent-from-`roads.json` (`0` km) tests. Implement `core.routes` with per-pair memoization. *Acceptance:* indirect route beats direct; pre-rule `distance_km` stays `null`.
7. **Slice S6: Single-writer dispatch, slip calendars, and deduplication (~60 min, estimate):** Write AC-05 exact-fill/slip/`TOO_HEAVY`, AC-07 Rule 1 and Rule 2, and AC-08 quoted-first and rejected-first duplicate tests, plus pure-reference property tests. Implement `core.stores` (`CapacityStore`, `DedupStore`) and `core.dispatch`. *Acceptance:* streaming dispatcher matches pure reference across `200` seeded property trials.
8. **Slice S7: Wire formatting, per-line flush CLI, and `./run.sh` (~60 min, estimate):** Write CLI-IO subprocess tests (live-pipe visibility for a single complete line and for a complete line plus partial next line before EOF, brief §2.7 key order, integer-only numbers, default `./data`, empty stdin, `--trace` stdout byte-identity) and `worked-examples` runner. Implement `shell.stream`, `shell.cli`, `core.trace`, and `run.sh` (`--setup-only` outside 60 s quoting timer). *Acceptance:* all `19` worked-example blocks (`22` orders) and both live-pipe flush probes pass.
9. **Slice S8: Independent oracle, mutation check, and 1M OpenJDK 25.0.2 load acceptance (~45 min, estimate):** Run offline differential check against `dev/spikes/independent-oracle-agrees/oracle-work/oracle.py` on `ds0..ds2` and `load/orders-1m.jsonl`, run offline mutation check, and run the single 1M load acceptance benchmark on OpenJDK 25.0.2. *Acceptance:* `0` parsed-JSON diffs, `12/12` seeded mutants killed, `1,000,000` lines in `< 60.0 s`.

### Post-baseline extension slices (only after S0–S8 stay green)

10. **Slice S9: Stateless policy tables (`price-lock-window`, `pickup-cutoff`, `capacity-calendar`, `late-board-correction`):** Plain EDN tables by default (small DSL only if an outside matched blind-read prefers it). *Acceptance:* decision-table boundaries, timezone cut-offs, and bitemporal `as-of` tests pass; baseline `./run.sh` output stays byte-identical.
11. **Slice S10: Stateful `capacity-hold` and WAL replay:** Per-hub `atom` and `dosync` refs with explicit request time and append-only WAL replay. *Acceptance:* state-transition table, zero-oversell race test, and crash/replay parity pass; baseline suites stay green.
12. **Slice S11: Service layer (HTTP or gRPC) for concurrency, read/write ratio, and freshness:** Wraps the same pure core and stores without changing `./run.sh`. *Acceptance:* concurrent last-room race yields zero oversell; `1:1`, `10:1`, and `100:1` read/write benchmarks and read-freshness assertions pass.
13. **Slice S12: Upstream `address-nlp` and `geography` adapters:** Deterministic gazetteer/confidence fallback upstream of `core.normalize/parse-order` and two-tier routing behind `RouteResolver`. *Acceptance:* labelled golden address suite and vehicle/rush-hour routing tests pass; baseline engine stays untouched when adapters are off.
14. **Slice S13: Offline `promise-accuracy` DuckDB loop:** Joins archived `--trace` quotes with delivery confirmations to emit effective-dated `transit-days.json` boards. *Acceptance:* offline ASOF join parity and confirmation-lag simulation pass; live quoting stays clock-free.

## 5. Outside-verification plan

| Outside check | What it establishes | What it cannot establish |
| --- | --- | --- |
| `examples/worked-examples.json` via `./run.sh` | Compliance with the `22` official cases and integer-only JSON formatting | Rounding on non-round fees, shifted dates, or live-pipe flushing |
| Independent Python oracle (`oracle.py`) | Zero rule-interpretation divergence across `900` mutated-folder orders and `1,000,000` load orders | Shared misreadings of ambiguous brief clauses |
| `test.check` model properties | Invariants (capacity conservation, duplicate zero-leak, old/new parity, stream == pure) | Correctness of the model itself against business intent |
| Real CLI / FIFO subprocess probes | Pre-EOF flush visibility, clean stdout, default `./data` resolution, exit codes | High-throughput GC behavior or judge cold-install timing |
| Targeted 1M benchmark on OpenJDK 25.0.2 | Actual wall clock and line count under the delivered runtime and flush policy | Enabled-policy performance for unbuilt extensions |
| Thomas and Grace review (plus outside matched blind-read) | Business policy choices, readability of EDN tables vs small DSL, ADR rationale, live-demo ergonomics | Byte-level arithmetic or concurrency bugs |

## 6. Settled decisions, pending dependencies, and open business-policy questions

**Decisions confirmed by Thomas (2026-12-08):**
- **ADR 0001:** 60-second timer measures quoting after one-time `./run.sh --setup-only`, documented in `README.md` and `AGENTS.md`.
- **ADR 0002:** Checked value records (`MoneyVnd`, `WeightGrams`, `DistanceKm`, `HubKey`).
- **ADR 0004:** Instrumented Malli + Clojure libraries for runtime/test contracts; keep Python oracle offline for differential correctness.
- **ADR 0006:** Keep `./run.sh` stdin/stdout with `flush-per-line` as judged baseline; HTTP or gRPC server sits in the post-baseline extension layer (organisers reported open-minded, not yet in writing).
- **AC-10 same-depot absent from `roads.json`:** Treated as domain/algorithm unit logic, covered by descriptive boundary tests.
- **Public-safety redaction:** Applied in `public_safe.clj` (prints `file:line` only) and verified by a seeded non-leak test.

**Pending dependencies (other agents):**
- `cc4-adr`: notified via `herdr` to update ADR 0001, ADR 0002, ADR 0006, and the `2` broken script links in ADR 0008.
- `cc4-ext`: doc-linter investigation findings (kept out of scope until reported).
- Outside matched blind-read on `dev/spikes/rule-representation/blind-read/inputs.edn` before choosing `data-dsl-interpreter` over `plain-edn-tables`.

**Open business-policy questions for Thomas and Grace (needed before implementing slices S9–S13; do not invent defaults):**
1. **`capacity-hold`:** Hold duration (`7` min to `2` hr in real products), free with per-account cap vs refundable fee, strict zero oversell vs fixed abandonment overbooking, and whether expired day-1 holds backfill or leave day-2 promises fixed.
2. **`price-lock-window`:** Whether a price lock freezes money only or also reserves hub capacity, lock duration (`15` min, `2` hr, or `24` hr), and whether an expired lock with changed fuel auto-re-quotes or rejects.
3. **`pickup-cutoff` and `capacity-calendar`:** Whether post-cut-off orders price on `created_at` or rolled `first_eligible_day`, regional vs per-hub cut-off times, and max slip limit vs unbounded slip during Tết.
4. **`late-board-correction`:** Default `honour` vs `re-quote`, minimum per-order VND waiver threshold (for example `<= 2,000` VND waived `84.05%` of orders in the 100k slice), and whether `capacity.json` also takes retroactive revisions.
5. **`promise-accuracy`:** Target on-time percentile (`85th`, `90th`, or `95th`), auto-publish within guardrails vs operations sign-off, and keying by `4` fee lanes vs depot pair.
6. **`geography`:** Rush-hour truck ban action (`NO_ROUTE`, detour, or slip to evening window), commercial licence (Vietmap/Goong) vs offline OSM overlays in GraphHopper, and street coordinates vs ward-level matrix.
7. **`address-nlp`:** Whether shorthand aliases (`HCM`, `HN`, `SG`) auto-resolve or require confirmation, VPC/PII rules for hosted LLM fallback, and ownership of the labelled evaluation set.
