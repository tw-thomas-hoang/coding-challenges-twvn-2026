# 0008: Linking decisions, experiments, and scratchpads

- Status: Proposed, 2026-12-07
- Drivers: `ai-edits-code` ([drivers](../drivers.md))

## Decision

Keep the choice and its reason near the start of each decision, with enough context to understand the trade-off and when to revisit it. Put detailed measurements in experiment records and runnable exploration in spike sources or scratchpads. Link measured claims to their experiment records, and link each experiment back to the decisions it informs. A script checks that the links resolve and run both ways.

The aim is selective reading, not a one-screen limit. A coding agent changing a pricing rule should be able to find the governing constraint without loading every timing table. A reviewer questioning a number should be able to follow the claim to its workload, result and runnable source. The script checks parts of that route; it cannot check that a quoted number matches its source.

## Context

A developer who ran a spike remembers its workload and limits, whereas a fresh coding agent reading one ADR has only the text in front of it. Without a path back to the evidence, that agent can treat a 100,000-order timing as a universal guarantee or reopen a settled choice because the rationale went missing. Yet pasting every benchmark table into the ADR creates duplicate copies that drift apart whenever a run changes.

Mark Richards and Neal Ford name both hazards in *Fundamentals of Software Architecture* (O'Reilly, first edition, 2020), chapter “Architecture Decisions” (passages checked): missing technical and business justification triggers the “Groundhog Day Anti-Pattern” of relitigating settled choices, while copying decision text into email creates competing systems of record (“Email-Driven Architecture Anti-Pattern”), which they fix by linking to a single source. Keeping the choice, its forces, and its trade-off in the ADR while linking out to experiment records applies that idea directly. We add a reverse link so anyone reading an experiment can see which decisions depend on it (our repository convention, not a rule from the book).

Still, a passing link check only verifies that a file exists; it cannot tell whether an updated benchmark still supports the claim. The Thoughtworks Technology Radar ([volume 35, November 2026](https://www.thoughtworks.com/content/dam/thoughtworks/documents/radar/2026/11/tr_technology_radar_vol_35_en.pdf), observed) puts [AI-driven documentation sprawl](https://www.thoughtworks.com/radar/techniques/ai-driven-documentation-sprawl) in Caution for that exact reason: stale design docs mislead coding agents. Splitting decisions from measurements works only when readers can still tell settled choices, bounded observations, and open questions apart.

**Documentation traceability graph (repository level, `last_minute/`):**

```mermaid
flowchart LR
  drivers["docs/drivers.md"] -->|"links to each decision"| adrs["docs/decisions/*.md"]
  adrs -->|"names the forces it answers"| drivers
  adrs -->|"cites evidence"| exps["docs/experiments/*.md"]
  exps -->|"names the decision it informs"| adrs
  exps -->|"links runnable source"| spikes["dev/spikes/*"]
  adrs -.->|"links when a scratchpad exists"| scratch["dev/scratchpads/*.clj"]
  scratch -.->|"header names the ADR"| adrs
```

Not shown: the publication scan, which checks the whole folder separately.

In the reported Chris Ford vocabulary adopted in [ADR 0004](0004-contracts-for-agent-edited-code.md), the rationale and navigation are **guides** for the next author, while the rules below are normative **guards**. The scripts provide feedback **checks** on the files produced. A paragraph requiring an evidence label does not mean the script verifies the label. Nor does a passing link check turn a reported spike result into verified evidence. The original Ford chapter text and figure remain unverified, as recorded in ADR 0004.

## Options

| Option | What it catches | What it misses | Cost |
| --- | --- | --- | --- |
| `single-long-readme` | Nothing needs linking | Hard to scan. Settled rules and raw timing tables mix. An agent loads hundreds of lines for one lookup | None to set up |
| `index-plus-link-checker` | Broken relative links. A short index lists each decision | A link that runs one way: a reader of an experiment cannot find its decision | Low. An ordinary link checker or a manual review of backlinks |
| `two-way-links-with-script` (proposed) | Everything above, plus one-way links and missing experiment fields | A changed number behind a valid link | A rename updates both ends. The scripts already exist, so the added cost is the second link |

## Rules

1. Each ADR names the forces it answers, using the names in the [drivers](../drivers.md) table, and links to that shared index. The index has no per-force anchors.
2. For a measured claim, link its experiment record, and add a backlink under `Decision informed`. Cite brief limits from the drivers, version pins from configuration, and forecasts from their stated assumptions. Label any claim without a runnable source (`reported`, `inferred`, `unverified`).
3. Every experiment record has a `Pre-registration` heading, because the checker requires it. Under it, record the question, the criteria, and whether the criteria were fixed before the run. A record whose criteria came after the run says so. The observed verdict goes in the Result.
4. When a runnable scratchpad exists, link it both ways. The scratchpad's namespace docstring names the ADR it illustrates, and the ADR links back. Do not link planned files.
5. Before publication, run the publication scan (`bb check:public-safe` in [`bb.edn`](../../bb.edn), implemented in [`public_safe.clj`](../../scripts/last_minute/coding_challenge_4/checks/public_safe.clj)). It scans for local-path prefixes (home directories and macOS temporary folders). It also scans for private patterns, which a maintainer supplies from a file outside the repository. Without that file, only `bb check:public-safe-generic` runs.
6. Run the documentation checks (`bb check:docs` in [`bb.edn`](../../bb.edn), implemented in [`doc_links.clj`](../../scripts/last_minute/coding_challenge_4/checks/doc_links.clj) and [`heading_links.clj`](../../scripts/last_minute/coding_challenge_4/checks/heading_links.clj)) in the default check command. They check that relative links and local heading anchors resolve, that ADR and experiment links run both ways, and that each experiment has front matter, the pre-registration fields, and a `dev/spikes/` mention. They do not check evidence labels or numbers. Hook and CI wiring for these tasks is unverified.
7. Before the first commit, edit these records in place. After an accepted record is committed, preserve its decision text. A replacement says `Supersedes 00NN` and links to the old record. The old status says `Superseded by 00NN` and links to the replacement.

## Consequences

The linked layout gives two readers different entry points. An author starts with the decision and follows only the evidence relevant to the change. A reviewer starts with an experiment and follows its backlinks to assess which decisions might need revision. Neither reader has to rely on a private conversation to reconstruct the reason for the choice.

That route preserves the measurement's limits as well as its headline. A timing belongs to its stated workload and configuration; generated-hub results do not silently become claims about the seven real hubs. An experiment whose criteria were chosen after the run remains retrospective, even when the required heading is present.

A rename means updating two links. A changed result may require revisiting an ADR even when every link still passes. Reviewers must compare the claim and the evidence, including `reported`, `inferred` and `unverified` labels. The publication scan needs a private input from a maintainer; its generic-only mode is not a full publication-safety verdict.

Run the checks with Babashka (`bb`) available:

```bash
bb check:docs
bb check:public-safe-generic
```

Expect `OK` from `bb check:docs` and zero generic-path hits from `bb check:public-safe-generic`. The generic-only scan skips the maintainer's private patterns; run `bb check:all` once the external denylist exists.

## How to undo

If keeping both ends costs more than it saves, switch to a standard link check and keep the publication scan.

## Revisit when

Maintaining backlinks, or false failures of the script, slow down daily verification.

## Open questions

- Should the publication scan run as a Git hook? It needs the maintainers' private pattern file on both machines.
