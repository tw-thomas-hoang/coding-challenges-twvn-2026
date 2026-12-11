# Architectural drivers for coding challenge 4

Each decision in `docs/decisions/` answers one or more forces from the [challenge brief](../../README.md) and the [season rules](../../../README.md). Each row below names a force, quotes the brief signal, says what the signal asks of the engine, and links the decisions that answer it. Decisions cite a force by its name in the first column.

## Priority rule

First clear every acceptance criterion (AC-01 through AC-10) and the 1,000,000-order run under 60 seconds. Explore extensions only after those pass (reported by the team). Worries about the judge's machine, such as a newer Java Development Kit (JDK) that is not preinstalled, belong in `run.sh` and in the README and AI-transparency notes. They should not decide the language or the JDK version.

## Evidence labels

Decisions and experiments label each claim with how we know it.

| Label | Meaning |
| --- | --- |
| observed | We ran it and saw the result |
| opened | We read the source file or web page |
| reported | Taken from a log or note that we did not rerun |
| inferred | Calculated or reasoned from other numbers |
| judgement | The team's choice, not a measurement |
| passages checked | We inspected the relevant original text and its heading. This supports the attribution, not every application we make of it |
| chapter not verified | We retain a reported attribution but have not inspected the original passage or figure. A summary or secondary article does not close that gap |

## Forces from the brief

| Force | Brief signal (quoted) | What it asks of the engine | Decisions |
| --- | --- | --- | --- |
| `load-budget` | "`./run.sh load/data < load/orders-1m.jsonl` must finish in under 60 seconds on a laptop." (section 2.8) | At least 16,667 orders per second over 1,000,000 lines, or about 3.9 MB/s over the 231.5 MB uncompressed load file (observed file size; the rate is arithmetic). A cold toolchain install can take longer than the whole budget, and the brief does not say whether judges time it. | [ADR 0001](decisions/0001-language-runtime-and-delivery.md), [ADR 0003](decisions/0003-dated-data-and-board-lookup.md), [ADR 0005](decisions/0005-libraries-chosen-by-experiment.md), [ADR 0006](decisions/0006-one-writer-and-ordered-output.md), [ADR 0009](decisions/0009-where-business-rules-live.md) |
| `scale-question` | "The scale question: next year the sale brings 20,000,000 orders in one day, on several machines. Which parts can run in parallel, which must keep the order of arrival, and where does the state live?" (section 3.1) | An answer on three points: what runs in parallel, what keeps arrival order, and where state lives. The submitted engine is single-process. | [ADR 0007](decisions/0007-from-1m-to-20m-orders.md) |
| `live-rule-change` | "At the demo, the judge hands you one small rule change. You get 10 minutes, with any tool you like, then the judge runs a scenario file for it." (section 3.1) | Rules in small, inspectable structures, with a fast edit-and-check loop. A long build or a tangle of conditions slows a 10-minute edit. | [ADR 0001](decisions/0001-language-runtime-and-delivery.md), [ADR 0002](decisions/0002-domain-values.md), [ADR 0003](decisions/0003-dated-data-and-board-lookup.md), [ADR 0005](decisions/0005-libraries-chosen-by-experiment.md), [ADR 0009](decisions/0009-where-business-rules-live.md) |
| `data-folder-is-truth` | "The judges use their own folder, so no value from these files belongs in your code." and "The engine never asks what day it is today: the date on the order decides which rules apply." (sections 2.1, 1.2) | The data folder is the source of every fee, board, transition date and road. The engine loads and validates it once and queries it only with dates from the order or the pickup schedule. | [ADR 0003](decisions/0003-dated-data-and-board-lookup.md), [ADR 0004](decisions/0004-contracts-for-agent-edited-code.md), [ADR 0005](decisions/0005-libraries-chosen-by-experiment.md), [ADR 0009](decisions/0009-where-business-rules-live.md) |
| `exact-numbers` | "A whole number is a JSON number with no fraction, so `1500` and `1500.0` are the same." and "Money stays in whole numbers and is rounded only where 2.2 says." (sections 2.7, 3.2) | JSON parsing keeps exact decimals, so `1500.0000000000000001` fails `BAD_WEIGHT` and does not collapse to `1500` through an IEEE-754 `Double`. Money and weight stay whole numbers, with three separate roundings. | [ADR 0002](decisions/0002-domain-values.md), [ADR 0004](decisions/0004-contracts-for-agent-edited-code.md), [ADR 0005](decisions/0005-libraries-chosen-by-experiment.md) |
| `check-order` | "Run the checks in this order and return the first that fails: NO_PRICE_BOARD, UNKNOWN_PROVINCE, MISSING_DISTRICT (only before the merger), BAD_WEIGHT, BAD_DIMENSIONS." (section 2.2) | Intake parsing must not pick a rejection early. An invalid measurement travels as a failure value until its turn. | [ADR 0002](decisions/0002-domain-values.md) |
| `arrival-order` | "Count per hub and per day, in order of arrival." and "When an `order_id` was already seen in this run, quoted or rejected, print its first output line again with `duplicate: true`" (sections 2.3, 2.8) | First-fit hub dispatch, pre-merger slips and first-seen deduplication all depend on arrival order. Output lines stay deterministic and in input order. | [ADR 0006](decisions/0006-one-writer-and-ordered-output.md), [ADR 0007](decisions/0007-from-1m-to-20m-orders.md) |
| `ai-edits-code` | "We expect you to work with an AI coding assistant and explain how your team used it during the presentation." and "keep the instruction files in your repository" (sections 1.1, 3.1) | Agents read and edit this code beside people. A prose rule needs a runnable check, or it drifts. | [ADR 0002](decisions/0002-domain-values.md), [ADR 0004](decisions/0004-contracts-for-agent-edited-code.md), [ADR 0008](decisions/0008-linking-decisions-experiments-and-scratchpads.md), [ADR 0009](decisions/0009-where-business-rules-live.md) |
| `run-sh-contract` | "Your `run.sh` (or `run.cmd`) reads one order per line as JSON on stdin and writes one quote per line on stdout." (section 2.7) | Stdout holds quote lines only. Our assumption: judges' machines have no guaranteed Java, Clojure or Docker, so the wrapper installs and isolates its own runtime. | [ADR 0001](decisions/0001-language-runtime-and-delivery.md), [ADR 0006](decisions/0006-one-writer-and-ordered-output.md) |
| `tool-proportionality` | Season review feedback (`opened`: [challenge 3 review](../../../coding-challenge-3/thiennguyen-2026-11-13.md), "complexity is out of proportion to the brief"; `reported`: challenge 2 deductions for out-of-scope infrastructure) | Choose the most primitive tool that works for the task (prebuilt, pinned through `mise`, no host-toolchain changes) and verify a top professional would trust it at 20,000,000 orders at peak without heavy operational burden (`judgement`). | [ADR 0001](decisions/0001-language-runtime-and-delivery.md), [ADR 0005](decisions/0005-libraries-chosen-by-experiment.md), [ADR 0007](decisions/0007-from-1m-to-20m-orders.md), [ADR 0009](decisions/0009-where-business-rules-live.md) |

