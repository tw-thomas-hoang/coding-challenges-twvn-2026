# 0004: Contracts in a codebase that agents edit

- Status: Proposed, 2026-12-07
- Drivers: `ai-edits-code`, `data-folder-is-truth`, `exact-numbers` ([drivers](../drivers.md))

## Decision

We validate the supplied data files at startup and keep cheap unit assertions in the delivered engine. In development, we run schema, lint, reflection, mutation and oracle checks. We use the guide, guard, sensor and check vocabulary below to separate a rule's intent from the mechanism that judges compliance.

Required correctness checks and the 60-second load run can block submission. Profiles and prose reviews advise. The command list below remains proposed for the restart; it does not change an existing gate. A control's category alone does not decide when the team must run it.

## Context

Developers and coding agents both edit this codebase, including under the 10-minute live-change clock. That mix creates two failure modes that pull in opposite directions. If we rely on prose rules in `AGENTS.md`, a fresh agent can follow the spirit of the prompt while quietly calling `LocalDate/now` or passing grams where money belongs. If we turn every measurement (profilers, prose linters, and full load runs) into a blocking gate, fast edits bog down in noise. We need a clear line between advice that steers an author, constraints that bound the solution, measurements that inform us, and checks that fail the build.

## Vocabulary: direction and judgment

To keep those roles apart, we use the four-part vocabulary reported from Chris Ford's *Agentic Engineering at Scale* (O'Reilly Early Release, chapter indexed as “Spec-Driven Development”; the early-release chapter numbering, title, and reported Figure 2-1 remain unverified against the original text or image).

The model asks two practical questions about any control: does it act before code is written or after, and does it merely inform the author or judge compliance?

| Direction | Descriptive: supplies information | Normative: states a constraint or judges compliance |
| --- | --- | --- |
| Feedforward, before generation | **Guide:** domain vocabulary, rationale and examples that help the author choose | **Guard:** a requirement, contract or schema that narrows the acceptable solution space |
| Feedback, after generation | **Sensor:** a profile, trace or inspection that reveals what the result does | **Check:** a test, linter or assertion that judges the result against a criterion |

In that reported model, guards and checks together form a **specification**: what the solution must satisfy and how we test it. For our repo, each normative control should name the concrete defect it rules out. Writing a guard in an ADR never enforces itself, and even a runnable check may cover only a slice of the rule.

Birgitta Böckeler's public article [Harness engineering for coding agent users](https://martinfowler.com/articles/harness-engineering.html), sections “Feedforward and Feedback” and “Computational vs Inferential” (passages checked), grounds the feedforward/feedback split (calling those broader buckets guides and sensors) and separates deterministic computation from inferential judgment. We use the reported Ford refinement to split descriptive from normative inside each direction, without claiming to have invented guard or check ourselves.

Notice that "before" and "after" refer to code generation, not runtime execution. A linter gives feedback on generated code even when it runs before the unit tests; a schema guides an author who reads it and acts as a check when validation runs; startup validation checks supplied data rather than proving malformed files cannot exist.

That split also keeps profilers and prose reviews advisory. Turning a sensor into a blocking check requires an explicit pass/fail threshold and a clear moment to run it. Böckeler's “Timing: Keep quality left” distributes controls by cost, speed, and criticality, which is why we separate a fast correctness loop, offline checks, and the 60-second load run, even though we have not timed each individual check command yet.

## Options

The controls below do not replace each other. The question is which combination to require. We compare three combinations.

| Combination | Catches | Misses | Cost |
| --- | --- | --- | --- |
| `prose-and-targeted-tests` | What the tests name | Anything no test covers. Prose drifts from code | None at run time |
| `always-on-schema-checks` | Wrong argument shapes in production | Nothing extra in the tests | `1.18x` on 100,000 orders with Malli instrumentation on (`517.3 ms` vs `436.7 ms`, warmed spike, observed; [cost benchmark](../experiments/domain-values-cost-under-three-percent.md)) |
| `startup-schemas-test-schemas-runtime-assertions` (proposed) | Malformed data files at startup. Wrong shapes in tests. Wrong-unit arguments in tests and the CLI | Wrong data that has a valid shape. Any run with assertions off | Records and assertions added `+2.4%` on the warmed spike ([ADR 0002](0002-domain-values.md)). Duplicate upkeep: a function carries a precondition and a schema |

## Controls

