# 0002: Domain values for money, weight, distance, and hubs

- Status: Accepted, 2026-12-08
- Drivers: `exact-numbers`, `check-order`, `live-rule-change`, `ai-edits-code` ([drivers](../drivers.md))

## Decision

We choose checked value records over namespaced maps for money (`MoneyVnd`), weight (`WeightGrams`) and distance (`DistanceKm`), plus a named record for hubs (`HubKey`) (confirmed by the team, 2026-12-08). The checks stop an accidental unit mix-up with a clear error. In the warmed spike, the design took 2.4% longer than plain maps on 1,000,000 in-memory lines (observed).

Three rules follow:

1. Use checked constructors (`weight-grams`, `money-vnd`, `distance-km`, `hub-key`) with `:pre`/`:post` unit checks, and test-only Malli function schemas.
2. Use a vector `[slot hub-name day]` as the key of the capacity map. In the profiled version, a `HubKey` record as map key allocated sequences during equality checks; the vector avoids that comparison.
3. Keep invalid measurements as failure values (`nil` weight, `:dims/invalid`) after intake parsing. Keep valid weight above signed long distinct as `:weight/above-long-range`, and retain positive integer dimensions exactly through the largest value that could produce bounded volumetric grams. Larger valid dimensions use the smallest value that forces oversized volumetric grams. The brief fixes the order of input checks (section 2.2, step 5), so the range marker reaches `TOO_HEAVY` only after earlier input, mapping and route checks. An oversized dimension can yield a bounded weight after division by five; exact volumetric arithmetic precedes conversion to a checked `WeightGrams`. The marker relies on the current loader's signed-long capacity grams.
4. Store non-negative whole VND in `MoneyVnd`. The field holds a boxed integer so a price can exceed signed long. Pricing promotes additions and multiplications on overflow, then applies the brief's rounding at each prescribed step. Keep the exact result through dispatch and write it as a JSON integer. The data loader still uses signed long for fee and fuel inputs.

## Context

Pricing an order mixes three different integer quantities in the same pipeline: parcel weight in grams (`weight_g`, `chargeable_g`), money in Vietnamese dong (VND) (`base`, `surcharge`, `total`, and fuel prices), and road distance in kilometres (`distance_km`). When a developer or coding agent edits a formula under a 10-minute demo clock, bare integers let those units slip across each other without a sound. In our seeded mistake probe, passing a `1,500 g` weight where `compute-total` expected a surcharge made the plain-map version add `35,000 + 1,500 = 36,500`, round half up to `37,000`, and emit a plausible-looking wrong quote ([cross-unit mix-up trial](../experiments/domain-values-catch-unit-mixup.md)).

At first, unit records looked too expensive. An earlier refactored build ran `2.57 s` slower than the plain-map prototype (`5.31 s` vs `7.88 s`, three interleaved rounds; a separate single-run comparison gave `2.03 s`, `5.85 s` vs `7.88 s` in [cold setup cost](../experiments/cold-setup-cost.md)). Yet profiling with Java Flight Recorder (JFR) cleared both assertions and record wrappers: stripping all 11 `:pre`/`:post` maps stayed inside run-to-run noise (`8.05 s` vs `7.88 s`), and record objects accounted for only `0.55%` of weighted allocation samples. Three targeted fixes (calling `LocalDate/parse` directly, switching the capacity-map key to a vector, and deduplicating before parsing) recovered `0.99 s`. The remaining `1.58 s` was not isolated directly (inferred by subtraction), with intermediate maps passed across 10 evaluation steps as the main suspect ([JFR attribution](../experiments/refactor-gap-jfr-attribution.md)).

## What the representation makes explicit

Plain maps remain a serious contender in Clojure because every generic map function works across orders, rules, and quotes alike. You can add a field without introducing another wrapper type, and namespaced keys add domain clarity while keeping that uniformity. Even when two implementations tie on speed, those are real advantages for maps.

Checked records put the unit boundary right in the function signature. Seeing `MoneyVnd` next to `WeightGrams` reminds the reader what each argument means before they touch a formula, while the constructor and `:pre`/`:post` check enforce that boundary at run time. Inside a checked function, arithmetic can still unpack plain integers. A developer who manually unwraps two integers can still mix them, so the guard sits at function calls rather than on every `+`.

Namespaced keywords handle a separate job: finite states and rejection markers like `:dims/invalid` get distinct internal names without a record type per category, converting to the brief's strings at the JSON edge. They clarify intent, though a keyword alone does not stop a wrong unit from entering a calculation.

That boundary check comes with maintenance cost, not just allocation. Changing a function signature can touch a constructor or predicate, a precondition, a test schema, and callers together, as the live-change trial showed. Records also need unpacking inside formulas and conversion at the JSON boundary. Namespaced maps trim some of that ceremony, while keeping schemas test-only leaves production calls less guarded.

