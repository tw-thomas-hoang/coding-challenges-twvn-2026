# Working with AI

*Living document, not sealed. Add new dated entries as the team finishes open items or runs demo-day changes.*

## Summary (2026-12-10)

Thomas led the rebuild through one coordinator assistant (`omp`) that turned his requests into scoped briefs and dispatched worker agents in separate terminal tabs (`herdr`). Every agent owned named files, never committed, and handed its work back to automated checks and outside reviewers from a different vendor's model. Thomas made every product, policy, and taste decision. Repo-level rules live in [`AGENTS.md`](../AGENTS.md), and scrubbed copies of the saved task briefs live in [docs/ai-briefs/](ai-briefs/README.md).

Follow [Reproduce the AI work and experiments](reproduce.md) for the evidence audit, preserved journals, exact rerun commands, and limits of reproduction.

## Setup and ownership (2026-12-10)

Two agents never edited the same file at once. When a review found a defect in another agent's area, the coordinator forwarded the finding to the file owner instead of letting the reviewer patch across boundaries.

```mermaid
flowchart LR
  thomas["Thomas (product, policy, taste)"] -->|"request or review"| coord["Coordinator (omp)"]
  coord -->|"scoped brief in herdr tab"| workers["Worker agents (agy, different vendor's model)"]
  workers -->|"edits owned files only"| checks["Checks (Babashka, clj-kondo, tests, Python oracle)"]
  workers -->|"read-only review"| outside["Outside readers (different vendor's model)"]
  outside -->|"findings to file owner"| coord
  checks -->|"exit 0"| coord
  coord -->|"commits verified slices"| repo["Git history (no backdating)"]
```

The diagram covers Thomas's rebuild. Grace's follow-up workflow appears near the end of this document.

| Role | Tooling | Files or scope owned | What the role produced |
| --- | --- | --- | --- |
| Coordinator | `omp`, `herdr` | Brief dispatch, transcript checks, Git commits after checks pass | Scoped briefs, commit slices, check runs |
| Researcher and prototyper | `agy` | `$TMPDIR` spikes, `docs/extensions/`, `dev/spikes/rule-representation/` | Concurrency and DuckDB timings, carrier market research, extension prototypes |
| ADR and docs writer | `agy` | `docs/drivers.md`, `docs/decisions/`, `docs/experiments/` | Drivers, ADRs `0001`–`0009`, experiment records, Clojure book grounding |
| Adversarial reviewer | A different vendor's model | Read-only across `docs/decisions/` and linked experiments | 150 editorial and evidence findings, including 4 blockers |
| ADR fixer | A different vendor's model | `docs/decisions/`, `docs/drivers.md`, targeted experiment fixes | Resolved all 150 findings, checked citations against book passages, ran pipe-flush experiment |
| Builder | `agy` | `src/`, `test/`, `scripts/`, `bb.edn`, `README.md`, `AGENTS.md`, `GLOSSARY.md` | Babashka checks, test-first engine rebuild (`S0`–`S8`), capacity-hold HTTP demo |
| Cold reader | A different vendor's model | Read-only across `last_minute/` | Senior-Java mental map, 18 doc findings, comment and docstring review |
| Book research | NotebookLM | Read-only, one book per query | Grounded pointers into eight engineering books, kept at `chapter not verified` until passages are read |
| Routing agent | `agy` | `src/.../ext/` routing and vehicle-fit namespaces, `test-ext/`, `docs/extensions/geography.md`, `vehicle-fit.md` | Minimal in-process GraphHopper demo on free OpenStreetMap data, promise-percentile drill |
| Business analyst | `agy` | `docs/extensions/split-linehaul-last-mile.md` | Analysis of a truck linehaul plus motorbike last-mile split, with options and acceptance criteria |

The eight books queried in NotebookLM were *Clojure Applied*, *The Joy of Clojure*, *Fundamentals of Software Architecture*, *Software Architecture: The Hard Parts*, *Building Evolutionary Architectures*, *The Software Architect Elevator*, *Experimentation for Engineers*, and *Latency*.

## Workflow: what agents did and what Thomas did (2026-12-10)

The team ran the rebuild in five stages so experiments settled measurable questions while humans kept product and taste calls:

