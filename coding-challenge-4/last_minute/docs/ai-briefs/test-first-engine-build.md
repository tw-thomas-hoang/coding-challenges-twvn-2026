# Brief: Test-first engine build (S0 to S8 and the capacity-hold extension)

<!-- Scrubbed public copy of the build brief. It was sent with /poteto-mode while Thomas was away from the keyboard. -->

Thomas is hands-free (AFK) and says: "surprise me". You have his go to build. Run autonomously until done; do not stop to ask. Replies caveman-lite.

Goal: rebuild the quote engine in last_minute/ test-first, following $TMPDIR/cc4-fixture-plan/plan.md (slices S0 to S8), then the approved extensions in the plan's order, each as a separate slice. Surprise = a working, tested engine plus at least one extension demo he can run, with honest evidence.

Hard stops (no mode overrides):
- No git add, commit, push, tag or hook. No posting anywhere. No secrets printed.
- Never edit ADRs, experiments, drivers or extension prose; send ADR-affecting notes to cc4-adr and confirm delivery. Never edit or name the prototype folder in README.md or AGENTS.md (read it only as evidence).
- Never read the system clock in the core. Data folder is the system of record.

How to work:
- Real TDD: each slice starts with a failing test you actually run, then the code. Keep a per-slice journal in $TMPDIR/cc4-build-journal.md (slice, red command and output line, green command and output line, files). Thomas will commit later slice by slice from it; never claim a red run you did not observe.
- Expected values come from the brief and its worked examples, not from the prototype's output. Ambiguity: pick the reading the brief supports best, record it in the journal as an open question, move on.
- Per slice, run only that slice's tests plus bb check:docs if docs changed. Run the 1M load acceptance once, at the end of S8. All scripts in Babashka; tools pinned in last_minute/mise.toml per ADR 0001.
- Extensions: after S8 is green. They must not change ./run.sh output (the 1M SHA-256 must stay identical with extensions off). Business policies are delegated to you for this build: pick the market norm from the extension pages' "What real products do" sections, keep it reversible (one EDN table row), and record each choice in the journal as "delegated default, Thomas to confirm". Prefer depth on one or two extensions (capacity-hold with a small HTTP server and a race/load test is the strongest demo) over shallow coverage of all.
- Keep scope proportionate: the judged submission is the baseline; extensions sit behind a separate command.

When done: update README.md (how to run the engine, the tests and the extension demo) and AGENTS.md; run bb test:checks, bb check:docs, bb check:public-safe-generic, the engine test suite once, and w-thomas-score on changed prose. Final report: what works, the exact commands and results, the delegated policy choices, open questions, and the commit-order suggestion from the journal. Then stop.