Clojure practice books frame this tension from both sides. Ben Vandgrift and Alex Miller (*Clojure Applied: From Practice to Practitioner*, The Pragmatic Bookshelf, 2015, chapter “Model Your Domain”, NotebookLM-reported, chapter not verified) recommend `defrecord` as a first choice for domain entities because records document expected fields, expose a concrete type, and support primitive field hints (`^long`). They advise wrapping raw factory functions (`->MoneyVnd`, `map->MoneyVnd`) behind custom constructors, and they model `Money` itself as a `defrecord`. Michael Fogus and Chris Houser (*The Joy of Clojure*, Second Edition, Manning Publications, 2014, chapter “Combining data and code”, NotebookLM-reported, chapter not verified) likewise recommend wrapping record constructors in custom factory functions with `:pre` preconditions when you need a dedicated type and primitive storage.

Both books also argue against records where plain maps fit better. Vandgrift and Miller (chapters “Model Your Domain” and “Collect and Organize Your Data”, NotebookLM-reported, chapter not verified) warn that requiring records at public boundaries over-constrains callers, that static configuration should stay plain maps, and that records cannot be invoked as functions. Fogus and Houser (chapter “Combining data and code”, NotebookLM-reported, chapter not verified) advise starting with plain maps because new classes can behave like “islands” outside generic literal data, records are never equal (`=`) to equivalent plain maps, and `dissoc` on a declared field silently returns a plain map.

So the choice is selective rather than dogmatic: put checked records at the few internal pricing boundaries where silent math errors hurt most (`MoneyVnd`, `WeightGrams`, `DistanceKm`), convert to plain maps at the JSON edge, and keep a plain vector key where hot `HashMap` lookups need fast equality. The profiling numbers justify splitting the readable domain value from the hot-path lookup key.

## Options

Spike results on OpenJDK 21. Timings are the warmed spike on 1,000,000 in-memory lines, median of three interleaved rounds (observed).

| Option | 1,000,000 lines | Wrong-unit probe | Live-change trial (one trial each) | Evidence |
| --- | --- | --- | --- | --- |
| `plain-maps` | `4,668.9 ms` | Not caught: returned `37000` in tests and CLI | Two blocks of code changed. A fifth parameter needed the primitive type hints removed | [Cost benchmark](../experiments/domain-values-cost-under-three-percent.md), [mix-up trial](../experiments/domain-values-catch-unit-mixup.md) |
| `malli-namespaced-maps` | `4,800.4 ms` (`+2.8%`). `1.18x` slower on 100,000 orders if Malli instrumentation is on | Tests: `ExceptionInfo`. CLI: a raw `NullPointerException`, found by accident | Three blocks changed, including the `m/=>` schema | same |
| `unit-records` | `4,781.7 ms` (`+2.4%`). `5,097.7 ms` if `HubKey` is the `HashMap` key | Tests: `ExceptionInfo`. CLI with assertions on: `AssertionError: Assert failed: (money? surcharge)` | Three blocks changed, including `:pre` and `m/=>` | [JFR attribution](../experiments/refactor-gap-jfr-attribution.md), same |

The two checked representations (`unit-records` with vector keys and `malli-namespaced-maps`) differ by `18.7 ms` and their ranges overlap (`4,790.7` to `4,794.4 ms`), so we treat their speed as a tie. Plain maps are `112.8 ms` faster than `unit-records`.

Plain maps avoid wrappers and keep JSON conversion direct, but the tested form did not check units. A plain map with explicit runtime checks is a plausible fourth option; we did not measure it.

We weigh three things:

- Evidence: the records add `+112.8 ms` (`+2.4%`) over plain maps on the warmed spike, and the wrong-unit probe fails with a domain message.
- Judgement: agents and rushed humans edit pricing formulas during the demo. One extra code block per signature change costs less than a silent wrong quote.
- Taste: the team reports that named values are familiar and expects them to be easier to edit. We did not measure readability.

## Consequences

- In the warmed OpenJDK 21 spike (in-memory lines, eager routes, dedup-before-parse), `unit-records` took `4.78 s` for 1,000,000 lines ([cost benchmark](../experiments/domain-values-cost-under-three-percent.md)). On the delivered `last_minute/` CLI (OpenJDK 25.0.2, `flush-per-line`, lazy route cache, parse-before-dedup), 1,000,000 orders ran in `9.39 s` (README baseline, reported) and `9.94 s` in the cold-read audit (`bb bench:load --with-oracle`, reported).
- We declare `HubKey` in `core.domain` per this record, while `core.dispatch-state` uses `[slot hub-name day]` vector keys at runtime (`core.domain`, opened).
- The CLI unit check depends on `*assert*` staying enabled. If `*assert*` is false, the seeded wrong-unit call is no longer caught. When a checked unit precondition fails, `shell.cli` catches `Exception` only and intentionally lets `AssertionError` terminate the process as an internal programming defect rather than emitting a rejected quote (`shell.cli`, opened).
- Adding a unit means updating its constructor, boundary checks and test schemas.

## How to undo

Replace the four constructors with plain `long` pass-throughs or with `malli-namespaced-maps`. Migrate constructors, consumers, predicates and schemas together. Then compare the output on the load file and on the rejection cases. An earlier spike matched output bytes across the three variants on one load file; broader parity is unverified.

## Revisit when

- A matched run with a plain-map baseline shows the records cost more than 5% on 1,000,000 orders. This is the threshold of the cost experiment. Use paired runs with assertions on and off, because a profile alone cannot give causal timing.
- The team adds more than 3 unit types. This is a team heuristic about constructor effort, not a measurement.