1. **Throwaway prototype first.** Thomas and an agent built a throwaway prototype that passed all acceptance criteria and kept it as the first commit (`8179b68`) before starting a clean rebuild in `last_minute/`.
2. **Experiments before opinions.** Agents prototyped measurable choices (board lookup, JSON decimal parsing, JVM version, locking, DuckDB audit speed, rule representations) in `$TMPDIR` and recommended options from measurements. Taste and business-policy choices stayed with Thomas and Grace.
3. **Two-way decision links.** Agents wrote ADRs `0001`–`0009` linked in both directions to experiment records and runnable spikes under `dev/spikes/`. Records distinguish pre-registered experiments from retrospective ones (for example, [duplicate-store-memory-per-order-id.md](experiments/duplicate-store-memory-per-order-id.md) and [flush-policy-interactive-pipe.md](experiments/flush-policy-interactive-pipe.md) explicitly state they were recorded after execution). A Babashka check (`bb check:docs`) enforces two-way links.
4. **Test-first rebuild.** The build agent wrote a failing test and ran it before adding production code for each slice (`S0` through `S8`), keeping a red/green journal. The rebuilt engine matches the independent Python oracle byte-for-byte on 1,000,000 orders.
5. **Outside readers.** A different vendor's model reviewed every ADR adversarially and later cold-read the rebuilt repository as a senior Java engineer new to Clojure. File owners fixed each finding or rejected it with a written reason.

Thomas stayed in the loop at every stage: he set the challenge priorities, supplied the team's language profile, decided which extension proposals to deepen, challenged thin reasoning and uniform prose, and approved what moved from `$TMPDIR` into the repository.

## How the team checked AI output (2026-12-10)

No single check covers code, prose, and evidence at once, so the team layered five kinds of verification:

- **Tests and static guards.** Running `mise exec -- bb check:engine` executes `clj-kondo` (including `.clj-kondo/hooks/purity.clj`, which forbids reading the system clock in `core.*`) and the Clojure test suite with Malli instrumentation and reflection warnings set to fail. Running `mise exec -- bb test:worked-examples` exercises all 19 worked-example blocks through `./run.sh`.
- **Independent oracle.** Running `mise exec -- bb bench:load --with-oracle` streams 1,000,000 orders through `./run.sh`, checks the 60-second budget, and compares output byte-for-byte against an independent Python implementation of the brief.
- **Doc and publication-safety checks.** Running `mise exec -- bb check:docs` verifies relative links, two-way ADR-experiment symmetry, and experiment structure. Running `mise exec -- bb check:public-safe` scans for local-path prefixes plus a private denylist kept outside the repository, and `mise exec -- bb test:checks` runs seeded broken fixtures against the scripts themselves.
- **Outside readers.** Using a different vendor's model for read-only ADR review and cold reading caught contradictions between docs and code (such as an ADR claiming eager routes while the code used a lazy cache) that the writing model missed.
- **Evidence labels.** Every factual claim carries one label (`observed`, `opened`, `reported`, `inferred`, or `NotebookLM-reported, chapter not verified`) and agents are forbidden to upgrade a label without running the check or reading the source.

## Mistakes made and how the team found them (2026-12-10)

Every mistake below happened during the rebuild and changed how the team worked afterward.

1. **Brevity instructions stripped reasoning and citations.** An early instruction to keep ADRs short caused writing agents to drop Context arguments and book citations. Thomas caught the thin Context sections while reading the drafts. The fixer restored the discussions and checked book citations against the actual passages.
2. **Uniform template prose.** Early drafts repeated the same sentence rhythm and forced symmetry across options. Thomas spotted the pattern. The team changed writers and now treats `w-thomas-score` warnings as prompts to reread rather than targets to optimise away.
3. **Self-judged blind readability test.** The rule-representation experiment included a "blind" readability test judged by the same model that wrote the rules. Review caught the conflict of interest, so the blind-read check stays marked as model-judged until a human reader runs it.
4. **Upgraded evidence label in an index.** A summary table labelled a check `observed` when three of the four underlying files only reported it. Reading the linked files directly caught the mismatch, and the team downgraded the label to match the weakest source.
5. **Slice commits that broke intermediate builds.** The first commit plan broke earlier slices because `bb.edn` loaded every task's namespace at startup, including namespaces added in later commits. Building each planned commit in a temporary Git worktree caught the break before pushing. Giving each task its own `:requires` fixed it.
6. **Queued prompt reported as delivered.** The coordinator once reported a prompt as sent when the target agent's `herdr` tab was busy and had only queued the message. Thomas noticed the silent tab. The coordinator now confirms delivery in the target agent's transcript before reporting a handoff.

## Extension work: routing, vehicle fit and the split question (2026-12-10)

The routing extension shows how the team used agents when the question was bigger than the challenge.

