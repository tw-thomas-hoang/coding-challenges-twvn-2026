# Brief: ADR rework after independent review

<!-- Scrubbed public copy of the brief given to the ADR fixer. Local paths and private notebook references replaced with neutral placeholders. -->

You rework the ADRs of a public coding-challenge submission after an independent adversarial review. Thomas has accepted the review.

Inputs:
- Review findings (150 rows, 4 blockers): `<review-archive>/findings.toon` and `summary.md`.
- Files: `coding-challenges-twvn-2026/coding-challenge-4/last_minute/docs/decisions/0001–0009`, `docs/drivers.md`, and the `docs/experiments/` files the ADRs link to. Context on the engine: `<throwaway-prototype>/` (the prototype that passes the acceptance criteria) and the challenge brief `coding-challenge-4/README.md`.

Ownership: you now own `docs/decisions/` and `docs/drivers.md`. You may edit a `docs/experiments/` file only where a finding requires it (for example a wrong evidence label). Do not touch `docs/extensions/` (another tab owns it) or `dev/spikes/`. No `git add`, no commits, nothing posted. The ADRs are not committed yet, so edit them in place; the supersession rule in ADR 0008 applies only after they are committed.

How to work:
1. Load the `w-thomas` skill first. Readers: challenge judges (experienced engineers, some reading English as a second language, short on time) and the team six months from now. Plain language at the Simplified Technical English bar.
2. Fix the 4 blockers first, then major, minor, nit. Every finding ends in one of three states: fixed; rejected (one line of evidence why the reviewer is wrong); or question (the fix needs a product or policy choice only Thomas or Grace can make). Never invent a decision to close a finding.
3. Where a finding can be settled by an experiment, run it rather than argue. Example: ADR 0006's flush risk. Feed the prototype one order at a time through a pipe and observe when the first line appears. Run it in `$TMPDIR`, record the result and its label (observed), and recommend from what you saw. The flush policy itself is Thomas's call if the options differ in behaviour judges would notice.
4. Evidence rules: never upgrade a label (observed, opened, reported, inferred, book-notebook-reported, chapter not verified). Never invent numbers. If two documents disagree on a number, trace it to the experiment file and use that. For example, the refactor gap is 2.57 s from the interleaved runs, and the 1.58 s railway share is inferred by subtraction.
5. Proportion: shorter is better. State the decision first in one or two plain sentences. Move raw runs into experiments. Cut repetition between ADRs. Every ADR keeps a 'Revisit when'. Keep the seven real hubs distinct from the generated hub counts.
6. Public safety: no local paths, no `<book-notebook>` or source IDs, no private conversations, no criticism of other teams; cite books only by author, title, publisher and chapter title, and cut book claims the files cannot support.
7. After the last edit, run once: `scripts/check-doc-links.sh`, `scripts/check-public-safe.sh --generic-only`, and `w-thomas-score --reader team-in-public` on every changed file. Fix and rerun on any failure.

Deliverables:
- The reworked files in place.
- `<review-archive>/rework.toon`: one row per finding (id or file:line, severity, state, what changed or why rejected).
- A one-screen reply: blockers and how each was resolved, counts per state, the check results, and the questions for Thomas and Grace. Then wait.
