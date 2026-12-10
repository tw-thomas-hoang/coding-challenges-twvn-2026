# Brief: Fixture and test-suite planning

<!-- Scrubbed public copy of the planning brief, plus Thomas's correction that every check be written in Babashka. -->

Thomas's request: after cc4-controls finishes establishing AGENTS.md and controls, the SAME agent becomes a planner with the context of the previous prototype and this discussion, and plans the next test fixture suites for everything. Finish phase one's edits and verification, report its result, then begin this read-only planning phase. Do not interrupt phase-one verification. Keep the current Neon/low settings.

## Discussion context and decisions
- The working prototype is coding-challenge-4/last-minute_thomas-grace/. Thomas reports it has cleared the challenge acceptance criteria; do not rerun the full slow workload merely to confirm that report. The from-scratch rebuild is last_minute/, namespace last-minute.coding-challenge-4 (directories last_minute/coding_challenge_4).
- Rebuilding/porting and writing engine tests are deliberately on hold pending exploration. This phase PLANS tests and fixtures, not writes src/, test/, fixture datasets or commits. An existing prototype is evidence, not the specification. Trace expected outcomes to the raw challenge brief and input data; flag ambiguous policy for an owner.
- Prototype rounds help internalize requirements. Some spikes are tests of ideas. Pair spike code with the experiment/idea explaining it when organizing later commits. No invented intermediate ADRs, backdated work or fake red/green evidence. Test-first rebuild must actually be test-first. Commit order is not yet finalized; no commits authorized for this task.
- Baseline first: every acceptance criterion and 1M-under-60-second requirement, then exploration. Judges' machine concerns should not dominate design; delivery/runtime assumptions must be explicit. Runtime experiments and current ADRs, not remembered JVM versions, govern the current proposal.
- Developers own policies in Git and can deploy often. No non-developer authoring requirement. Compare rules as EDN tables, a small DSL/interpreter, external policy snapshot and rule/statechart libraries fairly. Select technology from testable domain needs, not from liking a DSL or library.
- The important extension ideas: capacity holds; real geometry/road access and vehicle-dependent routing; Vietnamese address normalization (deterministic/JVM NLP/Python bridge options); price locks; promise accuracy; pickup cut-offs; hub capacity calendars; late fuel-board corrections with valid time and recorded time. These remain proposals, not baseline submission requirements. Keep their candidate suites separate and conditional on adoption.
- Think in primitives first: state transitions, decision tables, explicit time, atomic state changes and durable-log/replay semantics. No automatic Kafka/Redis/database choice. In-memory concurrency primitives do not by themselves provide durability. Clock-free baseline takes created_at; future live services need an explicitly agreed time model, including ordering/late events, rather than silently treating request time as monotonic or introducing a hidden wall clock.
- Product decisions remain with Thomas/Grace. Research real-product practice supplies evidence, ranges/outliers and an owner question, not chosen business policy. Check the latest market research in extension pages before listing previously open questions as unresolved.
- Measured prototype comparison is not end-to-end delivery proof. Disabled-policy full-load parity does not establish enabled-policy performance. Same-model blind reads are not human readability evidence or an independent judge, and the table/DSL reading trials used different cases. Need matched cases and an outside reader.
- Editorial policy: preserve substantive discussion and checked book citations; do not force repeated paragraph shapes, cut rationale to pass a scorer, or upgrade NotebookLM claims. Neon ADR writer owns docs prose; cc4-ext explored policies/lint tools; fixer restored discussion/citations. Do not overwrite their files.
- Publication checks use a private denylist outside the repository. Generic-only scans are partial. Never print private patterns or matching secrets. No hook/global gate edits without Thomas's approval.

