# Brief: Session context for the planner

<!-- Scrubbed public copy of the context the coordinator passed to the planner before the test-first build. -->

Thomas talked to you directly by mistake; that is fine. His decisions in your tab stand. Below is context from the coordinator session that your plan should account for. Record it in plan.md where it changes the plan; do not start Slice S0 until Thomas says go.

## Ownership and process
- ADRs, experiments, drivers and extension prose belong to cc4-adr (agy Neon). If a decision of Thomas's changes an ADR (for example ADR 0001: the 60-second budget counts quoting after the one-time `./run.sh --setup-only`; ADR 0002: value records chosen; ADR 0006: delivery may include HTTP or gRPC), write a short note to cc4-adr with `herdr agent prompt cc4-adr "..."`, confirm it was delivered (a busy agy tab queues prompts; check its transcript), and do not edit ADRs yourself. README.md and AGENTS.md are yours.
- No commits, staging or hooks until Thomas asks. When commits come: real test-first history (judges score the TDD bonus from commits; never fake or backdate red runs); spike folders are committed together with the experiment file that explains them, in the order the spikes ran; ADRs land in their final text.
- Namespace root `last-minute.coding-challenge-4`. All scripts in Babashka. Never name the prototype folder in README.md or AGENTS.md.
- Thomas dictates by speech-to-text: read generously, state your reading and confidence (you did this well).

## Scope and the timebox
- Priority rule (Thomas): clear every acceptance criterion and the 1M-under-60-s run first, then explore.
- Thomas now approves all extensions. Treat that as: they are in the plan, sequenced after the baseline slices, and they must not change the judged `./run.sh` stdin/stdout contract or its byte-identical output. Past judging (challenge 3) deducted a point for "complexity out of proportion to the brief, with a measurable correctness cost", and challenge 2 deducted for out-of-scope infrastructure; documented future proposals earned full marks. So each extension slice needs its own acceptance check and must leave the baseline suites green.
- Business policies for the extensions (hold length, overbooking, lock duration and expiry, which fuel board applies after cut-off, honour vs re-quote on late corrections, waiver threshold, paid vs open map data) are still Thomas's and Grace's to choose unless an extension page records a choice. Approving the extensions is not choosing these. Read the "What real products do" sections in docs/extensions/ for evidence, and list the open policy choices as owner questions in the plan; do not invent defaults.
- Organisers' answer on delivery: reported by Thomas, not in writing that we have seen: "choose anything convenient; they are open-minded." Your challenge stands as advice: keep `./run.sh` as the judged baseline; an HTTP or gRPC server is an extension layer.
- Why a server at all (Thomas's earlier reasoning): to model capacity holds under concurrent requests (two shops racing for the last room on a hub-day), to load-test with a read/write ratio as a parameter (for example 1:1, 10:1, 100:1 quote previews per booking), and to test freshness of reads against the single writer. Plan those suites around those questions, not around the framework.

## Design facts already settled in this session
- The core never reads the clock. A hold's expiry is data compared with the request's own time; no TTL, no sweeper, no Redis. One atom per hub when only that hub changes; refs in one dosync when hub and duplicate store change together; no agent for request/response. Durability, where claimed, is an append-only log replayed through the same pure functions.
- Developers own every rule in Git and deploy often. Plain EDN tables are the default; the small DSL is an open taste question pending a matched readability test with an outside reader (Grace or another vendor's model). Rule-engine and statechart libraries were 62x to 95x slower in the prototypes.
- The Python oracle exists for differential correctness (an engine written independently from the brief, 0 parsed-JSON diffs on 1M), not for performance. Keep it as the offline check.
- Load-set facts (observed earlier): 1,000,000 lines, 950,116 unique ids, 49,884 duplicates, 805,174 slipped orders, at most 6 slip days. Real hubs: 7 (4 motorbike: Ho Chi Minh, Dong Nai, Ha Noi, Da Nang; 3 truck). Synthetic hub counts in experiments are separate.
- Known risk in the old engine: output flushed only after the last input line, so a judge piping one order at a time saw nothing; and quote keys came out in hash order, not the brief's order. Your plan already covers both (per-line flush, §2.7 key order). Keep them.
- JDK choice: use what jvm-version-choice and ADR 0001 currently record; do not rely on memory. Cold setup measured 81.6 s on JDK 21 (downloads dominate); a clean JDK 25 bootstrap was 61.68 s (observed by the rework agent). These sit outside the 60-second quoting budget per Thomas's ADR 0001 reading.

## Public text rules
- No local paths, notebook or source IDs, private conversations (including Grace's remarks), or criticism of other teams. Books cited by author, title, publisher and chapter only. Evidence labels never upgraded.

## Your next step
Update plan.md and coverage.tsv for the points above (extension slices after baseline, with acceptance checks and owner questions; server suites framed by the race, read/write-ratio and freshness questions). Send the ADR notes to cc4-adr. Score plan.md with w-thomas-score --reader thomas-in-chat. Report what changed and stop; wait for Thomas's go before S0.