## Cross-cutting force: agents read and edit this code

Coding agents read the repository documents before they edit rules, and the brief scores how the team steers and checks agent work. Two rules follow for every decision.

First, a rule that matters moves from prose into a runnable check ([ADR 0004](decisions/0004-contracts-for-agent-edited-code.md)). A person remembers not to call `LocalDate/now`. A fresh agent needs a lint hook that fails the build on contact.

Second, stale documentation misleads agents faster than missing documentation. The Thoughtworks Technology Radar ([volume 35, November 2026](https://www.thoughtworks.com/content/dam/thoughtworks/documents/radar/2026/11/tr_technology_radar_vol_35_en.pdf), observed) places [AI-driven documentation sprawl](https://www.thoughtworks.com/radar/techniques/ai-driven-documentation-sprawl) in Caution for that reason. Put the decision on the first screen, keep enough reasoning to explain rejected alternatives, and put raw measurements in linked experiment records ([ADR 0008](decisions/0008-linking-decisions-experiments-and-scratchpads.md)). Document length is not a substitute for checking whether the reasoning and evidence agree.

## Scaling and operational cost are separate forces

The scale question asks about order, state and parallel work, not a particular cloud product. Volume alone is insufficient. A single process may handle a day's orders yet still fail recovery or burst-latency needs. Retaining every first result creates another obligation. An archive answers a different question: it does not by itself require partitioning the live writer.

The cost comparison belongs with those obligations in [ADR 0007](decisions/0007-from-1m-to-20m-orders.md). Compare compute, storage, replication, replay and operational work on the same basis. The existing hourly rates are unverified illustrations; they cannot establish that a standby pair is cheaper than a managed stream. Avoiding broker operations is a real design simplification, but it does not remove the work of safe takeover or durable acknowledgements.

## Tool and deployment criteria

Every tool or deployment choice in this repository answers two criteria (`judgement`):

1. **Most primitive option that works:** prefer a prebuilt binary pinned through `mise` that requires zero changes to the host system toolchain.
2. **Trusted at claimed scale without heavy operational burden:** verify that a top professional would trust the choice at 20,000,000 orders at peak without adding disproportionate operational work.

Past challenge reviews show why both criteria matter: the [challenge 3 review](../../../coding-challenge-3/thiennguyen-2026-11-13.md) (line 144, `opened`) deducted points because "complexity is out of proportion to the brief", and challenge 2 deducted points for out-of-scope infrastructure (`reported`).

For an applied example, see [the HTTP load and replicas study](experiments/http-load-and-replicas.md). It pins Caddy through `mise`'s `aqua` backend as the local load balancer, because HAProxy failed to build without changing the Mac's Command Line Tools and nginx required Homebrew or a source build. The study still names nginx or HAProxy as the Linux production norm, and rules out Locust because Locust is a closed-model generator by default whereas the study requires a constant arrival rate.

Keep scale arithmetic labelled clearly: `20,000,000` orders per day averages about `231` orders per second (`observed` arithmetic: `20,000,000 / 86,400`), while the peak multiplier and requests per order (such as previews per hold) remain `inferred` assumptions until measured by the load study.

For the USE checklist and full industry practice-to-decision matrix judged against these criteria, see [performance and observability practices](performance-and-observability.md) (draft companion to [http-load-and-replicas.md](experiments/http-load-and-replicas.md)).