## Read before planning
Resolve all paths from coding-challenges-twvn-2026/coding-challenge-4/:
1. Raw README.md challenge contract and its referenced supplied data/fixtures; preserve exact validation precedence, output semantics, and required invocation.
2. Prototype last-minute_thomas-grace/: its README, build manifests, code, actual test files, existing fixtures, check/benchmark scripts and AI transparency material. Use scoped jg for behavior discovery, exact symbol search for known names, and available LSP for code references. Find tests of callers when returned/printed output matters. Do not copy implementation behavior into expected values without checking the contract.
3. last_minute/AGENTS.md you just established; docs/drivers.md; all current docs/decisions/; relevant docs/experiments/ and dev/spikes/ (including independent oracle, temporal lookup, clock-free/mutation checks, rule-representation and JVM/locking experiments).
4. docs/extensions/README.md and all proposal pages, including the latest business-policy research and actual evidence limits. Distinguish proposed policies from choices already made.
5. Ask cc4-adr and cc4-ext only for unresolved context not present in their files. Their agents can be reached with herdr agent prompt. Do not wait idly for optional answers or re-run their experiments. A file actively being edited is a moving source; note the version/time you read and record pending dependencies.

## Plan deliverable
Write outside the repository: $TMPDIR/cc4-fixture-plan/plan.md and coverage.tsv. No engine edits or new permanent docs during planning.

Start with a short inventory of existing test coverage and genuine gaps, citing actual source/test paths and exact contract sections. Give every challenge acceptance criterion a row: requirement, expected result source, smallest fixture, test level, existing coverage, planned coverage, execution command when established, and any unresolved question/owner. 'Everything' means no omitted acceptance criteria or critical caller/output behavior, not every imagined feature.

Design fixtures before technology. Cover unit rules and boundary tables; address/era/dated-board boundaries; arithmetic/rounding/dimensions; path selection and unreachable/tie cases per the contract; hub assignment and slip calendars; duplicates and state ownership; ordered JSONL output and when a line becomes visible; actual CLI setup/delivery/error handling per the contract; deterministic replay; and the single targeted performance acceptance procedure. Derive the precise list by reading the brief, not this starter list. Distinguish parsed JSON equality from byte equality, line order, JSON member order and flushing. Treat the known prototype end-of-stream flush risk as reported, inspect its code, and do not silently bless it as desired behavior.

Separate:
- baseline mandatory suites for the rebuild;
- architectural checks/sensors that already exist or need a narrow missing fixture;
- exploratory policy suites, only if a named extension is accepted (state transitions, decision priority/fallback, time travel, stale/duplicate/concurrent requests, replay under a policy version, and crash/ack recovery where durability is claimed).

Use examples, table-driven boundaries, property/model-based tests, differential oracle checks and fault tests only where each catches a plausible consumer-visible bug. Name what each misses. No tautologies, wiring/source-text tests or assertions on incidental prose/implementation. Reuse useful existing fixtures; small seeded synthetic generators for uncertain boundaries; no copying the full 1M dataset into fixtures. Exact expected results need an independent derivation or worked contract example. Specify deterministic seeds, isolation, cleanup and the smallest commands; avoid whole-suite/full-load runs during development when narrower checks answer the question.

Give a dependency-aware sequence for genuine test-first implementation, with the smallest red/green slices and acceptance evidence per slice. Don't claim a red run occurred before it occurs. Tie each slice to the domain choice it informs; do not prescribe ref/atom/DSL/store before the relevant invariant and tests establish the need. Mark estimates as estimates.

Finish with an outside-verification plan: what the brief's examples, independent oracle, model properties, real CLI observations, targeted benchmarks and Thomas/Grace judgments can establish and cannot. Product/taste questions cannot be answered by a benchmark; leave those explicit. Check the plan for completeness against the raw contract, not only the prototype's tests. No tests/checks run during this read-only phase except a writing score of the plan if needed; do not rerun the baseline load.

Report the plan paths, biggest existing gaps, first implementation slice, pending exploration dependencies and owner questions. Do not implement the plan or commit. Completion of the planning phase is the stopping point; Thomas decides what to build next.

## Correction from Thomas (applies to phase one)
The check scripts should be Babashka, not bash plus embedded Python. Port scripts/check-doc-links.sh and scripts/check-public-safe.sh to Babashka (bb) tasks with identical behaviour and exit codes, wire them through a bb.edn task entry point, then delete the old shell/Python versions. Prove parity on the same seeded inputs before deleting. Any new check is Babashka too.
