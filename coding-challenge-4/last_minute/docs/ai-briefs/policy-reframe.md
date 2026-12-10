# Brief: Policy reframe and rule-representation prototypes

<!-- Scrubbed public copy of the brief given to the research and prototyping agent. -->

Reframe before designing (from Thomas). Scope: `capacity-hold`, `price-lock-window`, `pickup-cutoff`, `capacity-calendar`, `late-board-correction`.

1. Classify each policy's shape and justify it in one line: state machine (hold lifecycle: requested, held, booked, expired, released), decision table (price lock, cut-off, calendar), or a case for a rule engine (only if rules change often, chain, or are edited by non-developers). Treat the brief's sections 2.2–2.5 as an existing decision table and extract it row by row as the baseline.
2. Write the test list first, at four levels, before choosing any representation:
   - example rows (Example Mapping: rules, examples, open questions);
   - transition and rule coverage (every transition, guard, rule row);
   - properties: a hold never over-allocates a hub; expiry depends only on the request's own time, never the clock; replay is byte-identical; with holds disabled, the 1M output matches SHA-256 `9d1266d6…a012`;
   - one scale scenario: the 11.11 sale with holds enabled.
3. Prototype the same policies in 2–3 representations, in `$TMPDIR` only: plain functions over EDN tables; transitions as data run by a small interpreter (a data DSL); and one library candidate (`clara-rules`, O'Doyle Rules, `clj-statecharts` or Fulcro statecharts; verify each is maintained before use). Make each pass the test list. Record which tests were hardest to express in each representation.
4. Measure: tests passing, transition and rule coverage, time and lines to add one new rule (rehearsed as in E07), per-order cost on the 100k slice, and a cold-read check: can a reader predict 10 example outcomes from the rule table or DSL alone.
5. Carry these constraints: expiry is data compared with the request's time (no TTL, no sweeper, no clock); atom per hub when one hub changes, refs in one `dosync` when hub and duplicate store change together, no agent for request/response; persistence is an append-only event log replayed through the same pure functions.

Recommend a representation per policy from what you observed. Leave to Thomas and Grace, as questions: whether non-developers will ever edit rules, how much DSL taste is worth, and the business policies themselves (hold length, honour or re-quote on late corrections).

Write results into the matching `docs/extensions/` files; prototypes stay in `$TMPDIR`. Label evidence; score with `w-thomas-score --reader team-in-public`; no commits.
