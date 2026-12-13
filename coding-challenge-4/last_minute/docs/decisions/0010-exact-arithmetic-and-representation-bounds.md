# 0010: Exact arithmetic and representation bounds

- Status: Accepted, 2026-12-13
- Supersedes [0002](0002-domain-values.md)
- Startup-schema consequence superseded by [0011](0011-floor-capacity-at-the-booking-boundary.md)
- Drivers: `exact-numbers`, `check-order`, `data-folder-is-truth`, `arrival-order` ([drivers](../drivers.md))

## Decision

Keep checked value records and the vector key `[slot hub-name day]` for hub capacity. Quoted grams, capacity grams and final route kilometres fit in signed 64-bit integers. Intermediate sums and products can grow. Give `MoneyVnd` a boxed integer field so pricing can return an exact amount above `Long/MAX_VALUE` in the existing JSON integer format.

## Context

An order can be valid even when its measurements exceed the capacity representation. A fuel surcharge can fit in signed long even when the product used to calculate it exceeds that range. A shortest route can fit even when a detour exceeds it. Narrowing an intermediate value can therefore abort an otherwise valid quote or change which rejection the engine returns. [Brief §§2.2–2.5 and 2.7](../../../README.md) govern the calculation, rejection order and output.

## Rules

- **Measurement validity.** Keep invalid weight as `nil` and invalid dimensions as `:dims/invalid`. A positive whole weight above `Long/MAX_VALUE` uses `:weight/above-long-range`. Earlier input, mapping and route checks still run before the order-day `TOO_HEAVY` check. [CLI measurement regressions](../../test/last_minute/coding_challenge_4/cli_and_flush_test.clj) cover precedence, duplicate replay and continuity in both trace modes.
- **Volume.** Keep each valid dimension exact through `5 × Long/MAX_VALUE` centimetres. Store larger dimensions as `5 × Long/MAX_VALUE + 1`. With the other two dimensions at least 1 cm, even the smallest value beyond the bound forces `ceil(L × W × H / 5)` above signed long. Use a promoting product and quotient plus remainder before the signed-long check. The [volume and precedence tests](../../test/last_minute/coding_challenge_4/pricing_and_precedence_test.clj) exercise exact volume and oversized valid input. [ADR 0005](0005-libraries-chosen-by-experiment.md) owns token parsing.
- **Money.** Calculate started weight blocks, the capped and floored fuel surcharge, and the half-up total at the brief’s prescribed rounding steps. Promote arithmetic when needed. Keep the exact amount in the checked `MoneyVnd` record through dispatch and JSON output. Configured fee and fuel values retain their signed-long input bounds. See the [CLI money regressions](../../test/last_minute/coding_challenge_4/cli_and_flush_test.clj).
- **Dispatch and routing.** The streaming and pure dispatch paths compare an incoming parcel with `capacity − used` before adding it to the hub capacity book. A successful check proves the booked sum fits. Dijkstra orders exact candidate distances and converts only the winning distance to signed long. An oversized winning distance still fails at quote time. The [dispatch and routing regressions](../../test/last_minute/coding_challenge_4/routes_dispatch_and_compat_test.clj) cover a large booking that must slip and a representable route beside an oversized detour.

## Consequences

Startup schemas stay the same. Money and route arithmetic can allocate larger integers for exceptional values. The earlier record-versus-map timings belong to [ADR 0002](0002-domain-values.md). The [candidate verification](../reproduce.md#candidate-verification) measures the full engine without isolating the cost of the numeric changes. Capacity conversion, final route distance and calendar bounds remain subject to the [documented limits](../../README.md#documented-contract-and-demo-limitations).

## Revisit when

Revisit the representation if the upper bound on capacity grams changes. The measurement markers depend on that bound. Any replacement must preserve exact money output, rejection precedence and representable routes beside oversized detours. Run the linked regressions, public worked examples and the canonical load check before replacing the representation. The [AI collaboration record](../working-with-ai.md#graces-requirements-and-correctness-review) links each regression to its failing test and passing implementation.
