---
aliases: [e03, e03b]
category: decision-driving
---

# Jsonista with bigdecimals keeps exact whole numbers without custom Java glue

## Pre-registration

- Question: Among `jsonista`, `charred`, and Apache Fory JSON, which parser enforces the brief's exact whole-number rule and runs fastest without slowing a 10-minute live edit?
- Hypothesis: Default IEEE-754 `Double` parsing silently accepts `1500.0000000000000001` as whole. Exact decimal parsing fixes correctness; `jsonista` runs faster than `charred`, while Apache Fory JSON will need custom Java Data Transfer Object (DTO) classes to keep exact decimals.
- Metric: Pass count on the 10-case and 11-case whole-number matrices, median 100,000-order wall clock (5 alternating runs), and build complexity (Java classes and compile steps).
- Decision rule: Reject any parser that fails exact whole-number checks by default unless it adds zero Java maintenance. Pick the fastest pure-Clojure exact parser.
- What would falsify it: Default `Double` passing `1500.0000000000000001`, `charred` beating `jsonista`, or Apache Fory JSON offering a single built-in exact-decimal switch without Java DTOs.
- Verdict: The tested Jsonista exact-decimal mode passed the boundary matrix and used 24% less elapsed time than Charred on 100,000 orders. The chosen mode avoids the custom Fory codec's 5 Java classes and extra compilation step.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported).
- Runtime and libraries: OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `metosin/jsonista` `1.0.2`, `com.cnuernber/charred` `1.043`, [Apache Fory JSON](https://fory.apache.org/blog/fory_json_fastest_java_json_framework/) `1.7.3` (observed in spike `deps.edn` and Java sources).
- Inputs: 10-case and 11-case whole-number matrices (`1500`, `1500.0`, `1.5`, `"1500"`, `true`, `null`, `0`, `-1`, `1e3`, `1500.0000000000000001`), plus `orders-100k.jsonl` (100,000 orders, 5 alternating runs after 2 warmups per pair).

## Command

```bash
cd dev/spikes/json-keeps-exact-decimals
clojure -M -m spike.e1-e2-e3
javac -d target/classes java/spike/fory/*.java
clojure -M:fory -m spike.e3b-fory
```

## Result

Whole-number matrix and 100,000-order full-engine medians across 5 alternating runs (reported; per-trial spread was not saved in the summary logs):

| Parser configuration | Exact-number matrix | 100,000-order median (5 runs) | Extra build and edit cost |
| --- | --- | ---: | --- |
| `jsonista` `1.0.2` (default `Double`) | Failed (`1500.0000000000000001` rounded to `1500`) | Not timed | None |
| `charred` `1.043` (`:bigdec true`) | 10/10 pass | 601.1 ms | None |
| `jsonista` `1.0.2` (`:bigdecimals true`) | 10/10 pass (11/11 in Fory pair) | 459.0 ms (`445.4 ms` in Fory pair) | None |
| Apache Fory JSON `1.7.3` (default `Object` / `JsonObject`) | Failed (`1500.0000000000000001` rounded to `1500`; no global `BigDecimal` toggle) | Not timed | Java DTOs |
| Apache Fory JSON `1.7.3` (`RawScalarCodec`) | 11/11 pass (`readNumberAsString` into `BigDecimal`) | 358.8 ms (byte-identical stdout) | 5 Java classes (68 lines), 34 lines Clojure interop, `javac`, Janino codegen |

The paired parser runs used 24% less elapsed time for Jsonista than Charred. In a separate pair, the custom Fory codec used 19% less time than Jsonista on 100,000 orders. A saving of about `0.87 s` at 1,000,000 orders is extrapolated (inferred). Adding an input field can require Java class edits; live-edit time and Fory jar packaging were not tested.

## What limits the number

Java Flight Recorder (JFR) profiles showed that string writing, address-normalization regexes, persistent-map creation, and keyword lookups dominate engine runtime rather than JSON parsing (reported). Replacing the JSON parser leaves roughly 80% of runtime untouched.

## Decision informed

Informs [ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md), which selects `metosin/jsonista` `1.0.2` with `:bigdecimals true` and rejects both `charred` and Apache Fory JSON.

## Reproduce

- Spike folder: [dev/spikes/json-keeps-exact-decimals/](../../dev/spikes/json-keeps-exact-decimals/) (`src/spike/e1_e2_e3.clj`, `src/spike/e3b_fory.clj`, `java/spike/fory/*.java`, `deps.edn`).
- Create `orders-100k.jsonl` from `coding-challenge-4/load/orders-1m.jsonl.gz` and run the commands in the Command section.
