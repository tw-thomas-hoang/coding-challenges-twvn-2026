# Working in `last_minute/`

The `last_minute/` directory holds the coding challenge 4 rebuild under namespace root `last-minute.coding-challenge-4`. Human readers (judges and teammates) should start with [README.md](README.md).

## Build status and edit boundaries

The baseline engine (`core.*` and `shell.*`) and its test suite (`test/last_minute/coding_challenge_4/`) are implemented and verified on OpenJDK 25.0.2 (`mise.toml`, `deps.edn`, `build.clj`, `run.sh`, `bb.edn`). Post-baseline extension demos live in `src/last_minute/coding_challenge_4/ext/` behind separate `bb ext:*` commands and must never change `./run.sh` stdin/stdout output.

- Run `./run.sh --setup-only` before timed runs so toolchain downloads and uberjar compilation stay outside the 60-second quoting budget ([ADR 0001](docs/decisions/0001-language-runtime-and-delivery.md)).
- Keep temporary logs, briefs, and test fixtures in `$TMPDIR`, never in this repository.
- Index documents name areas and link by topic. Leave counts and fast-changing lists to the command that prints them (`bb check:index-counts`).
- Keep private denylist patterns outside the repository. Never commit secrets, personal paths, or private identifiers in code or docs.

## Where to find decisions and evidence

Follow only the record that governs your task:

- [GLOSSARY.md](GLOSSARY.md): read for the ubiquitous delivery-domain terms (`shop`, `depot`, `hub`, `board`, `hub capacity book`, `seen orders`, `capacity hold`) so code and docs stay consistent.
- [Architectural drivers](docs/drivers.md): read first for the challenge forces (`load-budget`, `data-folder-is-truth`, `exact-numbers`, `check-order`, `arrival-order`) and the evidence-label definitions (`observed`, `opened`, `reported`, `inferred`, `judgement`, `passages checked`, `chapter not verified`).
- [ADR 0001: Language, runtime, and delivery](docs/decisions/0001-language-runtime-and-delivery.md): follow for Clojure on OpenJDK 25.0.2 and the `./run.sh --setup-only` bootstrap boundary.
- [ADR 0010: Exact arithmetic and representation bounds](docs/decisions/0010-exact-arithmetic-and-representation-bounds.md) governs checked values, numeric limits and rejection order. [ADR 0002](docs/decisions/0002-domain-values.md) records the original choice of checked values.
- [ADR 0011: Floor capacity at the whole-gram booking boundary](docs/decisions/0011-floor-capacity-at-the-booking-boundary.md) governs decimal capacity decoding and the signed-long bound.
- [ADR 0003: Dated data and board lookup](docs/decisions/0003-dated-data-and-board-lookup.md): follow for data-folder ownership (all seven judge files are the source of truth; no hardcoded data values) and the single `board-on-or-before` lookup.
- [ADR 0004: Contracts for agent-edited code](docs/decisions/0004-contracts-for-agent-edited-code.md): follow for runtime assertions, Malli schemas, the clock-free purity hook, and the guide/guard/sensor/check split.
- [ADR 0005: Libraries chosen by experiment](docs/decisions/0005-libraries-chosen-by-experiment.md) explains Jackson order token parsing, Jsonista, `java.time.LocalDate`, Malli and `data.csv`.
- [ADR 0006: One writer and ordered output](docs/decisions/0006-one-writer-and-ordered-output.md): follow for arrival-order processing, single-writer dedup and capacity state, brief section 2.7 key order, and per-line stdout flushing.
- [ADR 0007: From 1,000,000 to 20,000,000 orders](docs/decisions/0007-from-1m-to-20m-orders.md): follow for the scale-question answer; the submitted engine stays single-process.
- [ADR 0008: Linking decisions, experiments, and scratchpads](docs/decisions/0008-linking-decisions-experiments-and-scratchpads.md): follow before editing docs for two-way ADR-experiment links, pre-registration honesty, and publication-scan rules.
- [ADR 0009: Where business rules live](docs/decisions/0009-where-business-rules-live.md): follow when comparing Extensible Data Notation (EDN) policy tables against external rule engines for post-submission extensions.
- [Post-baseline extensions and future proposals](docs/extensions/README.md): follow for the built post-baseline extensions, unbuilt future proposals, and day-one boundaries.
- [Experiment records](docs/experiments/) and [runnable spikes](dev/spikes/): follow when verifying a number, workload, or benchmark cited by an ADR. Spikes are tests of ideas and belong beside their explaining experiment records.

## Core architectural guards

Every guard below is a normative requirement for the engine and its docs:

- Load fees, boards, transition dates, and roads from the judge-supplied data folder ([ADR 0003](docs/decisions/0003-dated-data-and-board-lookup.md)). Never hardcode data-folder values in source code.
- Pass explicit dates from the order or pickup schedule rather than reading the system clock in `core.*` ([ADR 0003](docs/decisions/0003-dated-data-and-board-lookup.md), [ADR 0004](docs/decisions/0004-contracts-for-agent-edited-code.md)). Enforced by `.clj-kondo/hooks/purity.clj`.
- Parse JSON decimals without IEEE-754 float collapse, keep money and weight as whole numbers, and round only where the brief specifies ([ADR 0010](docs/decisions/0010-exact-arithmetic-and-representation-bounds.md), [ADR 0005](docs/decisions/0005-libraries-chosen-by-experiment.md)).
- Process orders in arrival order, keep one writer for first-seen deduplication and hub capacity, preserve brief section 2.7 JSON key order, and flush stdout after every quote line ([ADR 0006](docs/decisions/0006-one-writer-and-ordered-output.md)).
- Verify book or article claims against original passages, or keep their limited evidence label (`chapter not verified`, `reported`, `inferred`). Never fabricate test-driven development (TDD) or pre-registration history; if criteria were written after a run, state that plainly ([ADR 0008](docs/decisions/0008-linking-decisions-experiments-and-scratchpads.md)).
- Keep the repository public-safe: no employer names, private hosts, personal paths, or secrets in any file.
- **Free-text address extension:** a false `:auto` costs more than a missed match, so abstain (`:fallback`) when the tokens disagree or the parser is unsure. The 42-case `bb ext:address-eval` panel does not vary part order, case, Unicode form or delimiters. The abstention sensors in the [address tests](docs/extensions/address-nlp.md#current-behavior-entry-points-and-limits) do; extend them with every new conflict rule.
- **Clojure docstrings and comments (all `core/`, `shell/`, and `ext/` namespaces):** Follow `w-thomas` (`engineer-in-code` register) and idiomatic Clojure doc style (baselines: [domain.clj](src/last_minute/coding_challenge_4/core/domain.clj) and [temporal.clj](src/last_minute/coding_challenge_4/core/temporal.clj)). Lead docstrings with what the function returns or does, naming exact args, shapes, units, `nil` behavior, side effects, and caller obligations. Namespace docs explain ownership and boundaries, and shared data shapes live at their definitions instead of repeating in callers. Comments state non-obvious intent, invariants, or trade-offs without restating the code or making unmeasured runtime claims.
- **Tool and deployment proportionality ([Architectural drivers](docs/drivers.md)):** Apply two criteria to every tool or deployment choice: (1) pick the most primitive prebuilt tool that works for the task, pinned through `mise` with zero changes to the system toolchain; (2) verify that a top professional would trust it at 20,000,000 orders at peak without heavy operational burden. Past reviews penalized over-built tooling and out-of-scope infrastructure, so keep tooling proportional to the brief and label peak multipliers or requests-per-order ratios as `inferred` until measured.

## How controls work here

[ADR 0004](docs/decisions/0004-contracts-for-agent-edited-code.md) separates controls by direction and judgement so advice does not turn into ceremony:

- Guides help an author choose before writing (`AGENTS.md`, ADR context, examples).
- Guards state requirements that narrow acceptable solutions (ADR rules, schemas, contracts).
- Sensors measure or inspect after writing (`w-thomas-score`, profiles, human or independent review). Sensors are advisory.
- Checks judge against a pass/fail criterion and return an honest exit code (`bb check:engine`, `bb test:worked-examples`, `bb check:docs`, `bb check:public-safe`, `bb test:checks`).

Automated measurements and link checks have hard limits. Automated checks cannot prove that a citation matches its source, that reasoning is sound, or that navigation helps a reader. Treat `w-thomas-score` warnings as prompts to reread, never as orders to delete citations, flatten voice, force artificial symmetry, or shorten technical reasoning.

## Runnable controls available now

Run all Babashka tasks from `coding-challenges-twvn-2026/coding-challenge-4/last_minute/` via `mise exec -- bb <task>`. Task definitions live in [bb.edn](bb.edn) and implementations live under `scripts/last_minute/coding_challenge_4/checks/`.

| Command | Kind | What it checks | Known limits |
| --- | --- | --- | --- |
| `mise exec -- bb check:engine` | Check | `clj-kondo` clock/I/O purity lint plus Clojure test suite with Malli `m/=>` instrumentation and reflection guard | Does not run the 1M load benchmark |
| `mise exec -- bb test:worked-examples` | Check | All 19 blocks (22 orders) of `../examples/worked-examples.json` through `./run.sh` | Official worked cases only |
| `mise exec -- bb bench:load --with-oracle` | Check (offline) | 1,000,000-order `./run.sh` budget (`< 60.0 s`) and independent Python oracle diff | Offline acceptance run; keep out of inner dev loop |
| `mise exec -- bb ext:demo` | Demo / Check | Post-baseline `capacity-hold` HTTP server last-room race, `1:1`/`10:1`/`100:1` read/write ratios, and freshness | Extension layer only; never modifies `./run.sh` |
| `mise exec -- bb check` (or `bb check:docs`) | Check | `check:doc-links` and `check:heading-links` | Does not verify numbers, evidence labels, or publication safety |
| `mise exec -- bb check:index-counts` | Check | Decision ranges, heading-anchor counts and test counts in `README.md`, `AGENTS.md`, `GLOSSARY.md` and `docs/extensions/README.md` | Pattern-based; a count phrased another way passes |
| `mise exec -- bb check:public-safe` | Check | Generic local-path prefixes plus external private denylist (redacted to `file:line`) | Exits `2` if `$CC4_DENYLIST` or `$HOME/.config/cc4/denylist.txt` is missing |
| `mise exec -- bb check:public-safe-generic` | Check (partial) | Generic local-path prefixes only | Skips the private denylist; never report as a full safety pass |
| `mise exec -- bb test:checks` | Check | Seeded valid, broken, and secret-redaction fixtures in `$TMPDIR` | Tests script behaviour, not repo content |
| `w-thomas-score --reader <reader> <file>` | Sensor | Scores human-facing prose (`team-in-public` for repo docs) | Advisory; cannot judge citations or technical accuracy |

When you run any `bb check` task, exit `0` means passed, exit `1` means defects found, and exit `2` means bad arguments or missing required configuration. Git commit hooks, CI wiring, and promoting prose sensors to blockers remain unconfigured pending explicit maintainer approval.
