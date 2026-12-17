# 0005: Libraries chosen by experiment

- Status: Proposed, 2026-12-07
- Drivers: `exact-numbers`, `load-budget`, `live-rule-change`, `data-folder-is-truth` ([drivers](../drivers.md))

## Decision

The order reader uses Jackson’s token API to validate JSON number syntax and read the raw text of each measurement. [`core.normalize`](../../src/last_minute/coding_challenge_4/core/normalize.clj) checks positivity and integrality from the digits and decimal position. It constructs only the bounded value described in [ADR 0010](0010-exact-arithmetic-and-representation-bounds.md). Jsonista still reads structured address fields and startup JSON data, and writes quotes and traces.

We keep `java.time.LocalDate` for dates, Malli for validation and `org.clojure/data.csv` for `mapping.csv`. Test, profiling and demo dependencies stay behind build or development aliases. The brief fixes the CSV format, and we did not compare CSV readers.

The experiments below ran on Java Development Kit (JDK) 21. The numeric-token change is supported by a later CLI regression on the pinned JDK 25 delivery.

## Context

Picking Clojure libraries by habit creates silent hazards in this challenge. A JSON parser that defaults to binary floating point quietly rounds `1500.0000000000000001` to `1500`, turning a fractional weight that the brief rejects into a valid quote. Meanwhile, a heavy date wrapper or a custom Java build step can add seconds to the 1,000,000-order run or slow down the 10-minute live edit. So every runtime dependency has to earn its place against a concrete rule from the brief or a measured timing difference.

## Convenience, compatibility and change cost

The original parser comparison chose Jsonista’s exact-decimal mode. Apache Fory’s custom codec passed its 11-case matrix and ran faster, with five Java classes and a `javac` build step to maintain. A later regression exposed a separate failure: expanding a compact exponent could abort the stream before the next order. The token reader uses Jackson through the existing Jsonista dependency and avoids materializing an integer proportional to the exponent’s magnitude. Holding the input line and scanning the token still consume resources. [`shell.stream`](../../src/last_minute/coding_challenge_4/shell/stream.clj) raises Jackson’s numeric-length and nesting-depth limits to `Integer/MAX_VALUE`. Its string-length limit still applies. The [CLI regression](../../test/last_minute/coding_challenge_4/cli_and_flush_test.clj) shows the stream continuing after extreme numeric tokens.

Date libraries present a similar trade-off. A wrapper like `clojure.java-time` offers one ergonomic API across date operations, yet calling its dynamic conversion on every order date cost `0.55 s` and `2.43 GB` of sampled allocations. So we call `LocalDate/parse` and `.plusDays` directly on the hot path behind thin helpers in `core.temporal`, while leaving non-hot helpers open if a real need appears rather than banning the library outright.

Two Clojure books back up how we handle interop, type hints, and lazy I/O at these boundaries. Michael Fogus and Chris Houser (*The Joy of Clojure*, Second Edition, Manning Publications, 2014, chapter “Performance”, reported, chapter not verified) state the Rule of Type Hinting: write correct code first, then turn on `(set! *warn-on-reflection* true)` and add class type hints (`^String`, `^LocalDate`, `^BufferedReader`) to remove runtime reflection on hot Java calls. They distinguish class type hints from `^long` primitive coercion, which can overflow during arithmetic. ADR 0010 records where the engine promotes numbers. Ben Vandgrift and Alex Miller (*Clojure Applied: From Practice to Practitioner*, The Pragmatic Bookshelf, 2015, chapter “Model Your Domain”, reported, chapter not verified) add the counterpoint that wrapping Java constructors in Clojure functions keeps interop and type hints out of callers' way. Wrapping `LocalDate/parse` inside `core.temporal/parse-date` follows that boundary.

Both books also flag why `shell.data/load-mapping` realizes `csv/read-csv` eagerly with `doall` inside `with-open`. Fogus and Houser (chapters “Being lazy and set in your ways” and “Mutation and concurrency”, reported, chapter not verified) warn that returning an unrealized lazy sequence from `with-open` fails with `IOException: Stream closed` once the reader closes. Vandgrift and Miller (chapter “Processing Sequential Data”, reported, chapter not verified) note the same lifetime advantage for eager transformations (`into`, `transduce`) when you must know exactly when a resource can be discarded, while avoiding lazy-sequence caching overhead.

For validation, Malli lets the team express startup file schemas and test-only function instrumentation in one data-driven language. Hand-written validators could stay tiny for seven files, and `clojure.spec.alpha` is another viable Clojure option; we did not benchmark either one, so choosing Malli rests on schema reuse and team judgement rather than a proven speed ranking.

Finally, keeping profilers, interactive viewers, and benchmark harnesses under development aliases keeps the delivered jar lean. Putting a tool under an alias is still only intent until the build script constructs the runtime basis cleanly without aliases.

## Options

