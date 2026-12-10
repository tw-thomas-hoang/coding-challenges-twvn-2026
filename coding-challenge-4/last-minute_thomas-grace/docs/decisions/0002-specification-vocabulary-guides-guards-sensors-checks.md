# 0002: Specification vocabulary: guides, guards, sensors and checks

- Status: proposed, 2026-11-27
- Proposed by: Thomas and Grace

## Context

Both humans and coding agents edit code and documentation in this repository. Without a shared vocabulary, prose advice gets mistaken for enforcement, and advisory profilers get mixed into blocking build steps. Inside a 6 to 8 hour timebox plus a 10-minute live rule change, every control must declare whether it steers work beforehand or evaluates work afterwards, and whether it describes or rules something out.

So we adopt Chris Ford's four-part taxonomy from *Agentic Engineering at Scale* (O'Reilly Early Release, chapter 2, Figure 2-1), which builds on Birgitta Böckeler's feedforward-versus-feedback model in ["Harness engineering for coding agent users"](https://martinfowler.com/articles/harness-engineering.html). The two axes are **direction** (feedforward before action, feedback after action) and **stance** (descriptive context versus normative rule):

- **Guides** (feedforward + descriptive): explain context and conventions to improve the first attempt.
- **Guards** (feedforward + normative): constrain structure, dependencies or input shapes before code runs.
- **Sensors** (feedback + descriptive): measure or inspect outputs after work without blocking.
- **Checks** (feedback + normative): fail loudly with a non-zero exit code when a rule is violated.

Together, **Specifications = Guards + Checks**. A specification earns its place by what it rules out.

## Decision

Every tool and artefact in this team folder maps to one of the four roles. Every **guard** and every **check** below states the exact failure class it rules out.

### Guides (feedforward + descriptive)

- Repo-local `AGENTS.md` (short, public-safe, linking `../README.md` instead of copying the brief): orients coding agents on Clojure architecture, Test-Driven Development (TDD) slice rules and verification commands.
- The usage text inside `run.sh` and README architecture sections document defaults, trade-offs and the 20,000,000-order scale model.
- Our traceability file (`docs/ac-traceability.md`) maps each acceptance criterion to its code, tests and current honest status.

### Guards (feedforward + normative)

| Guard | What it rules out |
| --- | --- |
| Accepted ADRs under `docs/decisions/` | Re-opening settled runtime, persistence or boundary choices during implementation or agent runs. |
| Pinned `mise.toml` (`java`, `clojure`, `clj-kondo`) | Version drift across Thomas's machine, Grace's machine and the judge's machine. |
| `metosin/malli` (`0.20.3`) startup schemas on the 7 data files | Silent startup with missing columns, misspelled keys or malformed fees, boards, mappings or roads. |
| Strict `.gitignore` (`.idea/`, `*.iml`, `.mise/`, `.cpcache/`, `target/`) | Committed editor leftovers, local caches and build binaries in the submission PR. |
| `delivery.core.*` versus `delivery.shell.*` namespace split | Mixing pure pricing/temporal rules with stdin/stdout streaming or file I/O. |

### Sensors (feedback + descriptive)

- Performance profiling (dev-only) uses Java Flight Recorder (Java proposal 328), `clj-async-profiler` (`1.9.0`) and `criterium` (`0.4.6`) to measure CPU, allocation pressure and function timings on small slices without gating unit-test runs.
- Visual and semantic review uses Read-Eval-Print Loop (REPL) `(reductions ...)` inspection, optional Clerk notebook renders during demos, and peer or separate-context model review to surface design clarity and reasoning gaps. Inferential reviews stay descriptive sensors, never normative checks.
- For prose linting, we omit Vale (`v3.x`, Assess on the November 2026 Radar: pattern matches miss weak reasoning and depend largely on one maintainer) and we do not commit personal local prose tools that teammates or judges cannot run.

### Checks (feedback + normative)

| Check | Tool and scope | What it rules out |
| --- | --- | --- |
| Core purity check | `clj-kondo` (`v2026.10.26`) with `:discouraged-namespace` (`clojure.java.io`), `:discouraged-var` (`slurp`, `spit`, `println`, `prn`) and a small `:analyze-call` hook for `LocalDate/now`, `Instant/now`, `System/currentTimeMillis` and `System/nanoTime` in `delivery.core.*` | Wall-clock reads, stdout contamination, file I/O, unused bindings and arity bugs in core namespaces (plain `:discouraged-var` alone does not catch Java static calls, so the hook closes that gap). |
| Reflection check | `(set! *warn-on-reflection* true)` promoted to failure in build/test | Silent dynamic reflection on hot-path Java interop (`BigDecimal`, `Normalizer`, `LocalDate`, `Arrays/binarySearch`). |
| Hand-synthesized boundary tests | `clojure.test` unit tests on pure functions plus end-to-end `./run.sh` checks | Error-precedence inversions, half-even versus half-up rounding ties, exact boundary dates, pre-merger hub-slip failures and duplicate capacity leaks. |
| Metamorphic and differential property checks | `org.clojure/test.check` (`1.1.3`) with fixed seed in the default test command (random seeds in dev), using synthetic fees and dates | Example-data blind spots (such as non-round fees exposing surcharge floor bugs), backward-compatibility violations and drift between the fast engine and a minimal pure reference model. |
| Golden approval and determinism check | Single command running `examples/worked-examples.json` plus a two-run byte-identical stdout check through `./run.sh` | Serialization regressions (float prints such as `36000.0`, missing keys, field order drift) and non-deterministic output ordering. |
| Demo script check | Automated `demo_test` executing the scripted non-happy-path walkthrough | Broken Demo Day commands or happy-path-only drift before presentation. |
| Pre-deadline load and hygiene check | `./run.sh load/data < load/orders-1m.jsonl` under 60 seconds, plus link and stray-print sweep | Throughput regressions, heap exhaustion, dead README links and debug `println` leftovers. |

We omit `ast-grep` from default checks because built-in `ast-grep` has no Clojure grammar and requires compiling a custom Tree-sitter shared library across platforms, whereas `clj-kondo` parses Clojure natively and runs custom hooks in milliseconds.

## Consequences

- Every guard and check states the exact defect class it rules out, cutting ceremony and making gaps obvious during review.
- Both hand-synthesized boundary tests and `test.check` metamorphic properties stay in the default test command because each catches mutants the other misses.
- Keeping every declared tool runnable on both teammates' machines and the judge's machine prevents unverifiable README claims.
- Separating fast checks (milliseconds to a few seconds) from the pre-deadline 1,000,000-order check protects iteration speed during the 10-minute live rule change.

## Open questions

- **Ford vocabulary adoption.** Do Thomas and Grace adopt Ford's exact four terms (`guide`, `guard`, `sensor`, `check`) across `AGENTS.md` and task scripts, or prefer a shorter pair?
- **Pinning `clj-kondo` in `mise.toml`.** Adding `clj-kondo` to ADR 0001's `mise.toml` makes the purity check runnable on every machine, at the cost of one extra small binary download on first setup.

## How to undo

Remove this record and collapse task scripts back to plain `lint`, `test` and `perf` targets. Adopting Vale or a custom `ast-grep` grammar later needs only new config files and touches no engine code.
