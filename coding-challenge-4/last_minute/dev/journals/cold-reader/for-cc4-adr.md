# Batched cold-read findings for `cc4-adr` (18 rows)

Source: `$TMPDIR/cc4-cold-read/confusions.toon` (GPT-6.1 Sol cold-read audit, 2026-12-10). `cc4-adr` was not active in `herdr agent list` during delivery; none of the files below were edited by `cc4-controls`.

- **ADR 0001 (`L8`, `L47`):** Reconcile the isolated-bootstrap promise with actual `run.sh` (requires preinstalled `mise`; bare `run.sh` does not run `mise install`, `--setup-only` does).
- **ADR 0002 (`L44`, `L56`):** Line 44: say "two checked representations" instead of "two fastest medians"; Line 56: add current OpenJDK 25.0.2 baseline timing (`9.39 s` / `9.94 s`) with artifact/runtime identity.
- **ADR 0003 (`L45`):** Code uses a flat 8-stage vector (`evaluation-stages`) in `core.pricing` rather than multimethods `resolve-addresses`/`choose-vehicle`/`hub-key-for-day`.
- **ADR 0004 (`L63`, `L66`):** Line 63: distinguish 6 JSON Malli schemas from custom `mapping.csv` checks; Line 66: separate proposed default check from current `bb check` (docs), `bb check:engine`, and `bb test:worked-examples`.
- **ADR 0005 (`L41`):** `deps.edn` now exists and dates call `LocalDate/parse` directly (not `jt/local-date`).
- **ADR 0006 (`L84`, `L86`):** Line 84: reconcile eager all-pairs route claim with current lazy `ConcurrentHashMap` cache in `core.routes`; Line 86: link current byte-identical SHA-256 parity with Python oracle (`320e51cf...`).
- **ADR 0007 (`L16`):** Label `204,900` orders/s as historical spike and `231.5` orders/s as daily average separately from burst-tail latency targets.
- **`docs/experiments/domain-values-cost-under-three-percent.md` (`L21`):** Keep shared-shell conditions (eager routes, dedup-before-parse) beside the `2.4%` headline vs current CLI.
- **`docs/experiments/refactor-gap-jfr-attribution.md` (`L37`):** Label the 4 distinct memory quantities (cumulative allocation, RSS, retained bytes/ID, trace output bytes).
- **`docs/experiments/board-lookup-binary-search.md` (`L40`):** Align verdict with ADR 0003 ("speed tie; horizon decides" instead of "won cleanly").
- **`docs/extensions/README.md` (`L3`) & `capacity-hold.md` (`L3`, `L54`, `L70`, `L94`):** Replace absolute "none in `src/`/`test/`" with baseline vs optional `ext/` demo boundary; reconcile `capacity-hold` lifecycle and atom-map state with `ext.capacity-hold`; replace obsolete `delivery.core.trace` pointer with `core.dispatch` + `shell.stream`.