| Area | Chosen | Alternatives | Basis | Experiment |
| --- | --- | --- | --- | --- |
| JSON, historical comparison | [`metosin/jsonista`](https://github.com/metosin/jsonista) `1.0.2` with `:bigdecimals true` | [`charred`](https://github.com/cnuernber/charred) `1.043`; [Apache Fory JSON](https://fory.apache.org/blog/fory_json_fastest_java_json_framework/) `1.7.3` | Jsonista and Charred (`:bigdec true`) both passed the 10-case whole-number matrix. Reported 100,000-order medians: Jsonista `459.0 ms`, Charred `601.1 ms` (24% less time). Default Fory failed the matrix. A custom Fory codec passed 11 of 11 cases and ran `358.8 ms` against `445.4 ms` for Jsonista in a separate paired run. That is about `0.87 s` at 1,000,000 orders (extrapolated, inferred). It needs 5 Java classes and a `javac` step. Adding an input field can mean updating those classes (edit time unverified). Fory packaging into the jar was not tested | [JSON keeps exact decimals](../experiments/json-keeps-exact-decimals.md) |
| Dates | `java.time.LocalDate` with `LocalDate/parse` and `.plusDays` | `clojure.java-time` on the hot path; raw date strings | Replacing `(jt/local-date date-str)` with `LocalDate/parse` cut the earlier Java Development Kit (JDK) 21 spike's median by `0.55 s` on 1,000,000 orders (ablation, observed). The profiler sampled about `2.43 GB` of weighted allocations in the wrapper. Strings sort, but they cannot add days | [Java Flight Recorder (JFR) attribution](../experiments/refactor-gap-jfr-attribution.md) |
| Validation | [`metosin/malli`](https://github.com/metosin/malli) `0.20.3` | `clojure.spec.alpha`; hand-written startup validators | We chose Malli to reuse one schema for file validation and test instrumentation (judgement). Spec and custom validators were not compared. In the profile, Malli took `0.1%` of sampled allocations on 1,000,000 orders and `0.0%` in the stream (startup only) | [JFR attribution](../experiments/refactor-gap-jfr-attribution.md) |

Historical profiles reported that string writing, name-matching regexes, map creation and keyword lookups dominated. They attributed roughly 80% of runtime to work outside the parser.

## Rules

1. The required runtime dependencies are pinned in `last_minute/deps.edn` (opened): `org.clojure/clojure` `1.12.7`, `metosin/jsonista` `1.0.2`, `metosin/malli` `0.20.3`, and `org.clojure/data.csv` `1.1.0`.
2. Use direct `java.time` calls on the hot path (`core.temporal/parse-date` calls `LocalDate/parse` directly, opened; `clojure.java-time` is not a dependency in `deps.edn`). Keep development-only tools (`org.clojure/test.check` `1.1.3` under `:test`, `io.github.clojure/tools.build` `0.10.14` under `:build`) under aliases. The build script in `last_minute/build.clj` (opened) creates its basis with `(b/create-basis {:project "deps.edn"})` and no aliases, keeping alias dependencies out of `target/last-minute-engine.jar`.
3. Do not ship `core.async`. The sequential spike took `4.88 s` to `5.12 s` for 1,000,000 orders on JDK 21, well inside the budget ([parallel pricing gain](../experiments/parallel-pricing-gain.md)). Setup time is a separate matter ([ADR 0001](0001-language-runtime-and-delivery.md)).
4. Keep `(set! *warn-on-reflection* true)` enabled across `core.*` and `shell.*`, and verify reflection warnings as failures in `bb check:engine` ([ADR 0004](0004-contracts-for-agent-edited-code.md)).

## Consequences

- In the experiment's matrix of ten inputs, the exact-decimal modes of Jsonista and Charred classified all ten as the brief requires. The test covered fixed boundary cases, not every numeric path or file.
- A missing or malformed data file stops the run with an error (`shell.data/load-rules`, opened). Error text per file and field is generated by `malli.error/humanize` for the six JSON files and by explicit `ex-info` checks for `mapping.csv`.
- In the earlier prototype, `parse-date` called `jt/local-date` for every order (opened). The delivered `last_minute/` engine calls `LocalDate/parse` directly in `core.temporal/parse-date` (opened), capturing that `0.55 s` saving.

## How to undo

JSON reading and writing sit behind two functions in the stream namespace. To swap a parser, keep those two functions and rerun three checks first: the numeric boundary cases, a byte comparison of quote lines, and the streaming benchmark. Native Java code such as Fory also changes the build.

## Revisit when

- The pinned parser fails a new exactness case.
- Profiling shows that parsing threatens the 60-second budget.
- A candidate preserves the current reader’s numeric classification and quote output with a simpler build and edit path. The Fory codec would need a timed packaging and live-edit trial first.

## Scratchpads

- [00_preflight.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/00_preflight.clj)