| Control | Kind | Stops (tested) | Does not stop | Evidence |
| --- | --- | --- | --- | --- |
| `prose-guides` (`AGENTS.md`, ADRs) | Guide | Nothing alone | Anything | none |
| `checked-values` ([ADR 0002](0002-domain-values.md)) | Check, in tests and the CLI | A wrong-unit argument in the seeded trial | Plain-integer arithmetic inside a function. Runs with `*assert*` off | [Mix-up trial](../experiments/domain-values-catch-unit-mixup.md) |
| `startup-schemas` (Malli) | Check, at startup | A missing or malformed data file | A valid file with wrong values | The spike reported about `1.4 ms` to load the seven files; validation time is unverified ([parallel pricing gain](../experiments/parallel-pricing-gain.md)) |
| `function-schemas` (`m/=>`, test runner only) | Check | A wrong argument or return shape in tests | Production calls, by design | [Cost benchmark](../experiments/domain-values-cost-under-three-percent.md) |
| `purity-hook` (`clj-kondo`) | Check, before tests | Clock calls (`LocalDate/now`, `Instant/now`, `System/currentTimeMillis`, `System/nanoTime`), `slurp`, `spit`, `println`, `prn` and `clojure.java.io` in core namespaces (opened: spike config) | Calls made indirectly. The spike caught all five seeded violations, and `:discouraged-var` rules alone caught three (reported) | [Spike folder](../../dev/spikes/clock-free-core-check/) |
| `reflection-failures` | Check | Unresolved Java interop in core, as compiler warnings turned into failures | A clock or I/O call reached indirectly | The prototype's `scripts/check.sh` fails on a reflection warning (opened) |
| `mutation-score` | Check, offline | On 12 seeded faults, boundary tests caught 11, property tests caught 7, and together they caught all 12 (reported) | Faults outside the seeded 12. The score is not a coverage measure | [Spike folder](../../dev/spikes/mutation-score-check/) |
| `oracle-diff` | Check, offline | A disagreement between our engine and the independent Python oracle | An ambiguity in the brief that both engines share | [Independent oracle agrees](../experiments/independent-oracle-agrees.md) |

The mutation and clock-hook counts remain reported results without experiment records. Their broader coverage and run cost are unverified.

## Rules

1. Keep `AGENTS.md` and ADRs focused on the relevant choice, rationale and constraints. Their descriptive passages act as guides; their requirements act as guards. Point to the runnable checks where those exist, without implying that every prose rule is enforced.
2. Validate all seven data files at startup (`shell.data/load-rules`, opened). Malli schemas validate the six JSON files (`fees.json`, `provinces.json`, `regions.json`, `fuel-prices.json`, `capacity.json`, `roads.json`). Explicit checks validate `mapping.csv` for its exact six-column header, at least one non-blank row, and one shared `effective_from` date parsed as `LocalDate`. Cross-file semantic promises from the brief (such as every province in `provinces.json` appearing in `regions.json`, or unique board dates) remain brief-assumed invariants rather than schema checks.
3. Instrument `m/=>` schemas in the test runner only, and remove the instrumentation afterwards.
4. Keep Clojure's `*assert*` on in the delivered build, so `:pre` and `:post` checks run in tests and in the CLI.
5. Keep the fast engine checks, documentation checks, and offline acceptance checks distinct (`bb.edn`, opened). Today, `bb check` (alias `bb check:docs`) runs documentation-link and heading-anchor checks only. Engine verification runs via `bb check:engine` (`clj-kondo` purity hook, Clojure tests with Malli `m/=>` instrumentation, and reflection warnings as failures) and `bb test:worked-examples` (all 19 blocks / 22 orders through `./run.sh`). The offline 1,000,000-order acceptance benchmark and Python oracle diff run via `bb bench:load --with-oracle`. Combining the purity hook, instrumented tests, worked examples, and a determinism check into one default command remains a proposed goal (modeled on the earlier `scripts/check.sh`), not an active gate. Run the mutation check after a pricing formula changes. Whether the oracle joins a combined default command is an open question.
6. The 60-second load run is a separate required command. The prototype's `scripts/load-bench.sh` fails on a wrong line count or at 60.0 s or more (opened).
7. The example `fees.json` hides surcharge rounding bugs, because every sample base fee is a multiple of 1,000. Keep synthetic tests with non-round fees.
8. Use the existing Clojure linter for static checks. We did not compare other syntax-tree tools.

## Consequences

Each control names its target defects and limits. Run the short correctness checks during edits. Run the full load check before submission. Per-control durations are unmeasured.

A function carries both `:pre`/`:post` assertions and an `m/=>` schema. A changed arity without a changed schema fails at once in instrumented tests (`:malli.core/invalid-arity`; [mix-up trial](../experiments/domain-values-catch-unit-mixup.md)). Authors update both together.

The distinction also makes gaps visible. The independent oracle can find disagreements, but shared misunderstandings of the brief remain possible. The mutation trial tests sensitivity to 12 chosen faults, not the whole space of pricing errors. A profile can explain where a measured run spent time, but cannot by itself establish that another workload meets the load budget. The specification is useful when its limits remain readable alongside its passing results.

## How to undo

Remove `malli.instrument/instrument!` from the test runner to drop the function-schema checks. Removing the `clj-kondo` hook deletes one config entry and one 10-line hook file. Setting `*assert*` to `false` removes the production unit check of [ADR 0002](0002-domain-values.md). Replace that check first, and then verify that the wrong-unit probe still fails.

## Revisit when

- Matched runs show that assertions threaten the 60-second budget. Stripping all 11 `:pre`/`:post` maps stayed within noise on the earlier refactor (`8.05 s` vs `7.88 s`, [Java Flight Recorder (JFR) attribution](../experiments/refactor-gap-jfr-attribution.md)).
- The mutation campaign becomes too slow for the work it guards.
- A new kind of change slips past every control above.

## Open questions

- Should the differential oracle stay an offline command, or join the default check command?

## Scratchpads

- [02e_promises.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02e_promises.clj)
