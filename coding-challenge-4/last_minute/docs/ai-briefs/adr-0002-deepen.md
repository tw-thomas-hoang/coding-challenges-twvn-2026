# Brief: ADR 0002 deepening and team profile

<!-- Scrubbed public copy of the brief given to the writing agent. -->

Operator input for the ADRs (team profile), then one deepening task.

Team profile: each member's day-to-day languages and familiarity, supplied by Thomas. The personal details stay out of this public copy; the brief asked the writer to label the profile "reported by the team".

Consequences to reflect:
- ADR 0001's Team fit column is too generic and partly wrong. Rewrite it from this profile: the JVM is shared ground for the team, so JVM tooling (JFR, Maven, Java interop, records) is a team strength. Keep "learning value" as a separate, honestly labelled driver.
- In ADR 0002, records and type-like constructors match both members' class-based habits. That is a familiarity driver, to be named as such, not as evidence.

Deepening task for ADR 0002 (do this after your current rescoring finishes):

Prototype what an experiment can settle, in a throwaway copy outside the team folder, and recommend an option from what you observe:
1. Profile the 2.03 s gap (5.85 s prototype vs 7.88 s refactored build, both byte-identical, SHA-256 `9d1266d6…a012`) with Java Flight Recorder or `clj-async-profiler` on the 100k slice. Attribute the gap: unit records, `:pre`/`:post` assertions, railway steps, Malli, or other. Report allocation and CPU shares, not only totals.
2. Build the hot path three ways: plain maps, Malli-checked maps with namespaced keys, unit records. Same output bytes for all three (check the SHA-256). Measure with `criterium` on the hot functions and one 1M run each; state run counts and spread.
3. Time one live rule change (for example the fuel surcharge cap) under each option, as in experiment E07, and count the edits and failed tests along the way.

Write each result as a new experiment file in `docs/experiments/` with the fixed sections.

Then revise 0002:
- Add a "Decision drivers" list that labels each driver as evidence, judgement or taste. Taste and familiarity are allowed and must be named as such: the team's class-based language habits are legitimate familiarity drivers.
- Add a "Revisit when" line with a concrete, measurable trigger for superseding 0002.
- Add one Y-statement summary at the top ("In the context of …, facing …, we decided for … and neglected …, to achieve …, accepting that …"), with an honest "accepting that" clause.
- Add to ADR 0008 how supersession works: a new ADR, the old status set to "Superseded by 00NN", the old decision text kept unchanged.

Leave for Thomas and Grace, as questions, not decisions: which option they would both rather read and edit under time pressure, and how much runtime they would trade for that. Score every changed file with `w-thomas-score --reader team-in-public` and do one plain-language proofreading pass. No commits, no edits outside `last_minute/`.
