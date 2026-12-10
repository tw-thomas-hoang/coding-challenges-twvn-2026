# Preserved agent activity records

These files preserve historical evidence, not instructions for the current source tree. Start with [Reproduce the AI work](../../docs/reproduce.md) for current commands and known gaps.

| Record | Original location | What the record preserves |
| --- | --- | --- |
| [Engine journal](cc4-build-journal.md) | `$TMPDIR/cc4-build-journal.md` | Slices S0–S8, the capacity-hold extension, observed red and green commands, and later review fixes |
| [Routing journal](cc4-routing-journal.md) | `$TMPDIR/cc4-routing-journal.md` | Slices 1–15, scope corrections, data migration, address evaluation, and promise tuning |
| [Fixture plan](fixture-planning/plan.md) and [coverage](fixture-planning/coverage.tsv) | `$TMPDIR/cc4-fixture-plan/` | The pre-build plan and acceptance-criterion traceability |
| [Cold-reader map](cold-reader/mental-map.md), [confusions](cold-reader/confusions.toon), [forwarded findings](cold-reader/for-cc4-adr.md), and [comment review](cold-reader/comments-review.toon) | `$TMPDIR/cc4-cold-read/` | The outside reader's observations and the findings sent to the documentation owner |
| [ADR findings](adr-review/findings.toon) and [summary](adr-review/summary.md) | `$TMPDIR/cc4-adr-review/` | The 150-row review and four original blockers |
| [ADR resolutions](adr-review/rework.toon) | `<review-archive>/adr-review-round1/rework.toon` | Fixed, rejected, and question dispositions, later amendments, and public book passage locators |

The copies replace personal filesystem prefixes with `<workspace>`, `$TMPDIR`, or `<home>`. Private identifier values become `<private-id>`. One quoted personal language-profile detail becomes `<team-profile detail removed>`. No outcome, test count, command, or output line in either build journal was rewritten. The journals already used portable paths.

Some source records include several successive reviews. Their dates and evidence labels remain historical. A reference to a temporary file does not mean that temporary file is required for a current check. No private NotebookLM exports, authentication files, binaries, or tool caches are included.

The original test-first failures cannot occur on the completed source tree. Read the recorded failure beside its passing run. Re-running a green check verifies the current behavior; a green check does not prove the historical order of edits. See the archived [engine brief](../../docs/ai-briefs/test-first-engine-build.md) and [routing brief](../../docs/ai-briefs/routing-extension-build.md) for what the agents were told.

For books, use the author, title, publisher, edition, and heading in the resolution log's `attribution_review` rows. A `passage-checked` label records what the original reviewer inspected. A corrector still needs lawful access to the cited book to verify the passage independently. NotebookLM answers are not reproducible evidence.
