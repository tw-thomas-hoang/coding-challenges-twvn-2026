# Agent briefs archive

The `docs/ai-briefs/` folder stores scrubbed public copies of the task briefs Thomas and the coordinator gave to agents during the rebuild. The challenge brief ([../../../README.md](../../../README.md)) asks teams to keep their assistant instruction files in the repository. Repo-level rules live in [`AGENTS.md`](../../AGENTS.md), and the narrative of how the team ran these briefs and checked their output lives in [Working with AI](../working-with-ai.md).

Each copy below keeps the original task, ownership boundaries, and verification rules. Scrubbing replaced local filesystem paths, private notebook or source identifiers, and personal remarks with neutral placeholders such as `<workspace>` and `<notebook-id>`.

For the evidence audit, archived journals, exact commands, inputs, expected results, and known gaps, use [Reproduce the AI work and experiments](../reproduce.md). Start there if you have no project or chat context.

## Briefs and what they produced

| Brief | What it asked the agent to do | Output or commit |
| --- | --- | --- |
| [adr-writer.md](adr-writer.md) | Write [drivers.md](../drivers.md), ADRs 0001–0008, and experiment records for the blank-slate restart | Commit `d5ee411` and [docs/decisions/](../decisions/) |
| [adr-0002-deepen.md](adr-0002-deepen.md) | Add team language profile to ADR 0001 and profile the refactor gap and hot-path representations for ADR 0002 | Commits `7cbdcdc`, `d5ee411`; [ADR 0002](../decisions/0002-domain-values.md) |
| [experiments-curation.md](experiments-curation.md) | Triage and rename experiments by claim, extract spikes to `dev/spikes/`, and add `check-public-safe.sh` | Commits `26162ff`–`16f574b`, `c0048f7` |
| [extensions-explorer.md](extensions-explorer.md) | Explore seven post-submission business extensions, map code seams, and prototype in `$TMPDIR` | Commit `d5ee411`; [docs/extensions/](../extensions/README.md) |
| [policy-reframe.md](policy-reframe.md) | Classify extension policies by shape, write four-level tests first, and compare EDN tables, a data DSL, and libraries | Commit `16f574b`; [rule-representation-comparison.md](../experiments/rule-representation-comparison.md) |
| [market-norms.md](market-norms.md) | Research primary Vietnamese and global carrier terms and copy rule-representation spikes into `dev/spikes/` | Commit `16f574b`; `dev/spikes/rule-representation/` |
| [adr-0009.md](adr-0009.md) | Write `rule-representation-comparison.md` and ADR 0009 weighing where business rules live | Commit `d5ee411`; [ADR 0009](../decisions/0009-where-business-rules-live.md) |
| [adr-review.md](adr-review.md) | Run a read-only adversarial editorial review of ADRs 0001–0009 (produced 150 findings and 4 blockers) | Preserved [findings](../../dev/journals/adr-review/findings.toon) and [summary](../../dev/journals/adr-review/summary.md); fed [adr-rework.md](adr-rework.md) |
| [adr-rework.md](adr-rework.md) | Resolve all 150 review findings, run the pipe-flush experiment, and record each row as fixed, rejected, or open | Preserved [resolutions and passage locators](../../dev/journals/adr-review/rework.toon); [flush-policy-interactive-pipe.md](../experiments/flush-policy-interactive-pipe.md) |
| [cold-reader.md](cold-reader.md) | Cold-read the rebuilt engine as a senior Java engineer new to Clojure and list every confusion | Preserved [mental map](../../dev/journals/cold-reader/mental-map.md) and [confusions](../../dev/journals/cold-reader/confusions.toon); fed [adr-writer-2.md](adr-writer-2.md) |
| [controls-and-checks.md](controls-and-checks.md) | Write the agent guide and the local checks, guards and sensors, without touching the engine | [AGENTS.md](../../AGENTS.md) and the Babashka checks, commit `c0048f7` |
| [fixture-planning.md](fixture-planning.md) | Plan fixture and test suites against every acceptance criterion before any engine code, and port the checks to Babashka | Preserved [plan](../../dev/journals/fixture-planning/plan.md) and [coverage](../../dev/journals/fixture-planning/coverage.tsv) |
| [planner-session-context.md](planner-session-context.md) | Carry the coordinator's session decisions into the plan: baseline first, extensions after, policies left to the team | Preserved [updated plan](../../dev/journals/fixture-planning/plan.md) |
| [test-first-engine-build.md](test-first-engine-build.md) | Rebuild the engine test-first, one failing test actually run before each slice's code, with a red and green journal | Preserved [engine journal](../../dev/journals/cc4-build-journal.md), slices S0–S8 and capacity hold; commits `d5e82d4` to `07a7020` |
| [adr-writer-2.md](adr-writer-2.md) | Close 18 cold-reader findings against the built code and connect two Clojure books to ADRs 0002, 0005, 0006, 0007, and 0009 | Preserved [forwarded findings](../../dev/journals/cold-reader/for-cc4-adr.md); updated [docs/decisions/](../decisions/) |
| [routing-deepening.md](routing-deepening.md) | Research street-level routing, truck bans, and motorbike limits from primary sources and prototype in `$TMPDIR` | [geography.md](../extensions/geography.md) and [vehicle-fit.md](../extensions/vehicle-fit.md) |
| [routing-extension-build.md](routing-extension-build.md) | Turn the routing research into a minimal tested demo, test-first with a journal, then cut scope to free data and the promise drill | Preserved [routing journal](../../dev/journals/cc4-routing-journal.md), slices 1–10; commits `99c8b3b`, `7106bb6`, `a14a6e9` |
| [ba-split-delivery.md](ba-split-delivery.md) | Analyse, as a business analyst, whether to split a trip into truck linehaul and motorbike last mile | [split-linehaul-last-mile.md](../extensions/split-linehaul-last-mile.md), commit `c11a64e`; recovered simulators in the [split-linehaul experiment](../experiments/split-linehaul-last-mile.md) |
| [routing-ext-data.md](routing-ext-data.md) | Move extension data into `data/ext/`, add Hồ Chí Minh City, and normalise addresses through the Python ecosystem | Preserved [routing journal](../../dev/journals/cc4-routing-journal.md), slices 11–15, including the inherited-work audit |
| [cleanup-and-ai-writeup.md](cleanup-and-ai-writeup.md) | Move the throwaway prototype off the tree, audit stale references, and document how the team used AI | [working-with-ai.md](../working-with-ai.md), this folder, and the AI section of [README.md](../../README.md) |

## How the test-first rule reached the agents

Two briefs carry it: [test-first-engine-build.md](test-first-engine-build.md) for the engine slices and [routing-extension-build.md](routing-extension-build.md) for the extensions. Both ask for a failing test that the agent actually runs before it writes the code, and a journal that records the red command and output line, the green command and output line, and the files of each slice. The coordinator commits from those journals and never claims a red run that the journal does not show.

The preserved [journal archive](../../dev/journals/README.md) explains redaction and historical scope. Re-running a passing test checks the finished code; it does not recreate the earlier failing state or prove edit chronology.
