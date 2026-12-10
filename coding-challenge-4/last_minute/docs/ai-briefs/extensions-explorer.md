# Brief: Extensions explorer

<!-- Scrubbed public copy of the brief given to the research and prototyping agent. Local paths and private notebook references replaced with neutral placeholders. -->

Read `<skills>/poteto-mode/SKILL.md` in full before anything else. You coordinate this run; Thomas watches this tab and may answer questions. Spawn one subagent per extension; the first line of every kickoff is `Read <skills>/poteto-mode/worker.md before anything else.`

Goal: explore the solution space for business extensions to the coding challenge 4 quote engine, and show which seams in the current design make each one cheap to add later. These are proposals, not commitments: nothing here goes into the submission's `src/`, `test/` or `run.sh` path.

Timebox rule (from past judging, observed in the challenge 3 reviews): documented future proposals earned full points in the evolution and scaling rows, while implemented complexity "out of proportion to the brief, with a measurable correctness cost" lost a point, and challenge 2 deducted for out-of-scope infrastructure. So each extension ends as a short, honest proposal plus, where useful, a throwaway prototype outside the repo. Never propose building it inside the 6–8 hour submission.

Extensions, one subagent each (group 4–6 into one "analytics and time" subagent if that is cleaner):
1. `capacity-hold`: reserve hub room for N minutes before booking; release on expiry. Concurrency races, freshness of reads, time and money.
2. `geography`: real geometry and routing libraries or APIs (road graph, alley access for motorbike vs truck, time-of-day truck restrictions, linehaul vs last mile). Compare JVM-native libraries with external services; state licences and offline use.
3. `address-nlp`: parse messy Vietnamese addresses (số nhà, ngõ, ngách, hẻm, đường, phường, post-merger two-level units) into the brief's structured input, feeding better routing. Compare a deterministic parser plus the ward list, JVM NLP options, and a Python bridge from Clojure (for example `libpython-clj`); design a labelled evaluation set and its metrics (accuracy, confidence threshold, cost per address). The brief's section 3.3 lists "an LLM that turns a messy address into the structured input" as a creative bonus.
4. `price-lock-window`: a quote stays valid for N hours.
5. `promise-accuracy`: compare promised with actual delivery and learn transit days per lane.
6. `pickup-cutoff` and `capacity-calendar`: orders after a cut-off time count as the next day; calendar exceptions (Tết, typhoon days, closed hubs).
7. `late-board-correction`: a fuel board published late, applying backwards. Bitemporal valid time vs recorded time; honour or re-quote policy; whether an immutable or bitemporal store (XTDB, Datomic) or an event log would serve, with the judges' data folder still the system of record.

For each extension, return:
- the business requirement in two sentences, and who pays for it;
- the seam in the current design that makes it cheap or expensive (read the code in `<throwaway-prototype>/src/` and the ADRs in `coding-challenge-4/last_minute/docs/decisions/`): protocols, dated-rule lookup, trace, single writer;
- 2–3 solution options with their forces;
- a prototype for any choice an experiment can settle, run in `$TMPDIR` only, with the measured result and a recommendation from what you observed;
- an effort estimate if it were ever built, marked as an estimate;
- the non-functional qualities it exercises (reliability, security, latency, observability), and the one metric to watch;
- questions only Thomas or Grace can answer (preference, business policy).

Where to write: one file per extension under `coding-challenge-4/last_minute/docs/extensions/`, plus a one-page `docs/extensions/README.md` index that states plainly "not part of the submission; proposals for later". You own only `docs/extensions/`. Another tab owns `docs/decisions/` and `docs/experiments/`: read them, never edit them. Keep each file to about one screen; prototypes stay in `$TMPDIR` and are referenced by description, not path.

Rules: public-safe (no local paths, no `<book-notebook>` IDs or source file names, no private conversations, no criticism of other teams). Books from Thomas's `<book-notebook>` may be queried with `<book-research-skill>` (never `ask --new`); label such claims "book-notebook-reported, chapter not verified", and cite only author, title, publisher and chapter title. Label every claim observed, reported, book-notebook-reported or inferred; never invent numbers. Score each file with `w-thomas-score --reader team-in-public` plus one plain-language pass. No `git add`, no commits.

Return: the file list, prototype results, recommendations, and the open questions for Thomas and Grace. Then wait.