1. **Sharpen the question before research.** Thomas asked what production routing systems handle that our design does not. Before any agent ran, the coordinator rewrote the request around raw material (OpenStreetMap tags, the official truck-ban decisions of Hà Nội and Hồ Chí Minh City, carriers' own weight limits), named methods (two routing engines, property tests) and judges outside the model (the rules themselves, a second engine). The research agent then measured instead of summarising.
2. **Thomas set the scope after the evidence.** The research showed that a real last mile is far beyond an 8-hour challenge. Thomas cut it to a minimal demo whose purpose is to show how the team enriched the seed dataset, allowed free data and open-source tools only, and asked for the promise percentile to be worked as a reliability drill: an indicator, target candidates, an error budget, and a customer-facing guarantee kept separate from the internal target.
3. **A business analyst for a business question.** Whether a parcel should travel by truck between hubs and by motorbike for the last mile is a policy question, not a routing one. Thomas asked for a business-analyst agent. It checked how Vietnamese carriers move parcels, mapped rules and examples, compared options, ran a seeded experiment on the one-million-order load set, and wrote acceptance criteria. The split moved out of the routing agent's scope, so each question had one owner.
4. **The coordinator verified before committing.** Before committing, the coordinator reran the doc and publication-safety checks, built the first extension commit on its own in a temporary worktree, and confirmed that the judged one-million-order output kept its SHA-256. GraphHopper sits behind its own dependency alias, and the map data stays out of Git.

Mistake 7, found in this work: **the coordinator's first routing brief was too wide.** It asked for a van tier and a truck-plus-motorbike split. Thomas cut the scope after the agent had started, so the agent built both and then removed them; its journal shows the trimming slices. A later ownership note also sat in the busy tab's queue until the coordinator forced delivery. Settling scope with Thomas before launching an agent would have saved the rework.

## Grace's requirements and correctness review

Grace gave Codex the official brief, the repository's agent instructions and scoped work packages. She reviewed the first regression proposal and approved widening the checked money record after the assistant reproduced a valid quote that exceeded signed 64-bit VND. Codex traced the requirements, built temporary datasets, wrote the regressions and ran the engine against the Python oracle. [ADR 0010](decisions/0010-exact-arithmetic-and-representation-bounds.md) records the representation decisions.

One lesson was to distinguish an intermediate overflow from an output the current type cannot hold. A fuel surcharge can fit in a signed integer even when its numerator does not. A rounded total can exceed that limit even when its base fee fits. The tests check both cases and read back the exact integers the engine writes.

The assistant initially named a test helper `quote`, which is a Clojure special form. The new test returned data without calling dispatch, and its pickup and fare assertions failed. The assistant renamed the helper, kept the expected results and reran the test. Both scenarios also passed through the CLI and matched the Python oracle.

| Change and regression | Test-only RED | GREEN | What Codex observed |
| --- | --- | --- | --- |
| [Exact measurements and volume](../test/last_minute/coding_challenge_4/pricing_and_precedence_test.clj) | `b54d016` | `9643a09` | RED rejected valid oversized inputs too early or threw on volume. The GREEN full engine check passed 38 tests and 349 assertions. |
| [Exact monetary arithmetic](../test/last_minute/coding_challenge_4/cli_and_flush_test.clj) | `7d4f2ac` | `6342ca4` | RED exposed arithmetic overflow and the money constructor bound. The GREEN full engine check passed 39 tests and 362 assertions. |
| [Dispatch and route intermediate overflow](../test/last_minute/coding_challenge_4/routes_dispatch_and_compat_test.clj) | `dbfdfb2` | `5ae1f4c` | RED exposed three long-overflow errors. The GREEN focused suite passed 7 tests and 31 assertions. |
| [Extreme numeric JSON tokens](../test/last_minute/coding_challenge_4/cli_and_flush_test.clj) | `584efb1` | `7c9441c` | RED stopped the stream. GREEN checked the following quotes and rejection precedence, duplicate replay and capacity in both trace modes. |
| [District–ward conflict](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `25483f7` | `e20efe9` | RED auto-accepted Bến Nghé in District 7 in both modes. GREEN passed 3 tests and 24 assertions in the deterministic suite, and 3 tests and 18 assertions in the hybrid suite. |
| [Exact capacity decoding](../test/last_minute/coding_challenge_4/temporal_and_data_test.clj) | `a3b47c0` | `45b55b5` | RED hit seven startup validation errors. GREEN passed 4 tests and 37 assertions, including exact fill, replay and order-day zero capacity. |
| [Unicode name spacing](../test/last_minute/coding_challenge_4/normalize_test.clj) and [district presence](../test/last_minute/coding_challenge_4/pricing_and_precedence_test.clj) | `6b5e63c` | `b35be41` | RED failed 22 assertions. GREEN passed 15 tests and 151 assertions across the focused suites, including the deterministic address extension. |
| [Spaces around administrative prefix dots](../test/last_minute/coding_challenge_4/pricing_and_precedence_test.clj) | `fabc97b` | `e1ef250` | RED had four failures across province lookup, pre-merger lane and post-merger mapping. GREEN passed 13 tests and 131 assertions. |
| [Reordered tagged address tokens](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) | `979c8f6` | `c8ab282` | RED had 12 deterministic and five hybrid assertion failures. GREEN covered all six token permutations for the valid and conflicting districts in the deterministic suite, and confirmed hybrid abstention. |
| [Fractional-gram capacity](../test/last_minute/coding_challenge_4/temporal_and_data_test.clj) | `cc04d1e` | `21a0377` | RED hit six startup validation errors. GREEN passed 12 tests and 76 assertions across capacity and dispatch. [ADR 0011](decisions/0011-floor-capacity-at-the-booking-boundary.md) explains why the floor preserves every booking comparison. |
| [Reordered unprefixed address tokens](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) | `2be2592` | `98860be` | RED had seven deterministic and two hybrid assertion failures. GREEN passed 56 deterministic and 26 hybrid assertions, including the existing address cases. |
| [Province selection in the optional parser](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `680a756` | `ddc9bab` | RED had 11 failures in each suite. GREEN preserved administrative tags, resolved the supported interpretation from the mapping, and kept unresolved cases as abstentions in both modes. |
| [Exact administrative conflicts](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `a106a6c` | `8980c3d` | RED confirmed that Python overrode the deterministic abstention for the exact Đồng Nai input and both modes dropped Hoàn Kiếm. GREEN keeps the competing ward tags terminal and retains the mapped Hà Nội district in both modes. |

Each failing commit changes tests only. Each implementation is its direct child and keeps the tests unchanged. The temporal transition test in `5d094b2` and the road threshold CLI test in `0df8c5e` passed against existing behaviour. Grace selected the [capacity and whitespace interpretations](../README.md#documented-contract-and-demo-limitations) for the local follow-up. The [candidate verification](reproduce.md#candidate-verification) ties each recorded full-engine run to the revision tested.

## Numeric JSON follow-up

Grace directed the follow-up to use the public specification and independently derived cases. The earlier AI-assisted fix preserved integer arithmetic but tried to expand a short scientific-notation token into a huge integer. A read-only comparison of the two builds found the regression. In the newer build, the process exited before it could report the capacity rejection or read the next order.

Codex checked additional input classes using exact rational arithmetic without calling the team’s Python oracle. For the address extension, Codex labelled a separate synthetic panel from the public mapping before comparing the two builds. Both checks used temporary harnesses. The linked regressions and the [published evaluation command](extensions/address-nlp.md) provide the repository evidence.

## Review corrections while the author was away

The pull request review found address inputs that both parsers auto-accepted although the same tokens abstained in another order, case or punctuation. An agent (Claude Opus 5.5) working for the reviewer, @tw-thomas-hoang, wrote these pairs while the author, @gracephan-vn, was away. Each pair adds a metamorphic sensor next to its regression: a rewrite of an abstaining address must never return `:auto`.

| Change and regression | Test-only RED | GREEN | What the agent observed |
| --- | --- | --- | --- |
| [Dropped and competing explicit districts](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `ebd5260` | `24afd6e` | RED had 21 failures in each suite, including 15 reorderings that turned an abstention into `:auto`. The fix abstains on two district tags or a district of another province before any Python call. |
| [Uppercase and NFD administrative tags](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `63f29d0` | `2f65b0b` | RED had 8 deterministic and 12 hybrid failures. The fix normalises to NFC and folds Vietnamese capitals before it assigns a role. |
| [A ward hidden by a missing comma](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) and [hybrid integration](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj) | `e58e598` | `22cf8e8` | RED had 11 deterministic and 68 hybrid failures. The fix splits before a tag inside every part. A first attempt split `TP. Hà Nội` at `Hà`, because Java's default `\b` is ASCII-only; the existing Hà Nội test caught it. |

The 42-case evaluation stayed at the same full-match and precision figures after each implementation commit.

## Still to add

- **Participant verification.** The four participant calculations for pricing, merger compatibility, rejection precedence and duplicate replay are pending presentation preparation.
- **Human readability check.** Run the rule-representation blind-read check with a human reader to replace the self-judged model run in [rule-representation-comparison.md](experiments/rule-representation-comparison.md).
- **Split-delivery decisions.** The split stays a flag in the demo (confirmed by Thomas on 2026-12-11). If the split is ever built, its trigger, the transfer buffer, and what happens when a destination hub is full are still open for the team (see [split linehaul and last mile](extensions/split-linehaul-last-mile.md)).
- **Demo-day log.** Record how the team uses AI during the 10-minute live rule change at the presentation.
