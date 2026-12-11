# Coding Challenge 4 Rebuild Journal (`last_minute/`)

Real test-first (RED -> GREEN) log for commit slicing later.

> **Update 2026-12-11:** Thomas confirmed the delegated policy defaults recorded below (including the `15`-minute hold). The entries keep their original wording as the historical record.

## Slice S0: Build skeleton and contract guards
- **RED:** `mise exec -- clojure -M:test -m last-minute.coding-challenge-4.test-runner last-minute.coding-challenge-4.purity-contract-test`
  - Result: exit `1` (`2 failures, 0 errors`; `clj-kondo` did not report impure-clock rule before `.clj-kondo/config.edn` existed).
- **GREEN:** `mise exec -- bb check:engine`
  - Result: exit `0` (`linting took 9ms, errors: 0, warnings: 0`; `Ran 1 tests containing 3 assertions. 0 failures, 0 errors.`).
- **Files:** `mise.toml`, `deps.edn`, `build.clj`, `bb.edn`, `.clj-kondo/config.edn`, `.clj-kondo/hooks/purity.clj`, `scripts/last_minute/coding_challenge_4/checks/engine.clj`, `test/last_minute/coding_challenge_4/test_runner.clj`, `test/last_minute/coding_challenge_4/purity_contract_test.clj`.

## Slice S1: Name normalization, checked value records, and exact JSON intake
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.normalize-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/core/domain.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.normalize-test`
  - Result: exit `0` (`linting took 16ms, errors: 0, warnings: 0`; `Ran 3 tests containing 51 assertions. 0 failures, 0 errors.`).
- **Files:** `src/last_minute/coding_challenge_4/core/domain.clj`, `src/last_minute/coding_challenge_4/core/normalize.clj`, `test/last_minute/coding_challenge_4/normalize_test.clj`.

## Slice S2: Startup data loader and board-on-or-before lookup
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.temporal-and-data-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/core/temporal.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.temporal-and-data-test`
  - Result: exit `0` (`linting took 21ms, errors: 0, warnings: 0`; `Ran 3 tests containing 18 assertions. 0 failures, 0 errors.`).
- **Files:** `src/last_minute/coding_challenge_4/core/temporal.clj`, `src/last_minute/coding_challenge_4/shell/data.clj`, `test/last_minute/coding_challenge_4/temporal_and_data_test.clj`.

## Slices S3–S4: Pure pricing, three independent roundings, and merger-day validation precedence
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.pricing-and-precedence-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/core/pricing.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.pricing-and-precedence-test`
  - Result: exit `0` (`linting took 33ms, errors: 0, warnings: 0`; `Ran 5 tests containing 30 assertions. 0 failures, 0 errors.`).
- **Files:** `src/last_minute/coding_challenge_4/core/routes.clj`, `src/last_minute/coding_challenge_4/core/pricing.clj`, `test/last_minute/coding_challenge_4/pricing_and_precedence_test.clj`.

## Slices S5–S6: Shortest routes, single-writer dispatch, backward compatibility, and deduplication
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.routes-dispatch-and-compat-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/core/dispatch.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.routes-dispatch-and-compat-test`
  - Result: exit `0` (`linting took 44ms, errors: 0, warnings: 0`; `Ran 5 tests containing 28 assertions. 0 failures, 0 errors.`).
- **Files:** `src/last_minute/coding_challenge_4/core/stores.clj`, `src/last_minute/coding_challenge_4/core/dispatch.clj`, `test/last_minute/coding_challenge_4/routes_dispatch_and_compat_test.clj`.

