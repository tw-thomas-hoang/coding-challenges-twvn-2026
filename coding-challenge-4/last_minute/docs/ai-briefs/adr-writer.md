# Brief: ADR and experiments writer (blank-slate restart)

<!-- Scrubbed public copy of the brief given to the writing agent. Local paths, private note names, and personal remarks replaced with neutral placeholders. -->

Read `<skills>/poteto-mode/SKILL.md` in full before anything else. You are the run's coordinator for writing, and the operator, Thomas, watches this tab and may answer questions.

Goal: write the decision records and experiment notes for a blank-slate restart of coding challenge 4, in a new team folder. Writing only: no engine code.

Where:
- New team folder (you own it): `<workspace>/coding-challenges-twvn-2026/coding-challenge-4/last_minute/` with `docs/decisions/`, `docs/experiments/`, `src/last_minute/coding_challenge_4/`, `test/last_minute/coding_challenge_4/` (empty). The Clojure namespace root is `last-minute.coding-challenge-4` (files under `last_minute/coding_challenge_4/`).
- Read-only inputs:
  - Challenge brief: `coding-challenge-4/README.md`; season rules: `../README.md` (repo root).
  - Previous throwaway prototype and its docs: `<throwaway-prototype>/` (`README.md`, `AGENTS.md`, `docs/decisions/0001–0003`, `docs/ac-traceability.md`, `dev/scratchpads/`). Do not edit anything there.
  - Private research notes (read only; never edit): `<notes-vault>/` (research and ambiguities, experiments, scaling to 20 million orders, Clojure concurrency primitives, questions for organisers, submission review notes).
  - Spike sources: `<notes-vault>/cc4-spikes-source.tar.gz` (unpack into `$TMPDIR` only).
  - Glossary: `<workspace>/playbooks/glossary.md` (Ford's guide, guard, sensor, check, specification).

Deliverables, in this order:
1. `docs/drivers.md`: the forces from the brief that every ADR cites. One table: brief signal (quoted) -> what it implies -> which ADR. Include the performance budget (1M in 60 s = 16,667 orders/s, 3.9 MB/s), the 20M scale question, the live 10-minute change, data folder as system of record, exact money and whole-number parsing, single-writer order dependence, and "agents read and edit this code" as a cross-cutting force. One short FinOps/cloud table linked to the scaling experiment.
2. ADRs, fresh sequence 0001–0008, Nygard shape (status, context, options, decision, consequences, how to undo, what it retires), status Proposed:
   - 0001 Language, runtime and delivery (large scope by operator's choice): options table Clojure/JVM, native binary of the same code, Babashka, Python (the oracle), Elixir, Kotlin, Go, with columns 1M run, cold first run, live change, team fit, evidence link. Babashka throughput and native-binary build/startup are GAPS: mark them "not measured" and list them as experiments to run; do not invent numbers.
   - 0002 Domain values: plain maps vs Malli-checked maps with namespaced keys vs unit records. Give plain maps a fair hearing; use the "VND added to grams" example; cite the unprofiled ~2 s cost (7.88 s refactor vs 5.85 s prototype) as an open question.
   - 0003 Rules as dated data read from the folder; one board-on-or-before lookup.
   - 0004 Contracts in a codebase agents edit: the enforcement ladder comments -> names/types -> Malli schemas -> `:pre`/`:post` -> `clj-kondo` hooks, in Ford's vocabulary; trade-offs noise, speed (`*assert*`), consistency.
   - 0005 Libraries chosen by experiment: one table, one row per library choice (JSON, dates, validation), each linking its experiment.
   - 0006 One writer and ordered output: concurrency per engine stage plus the output contract (key order matching the brief, flush policy).
   - 0007 From 1M on one machine to 20M on several: single machine first, partitioned streams on three triggers.
   - 0008 How decisions, experiments and scratchpads link: ADR <-> experiment <-> scratchpad two-way links, plus a link-check script proposed as a guard.
3. `docs/experiments/`: one file per experiment (`E01-board-lookup.md`, `E02-pipeline.md`, … `E10`, `E03b`, DuckDB timing, concurrency routing/pricing, cold-setup run, Python-oracle 1M runs), each with fixed sections: Question, Hypothesis, Setup (machine, versions, input), Command, Result (numbers with spread or "single run"), What limits the number, Decision informed (ADR link), Reproduce (archive path and SHA-256, not committed code).

Rules:
- Public-safe: this folder will be a public pull request. No `$TMPDIR` or local paths in text, no `<book-notebook>` IDs, no private conversations, no criticism of other teams' submissions. Those stay in private notes.
- Keep every evidence label exactly: observed, reported, `<book-notebook>`-reported (chapter not verified), inferred. Never upgrade a label. Never invent a number, source or chapter.
- Do not copy spike engine code into the folder (TDD-bonus history risk); experiment files reference the archive by SHA-256.
- Write in the `w-thomas` register for the `team-by-choice` reader (read `<skills>/w-thomas/SKILL.md`) and run `w-thomas-score --reader team-by-choice` on every file; fix FAILs, report WARNs you keep.
- Keep each ADR's main body to about one screen; evidence goes in experiment files.
- No commits, no `git add`, no edits outside `last_minute/`. If you spawn agents, the first line of each kickoff is `Read <skills>/poteto-mode/worker.md before anything else.`

Return: the file list, score results, the gaps you marked, and open questions for Thomas. Then wait.