## Slice S7: Wire formatting, per-line flush CLI, ./run.sh, and worked examples
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.cli-and-flush-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/shell/stream.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.cli-and-flush-test && mise exec -- bb test:worked-examples`
  - Result: exit `0` (`linting took 50ms, errors: 0, warnings: 0`; `Ran 3 tests containing 18 assertions. 0 failures, 0 errors.`; `Worked examples summary: 19/19 blocks passed (22 orders).`).
- **Files:** `src/last_minute/coding_challenge_4/shell/stream.clj`, `src/last_minute/coding_challenge_4/shell/cli.clj`, `run.sh`, `bb.edn`, `scripts/last_minute/coding_challenge_4/checks/worked_examples.clj`, `test/last_minute/coding_challenge_4/cli_and_flush_test.clj`.

## Slice S8: 1,000,000-order OpenJDK 25.0.2 acceptance and independent Python oracle diff
- **Command:** `mise exec -- bb bench:load --with-oracle`
- **Result:** exit `0`
  - Engine (OpenJDK 25.0.2, `flush-per-line`): `1,000,000` lines in `9.39 s` (budget `60.00 s`), SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`.
  - Independent Python oracle: SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4` (**byte-identical** across all `1,000,000` orders).
- **Files:** `scripts/last_minute/coding_challenge_4/checks/load_bench.clj`, `bb.edn`.

## Post-baseline Extension Slice (S10–S11): Capacity holds, WAL replay, and embedded HTTP server
- **Delegated policy defaults (`src/last_minute/coding_challenge_4/ext/capacity_hold.clj`, `default-policy` — reversible plain EDN row, Thomas to confirm):**
  - `:hold-duration-s 900` (15 minutes; between rapid-delivery 7 min and grocery 60–120 min market norms in `docs/extensions/capacity-hold.md`)
  - `:overbook-percent 0` (strict zero oversell)
  - `:backfill-expired? false` (keep day-2 promises fixed when day-1 holds expire)
  - `:max-active-holds-per-account 10` (free hold with per-account cap)
- **RED:** `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-capacity-hold-and-http-test`
  - Result: exit `1` (`Could not locate last_minute/coding_challenge_4/ext/capacity_hold.clj`).
- **GREEN:** `mise exec -- bb check:engine last-minute.coding-challenge-4.ext-capacity-hold-and-http-test && mise exec -- bb ext:demo`
  - Result: exit `0` (`linting took 62ms, errors: 0, warnings: 0`; `Ran 2 tests containing 17 assertions. 0 failures, 0 errors.`; zero reflection warnings).
  - Live demo (`bb ext:demo`):
    - Last-room race (`16` concurrent `20 kg` holds on `20 kg` hub): `1` winner (`201`), `15` conflicts (`409`), `remaining_g=0`.
    - Read/write ratios: `1:1` `49.7 ms` (`1,207 req/s`), `10:1` `113.1 ms` (`2,122 req/s`), `100:1` `343.4 ms` (`5,941 req/s`).
- **Files:** `src/last_minute/coding_challenge_4/ext/capacity_hold.clj`, `src/last_minute/coding_challenge_4/ext/http_server.clj`, `test/last_minute/coding_challenge_4/ext_capacity_hold_and_http_test.clj`, `bb.edn`.

## Suggested commit order (when Thomas commits)
1. `docs/decisions/*`, `docs/drivers.md`, `docs/experiments/*` + matching `dev/spikes/*` (paired in spike run order; ADRs in final text)
2. `AGENTS.md`, `README.md`, `mise.toml`, `bb.edn`, `scripts/last_minute/coding_challenge_4/checks/*` (Babashka doc/public-safety checks)
3. Slice S0: `deps.edn`, `build.clj`, `.clj-kondo/*`, `test_runner.clj`, `purity_contract_test.clj`, `checks/engine.clj`
4. Slice S1: `normalize_test.clj` + `core/domain.clj`, `core/normalize.clj`
5. Slice S2: `temporal_and_data_test.clj` + `core/temporal.clj`, `shell/data.clj`
6. Slices S3–S4: `pricing_and_precedence_test.clj` + `core/routes.clj`, `core/pricing.clj`
7. Slices S5–S6: `routes_dispatch_and_compat_test.clj` + `core/stores.clj`, `core/dispatch.clj`
8. Slice S7: `cli_and_flush_test.clj` + `shell/stream.clj`, `shell/cli.clj`, `run.sh`, `checks/worked_examples.clj`
9. Slice S8: `checks/load_bench.clj` (1M OpenJDK 25.0.2 + Python oracle acceptance)
10. Post-baseline extension demo: `ext_capacity_hold_and_http_test.clj` + `ext/capacity_hold.clj`, `ext/http_server.clj`

## Cold-read fixes (from `$TMPDIR/cc4-cold-read/confusions.toon`, 58 rows)
- **Fixed (37 owned rows):**
  - `L10`, `L59` (`GLOSSARY.md`): clarified standalone WAL helper scope vs volatile HTTP handlers; added `m/=>` schema declaration vs startup validation vs test instrumentation entry.
  - `L12`, `L58` (`core/normalize.clj`): documented signed 64-bit `Long` domain (`1..Long/MAX_VALUE`) on `parse-pos-whole`; clarified `parse-address` as raw 3-field projection.
  - `L13`, `L32`, `L33`, `L34` (`core/pricing.clj`): documented 64-bit `long` domain on `volumetric-weight-g`; added stage-contract progression comment above `evaluation-stages`; renamed `stage-price-and-capacity` to `stage-price-and-check-order-day-limit`; documented 2-arity vs 3-arity `route-resolver` ownership.
  - `L14`, `L40`, `L44`, `L46`, `L48`, `L49`, `L51`, `L62` (`ext/http_server.clj`): validated `/holds` `weight_g` with `norm/parse-pos-whole` (`400` on invalid) and strict `parse-vehicle` (`400` on unknown); extracted `swap-command!` with retry note; shared one `route-resolver` for stateless `/quote-preview`; added `effective_capacity_g` to `/hub-state`; printed live `(System/getProperty "java.version")` and `previews per hold+book pair` with ok-write counts in `run-demo!`.
  - `L16`, `L17`, `L41`, `L43`, `L45`, `L52` (`ext/capacity_hold.clj`): added positive-int weight guard (`:rejected-invalid-weight`); fixed repeated `:request-hold` on `:released` hold to return `:released`; documented monotone `now-epoch-s`, inert `:backfill-expired?` placeholder, stored vs response-only states, and standalone/no-fsync WAL helper scope.
  - `L18` (`scripts/.../checks/cli.clj`): replaced stale empty-`src/` help text with current runnable `bb` tasks.
  - `L25`, `L26`, `L38`, `L39` (`core/dispatch.clj`): replaced stale `CapacityStore`/`DedupStore`/`RouteResolver` docstring with `HubCapacityBook`/`SeenOrders`/closure; documented trace-off allocation boundary, linear slip-day scan, and `quote-orders-pure` test/reference role.
  - `L27`, `L28`, `L60` (`core/domain.clj`): explained generated vs checked constructors, `int?`/`^long` semantics, and unused `HubKey` vs vector map keys.
  - `L29`, `L61` (`shell/cli.clj`, `shell/data.clj`): documented `AssertionError` fatal-defect intent in `-main`; added eager `doall` inside `with-open` comment in `data.clj`.
  - `L31`, `L35`, `L36`, `L37` (`core/temporal.clj`, `core/routes.clj`, `core/dispatch_state.clj`, `.clj-kondo/config.edn`): documented convention-immutable arrays, per-resolver sequential vs concurrent-miss caching, caller-owned `remember-first!` precondition, and clock/I-O lint scope.
  - `L50`, `L56` (`README.md`): added `mise` prerequisite at first `./run.sh`, Mermaid execution/state diagram, 5-stop Java-to-Clojure source tour, and clarified `ext:demo` vs `ext-capacity-hold-and-http-test`.
  - `L53` (`test/.../ext_capacity_hold_and_http_test.clj`): added actual idempotent `:release-hold` + `400` invalid-weight/vehicle assertions and aligned namespace docstring.
- **Rejected / kept as-is (3 owned rows):**
  - `L12`/`L13` (code-change half: unbounded `BigInteger` weight/volume math) — rejected to protect 1M throughput; signed 64-bit `long` bounds documented instead.
  - `L25` (code-change half: duplicating fast/traced dispatch path) — rejected; 1M already runs in 9.39 s << 60 s, boundary documented instead.
  - `L47` (`ext/http_server.clj` full HTTP method/error middleware) — rejected for post-baseline JDK `HttpServer` demo; trusted-demo scope documented and real weight/vehicle `400` bugs fixed.
- **Forwarded to `cc4-adr` (18 ADR/experiment/extension rows):** `L7`, `L8`, `L9`, `L11`, `L15`, `L19`, `L20`, `L21`, `L22`, `L23`, `L24`, `L30`, `L42`, `L54`, `L55`, `L57`, `L63`, `L64`.

## Comment fixes (from `$TMPDIR/cc4-cold-read/comments-review.toon`, 74 findings)
- **Fixed (73 rows):**
  - `L3–L5`, `L47` (`core/dispatch.clj`): return-first docstrings for `make-wire-quote`, `make-stream-state`, `dispatch-order-with-trace!`; renamed private `find-pickup-day` to `find-and-book-pickup-day!` to mark booking mutation explicitly.
  - `L6–L9`, `L32–L34`, `L44–L46` (`core/pricing.clj`): return-first docstrings with caller preconditions and non-goals for `volumetric-weight-g`, `chargeable-weight-g`, `compute-base-fee`, `compute-fuel-surcharge`, `determine-lane`, `hub-name-for-day`, `daily-capacity-g`, `stage-route`, `evaluate-order`, plus 1-line `reduced` why-comment.
  - `L10`, `L43` (`core/normalize.clj`): `parse-order` malformed-date/ID failure boundary; intake-schema boundary comment.
  - `L11`, `L40` (`core/routes.clj`): symmetric non-negative graph contract and accurate mutable-vs-persistent-map wording on `shortest-route-km`.
  - `L12` (`shell/data.clj`): `load-rules` kg-to-g conversion and cross-file validation limits.
  - `L13–L14`, `L27–L29` (`shell/stream.clj`): docstrings for `read-json-line`, `write-quote-json`, `write-trace-json`, `process-stream-fast!`, `process-stream-traced!` (counts, blank lines, flush-before-trace ordering, caller-owned resources).
  - `L15–L20` (`core/dispatch_state.clj`): protocol docstrings (`HubCapacityBook`, `SeenOrders`), `deftype` boundary comments, and factory docstrings (`make-capacity-book`, `make-seen-orders`).
  - `L21`, `L41–L42` (`core/domain.clj`): docstrings on checked constructors (`money-vnd`, `weight-grams`, `distance-km`, `hub-key`), record unit/raw-constructor note, and Malli type-only schema note.
  - `L22` (`core/temporal.clj`): `BoardIndex` sorted/aligned array boundary comment.
  - `L23–L25`, `L35`, `L39` (`ext/capacity_hold.clj`): removed personal approval noise from `default-policy`; added docstrings to `empty-hub-state`, `confirmed-weight-g`, `active-held-weight-g`, `effective-cap-g`, and full `apply-command` contract.
  - `L26` (`shell/cli.clj`): added `parse-args` docstring.
  - `L30–L31`, `L36–L38` (`ext/http_server.clj`): fixed namespace dependency/freshness claims; added/tightened docstrings on `start-server!`, `stop-server!`, `run-demo!`, `-main`.
  - `L48–L54`, `L74` (`test/`): aligned `cli_and_flush_test.clj`, `routes_dispatch_and_compat_test.clj`, `temporal_and_data_test.clj`, `pricing_and_precedence_test.clj` docstrings/test names with actual assertions; added `-main` docstring in `test_runner.clj`.
  - `L55–L58`, `L60–L73` (`scripts/.../checks/`): updated `heading_links.clj` scope (`README.md`, `AGENTS.md`, `GLOSSARY.md`, `docs/**/*.md`), `doc_links.clj` substring/missing-docs behavior, `public_safe.clj` exclusions/redaction, `cli.clj` `--root` usage + scope, and added `main`/`run-*` docstrings across all 8 check namespaces.
  - `L75–L76` (`bb.edn`): updated `check:heading-links` and `ext:demo` `:doc` strings.
- **Rejected (1 row):**
  - `L59` (`scripts/.../checks/doc_links.clj:120`): kept existing `OK: ... spike-folder, and pre-registration checks.` stdout message to preserve output parity with the original `check-doc-links.sh` contract (substring behavior is now documented in `run-check`'s docstring).
