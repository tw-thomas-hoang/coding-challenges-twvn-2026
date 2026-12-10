# Reproduce the AI work and experiments

| Brief | Saved instructions | Activity trail before / after | Outcome package before / after | Evidence needed and original location |
| --- | --- | --- | --- | --- |
| [adr-writer](ai-briefs/adr-writer.md) | present / present | missing / missing | broken / broken | No activity journal; legacy experiment commands include removed prototype paths. |
| [adr-0002-deepen](ai-briefs/adr-0002-deepen.md) | present / present | missing / missing | broken / broken | No activity journal; Criterium and historical source reconstruction are incomplete. |
| [experiments-curation](ai-briefs/experiments-curation.md) | present / present | missing / missing | broken / broken | Archived spikes exist, but source audits found non-runnable historical commands. |
| [extensions-explorer](ai-briefs/extensions-explorer.md) | present / present | missing / missing | broken / broken | Proposal pages exist; several original research scripts remain outside the repository. |
| [policy-reframe](ai-briefs/policy-reframe.md) | present / present | missing / missing | broken / broken | Rule-representation spikes exist; disabled-engine and enabled-policy runs have different scope. |
| [market-norms](ai-briefs/market-norms.md) | present / present | missing / missing | broken / broken | Carrier links exist; rule-representation reruns use a removed working directory. |
| [adr-0009](ai-briefs/adr-0009.md) | present / present | missing / missing | broken / broken | ADR and experiment exist; the spike README requires a removed prototype folder. |
| [adr-review](ai-briefs/adr-review.md) | present / present | missing / present | missing / present | 150 findings and summary are in $TMPDIR/cc4-adr-review/. |
| [adr-rework](ai-briefs/adr-rework.md) | present / present | missing / present | broken / broken | Resolution log is outside repo; pipe variants and feeder were not archived. |
| [cold-reader](ai-briefs/cold-reader.md) | present / present | missing / present | missing / present | Mental map and confusions are in $TMPDIR/cc4-cold-read/. |
| [controls-and-checks](ai-briefs/controls-and-checks.md) | present / present | missing / missing | present / present | Current AGENTS.md, scripts, and bb test:checks implement the outcome. |
| [fixture-planning](ai-briefs/fixture-planning.md) | present / present | missing / present | missing / present | Plan and coverage are in $TMPDIR/cc4-fixture-plan/. |
| [planner-session-context](ai-briefs/planner-session-context.md) | present / present | missing / present | missing / present | Updated plan and coverage are in $TMPDIR/cc4-fixture-plan/. |
| [test-first-engine-build](ai-briefs/test-first-engine-build.md) | present / present | missing / present | present / present | Built source and tests exist; red/green log is $TMPDIR/cc4-build-journal.md. |
| [adr-writer-2](ai-briefs/adr-writer-2.md) | present / present | missing / missing | missing / broken | Forwarded findings are in $TMPDIR/cc4-cold-read/for-cc4-adr.md. |
| [routing-deepening](ai-briefs/routing-deepening.md) | present / present | missing / missing | broken / broken | Original GraphHopper/Valhalla/tour research is not archived in owned folders. |
| [routing-extension-build](ai-briefs/routing-extension-build.md) | present / present | missing / present | broken / broken | Journal restored and city slices now recreated byte for byte; the cache spike still reads a removed map path and has no experiment record. |
| [ba-split-delivery](ai-briefs/ba-split-delivery.md) | present / present | missing / missing | missing / present | Both simulators recovered unchanged into a spike with an experiment record and an executed 1,000-line run; no activity journal exists. |
| [routing-ext-data](ai-briefs/routing-ext-data.md) | present / present | missing / present | broken / broken | Journal restored, city-slice recipe and isolated address setup now run cold; joint-tuning spike still lacks its own experiment record. |
| [cleanup-and-ai-writeup](ai-briefs/cleanup-and-ai-writeup.md) | present / present | missing / missing | present / present | Public briefs and Working with AI exist; no execution journal was captured. |

## Audit scope

The opening table preserves the pre-restoration audit and gives the state after importing the available evidence. It covers 20 briefs and three links per brief, or 60 links. Before restoration, 23 links were present, 26 were missing, and 11 were broken. After restoration, 36 are present, 12 are missing, and 12 are broken. New experiment records are counted in the field audit below.

A present link resolves inside the repository and supplies the required evidence. A missing link has no repository copy. A broken link resolves to an incomplete or non-runnable evidence package. An outcome package includes the output artifact and the commands, inputs, expected results, and prerequisites needed to check the outcome. Historical editorial output does not require a benchmark.

The baseline is not a claim that every historical agent saved a journal. The audit distinguishes retained red and green evidence from later reconstruction. Still, no failing run is invented.

### Experiment field audit

The brief table is a navigation summary, not the full reproduction grid. The following field audit uses the pre-import source audits. The 16 legacy records were not edited, so each legacy cell has the same status before and after restoration. The four new records show `before / after` explicitly.

Each experiment contributes five cells. Inputs include data files, seed or deterministic-generation assumptions, and tool/library versions. A command is broken when its documented invocation cannot reproduce all named comparisons. A present expected-output cell means the record states outcomes to compare; it does not mean the command works. A run-time cell requires an end-to-end rerun allowance. An inner-loop latency or one measured stage does not supply that allowance.

| Experiment | Spike | Exact command | Inputs, seeds, versions | Expected output | End-to-end run time |
| --- | --- | --- | --- | --- | --- |
| [board-lookup-binary-search](experiments/board-lookup-binary-search.md) | present | broken | broken | present | missing |
| [cold-setup-cost](experiments/cold-setup-cost.md) | present | broken | broken | present | missing |
| [domain-values-catch-unit-mixup](experiments/domain-values-catch-unit-mixup.md) | present | present | broken | present | missing |
| [domain-values-cost-under-three-percent](experiments/domain-values-cost-under-three-percent.md) | present | broken | broken | present | missing |
| [duckdb-asof-audit-speed](experiments/duckdb-asof-audit-speed.md) | present | broken | broken | present | missing |
| [duplicate-store-memory-per-order-id](experiments/duplicate-store-memory-per-order-id.md) | missing | broken | present | present | missing |
| [explain-a-quote-cost](experiments/explain-a-quote-cost.md) | present | broken | broken | present | missing |
| [flush-policy-interactive-pipe](experiments/flush-policy-interactive-pipe.md) | missing | broken | present | present | missing |
| [hub-scale-skew-and-burst](experiments/hub-scale-skew-and-burst.md) | present | broken | broken | present | missing |
| [independent-oracle-agrees](experiments/independent-oracle-agrees.md) | present | broken | broken | present | missing |
| [json-keeps-exact-decimals](experiments/json-keeps-exact-decimals.md) | present | broken | broken | present | missing |
| [jvm-version-choice](experiments/jvm-version-choice.md) | present | present | present | present | missing |
| [parallel-pricing-gain](experiments/parallel-pricing-gain.md) | present | broken | broken | present | missing |
| [refactor-gap-jfr-attribution](experiments/refactor-gap-jfr-attribution.md) | present | broken | broken | present | missing |
| [rule-representation-comparison](experiments/rule-representation-comparison.md) | present | broken | broken | present | missing |
| [virtual-threads-with-locking](experiments/virtual-threads-with-locking.md) | present | broken | broken | present | missing |
| [http-server-interrogation](experiments/http-server-interrogation.md) | missing / present | missing / present | missing / present | missing / present | missing / present |
| [http-stack-comparison](experiments/http-stack-comparison.md) | missing / present | missing / present | missing / present | missing / present | missing / present |
| [osm-city-extraction](experiments/osm-city-extraction.md) | missing / present | missing / present | missing / present | missing / present | missing / present |
| [split-linehaul-last-mile](experiments/split-linehaul-last-mile.md) | missing / present | missing / present | missing / present | missing / present | missing / present |

The combined denominator is 160 cells: 60 brief-level cells, 80 cells for the 16 existing experiment files, and 20 cells for the four new records (two HTTP, the city slices, and the split simulation). Before restoration, those four records were missing from the repository. The cells count evidence requirements, not independent defects; one absent input can also break its command.

| Full-grid status | Before | After |
| --- | ---: | ---: |
| present | 58 | 91 |
| missing | 64 | 30 |
| broken | 38 | 39 |

The legacy readiness table later in this guide gives each repair and its evidence. The coordinator later permitted repairs to legacy records where originals exist; this pass did not apply them, so every legacy cell keeps its status. This guide does not upgrade the original evidence.

## Read the evidence chain

A brief is the instruction given to an agent. A journal is the retained record of actions and results. An experiment tests a claim. A spike is the source used for that experiment, separate from the delivered engine. An Architecture Decision Record (ADR) explains the resulting choice. Delivery terms such as hub, board, capacity hold, and promised date are defined in [GLOSSARY.md](../GLOSSARY.md). JDK means Java Development Kit, the compiler and runtime used for the JVM experiments.

**Evidence flow, at artifact level:**

```mermaid
flowchart LR
  brief["Saved brief"] -->|"instructs"| journal["Activity journal"]
  journal -->|"records run"| experiment["Experiment record"]
  experiment -->|"names source and inputs"| spike["Spike folder"]
  spike -->|"provides exact command"| run["Rerun"]
  run -->|"compares with"| expected["Expected output"]
```

Not shown: a human policy decision, Git edit chronology, or the internal state of a language model. An editorial brief can end in a review artifact rather than a runnable spike.

The [journal archive](../dev/journals/README.md) explains source provenance and redaction. The build journals retain the original failing and passing commands and output lines. Red means a failing test; green means a passing test. A current green run cannot recreate the old failure or establish when an agent wrote the code.

### Trace each brief

The rows name retained evidence, not invented execution journals. "Not retained" means the original activity journal is unavailable. Read the experiment-readiness section before using an old command.

| Brief and instructions | Activity evidence | Experiment and source | Command and expected result |
| --- | --- | --- | --- |
| [ADR writer](ai-briefs/adr-writer.md) | Not retained; [ADR review resolutions](../dev/journals/adr-review/rework.toon) preserve later evidence corrections | [Experiment directory](experiments/) and [spikes](../dev/spikes/) | Commands belong to individual records; the readiness audit identifies broken ones. Model prose is not byte-reproducible. |
| [ADR 0002 deepening](ai-briefs/adr-0002-deepen.md) | Not retained; [unit-change record](experiments/domain-values-catch-unit-mixup.md) reports the trial | [Unit-change spike](../dev/spikes/domain-values-catch-unit-mixup/) and [representation costs](experiments/domain-values-cost-under-three-percent.md) | Run both commands in the unit-change record. Expected surcharge values are `2250` and `1350`; all three representations pass six assertions. Historical edit errors are reported, not newly observed. |
| [Experiment curation](ai-briefs/experiments-curation.md) | Not retained | [Experiment directory](experiments/) and [doc-check implementation](../scripts/last_minute/coding_challenge_4/checks/doc_links.clj) | `mise exec -- bb check:docs`; expected exit `0`. Structural success does not prove that old commands run. |
| [Extension exploration](ai-briefs/extensions-explorer.md) | Not retained | [Extension proposals](extensions/README.md); [rule-representation experiment](experiments/rule-representation-comparison.md) and [spike](../dev/spikes/rule-representation/) | Public source pages and policy examples can be inspected. Original routing and tour prototypes are not in the repository. |
| [Policy comparison](ai-briefs/policy-reframe.md) | Not retained | [Rule-representation experiment](experiments/rule-representation-comparison.md) and [spike README](../dev/spikes/rule-representation/README.md) | The README has four command groups. Restore its removed prototype working directory first; no current-source performance conclusion follows. |
| [Market research](ai-briefs/market-norms.md) | Not retained | [Capacity-hold sources](extensions/capacity-hold.md), [vehicle limits](extensions/vehicle-fit.md), and [rule spike](../dev/spikes/rule-representation/) | Open the cited carrier pages. Terms may have changed since the research. No model answer is a repeatable result. |
| [ADR 0009](ai-briefs/adr-0009.md) | Not retained | [ADR 0009](decisions/0009-where-business-rules-live.md), [comparison](experiments/rule-representation-comparison.md), and [spike](../dev/spikes/rule-representation/) | Check the decision against the recorded comparison. Enabled-policy timing and human readability remain outside the evidence. |
| [ADR review](ai-briefs/adr-review.md) | [Findings](../dev/journals/adr-review/findings.toon) and [summary](../dev/journals/adr-review/summary.md) | Editorial review, not a benchmark | Inspect all 150 rows and the four original blockers. A new review need not produce the same wording or severity. |
| [ADR rework](ai-briefs/adr-rework.md) | [Resolutions and amendments](../dev/journals/adr-review/rework.toon) | [Pipe-flush experiment](experiments/flush-policy-interactive-pipe.md); original spike missing | Reconcile each disposition with its cited ADR. Current pipe behavior is tested by `mise exec -- bb test:engine last-minute.coding-challenge-4.cli-and-flush-test`. Historical three-way timing is not fully replayable. |
| [Cold reader](ai-briefs/cold-reader.md) | [Mental map](../dev/journals/cold-reader/mental-map.md), [confusions](../dev/journals/cold-reader/confusions.toon), and [comment review](../dev/journals/cold-reader/comments-review.toon) | Editorial artifacts; [baseline oracle experiment](experiments/independent-oracle-agrees.md) supplies the performance context | Follow the map against source, then run the current commands below. The map covers successive historical snapshots, not only the current tree. |
| [Controls](ai-briefs/controls-and-checks.md) | No separate journal retained; [engine journal S0](../dev/journals/cc4-build-journal.md) records later guard verification | [Check implementations](../scripts/last_minute/coding_challenge_4/checks/) | `mise exec -- bb test:checks`; expected `Summary: 10 passed, 0 failed.` Full publication safety requires a maintainer's external denylist. |
| [Fixture planning](ai-briefs/fixture-planning.md) | [Plan](../dev/journals/fixture-planning/plan.md) and [coverage](../dev/journals/fixture-planning/coverage.tsv) | Planning artifact, followed by the [engine journal](../dev/journals/cc4-build-journal.md) | Read one row per acceptance criterion, then its named test. Planned commands and names are historical and can differ from the finished implementation. |
| [Planner context](ai-briefs/planner-session-context.md) | [Updated plan](../dev/journals/fixture-planning/plan.md) and [coverage](../dev/journals/fixture-planning/coverage.tsv) | The same planning artifact, not a second experiment | Check baseline-before-extensions ordering against the [engine journal](../dev/journals/cc4-build-journal.md). |
| [Test-first engine](ai-briefs/test-first-engine-build.md) | [Engine journal S0 to S8 and capacity hold](../dev/journals/cc4-build-journal.md) | [Independent oracle record](experiments/independent-oracle-agrees.md) and [oracle source](../dev/spikes/independent-oracle-agrees/oracle-work/oracle.py) are upstream validation inputs, not outputs of the build brief | Use the current baseline commands below. The load run expects `1000000` lines and SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`. |
| [ADR writer round 2](ai-briefs/adr-writer-2.md) | [Forwarded findings](../dev/journals/cold-reader/for-cc4-adr.md); no complete 18-row resolution journal retained | [Current ADRs](decisions/) and [book passage locators](../dev/journals/adr-review/rework.toon) | Compare each finding with the current text. NotebookLM cannot be replayed by a corrector. |
| [Routing research](ai-briefs/routing-deepening.md) | Not retained | [Geography](extensions/geography.md) and [vehicle fit](extensions/vehicle-fit.md) report seven prototype experiments | Original GraphHopper/Valhalla and tour scripts are not archived in an owned spike folder. The later in-process demo is not a replacement for the original comparison. |
| [Routing build](ai-briefs/routing-extension-build.md) | [Routing journal slices 1 to 10](../dev/journals/cc4-routing-journal.md) | [City-slice experiment](experiments/osm-city-extraction.md), [its spike](../dev/spikes/osm-city-extraction/README.md), [in-process spike](../dev/spikes/routing-inprocess-and-cache/), and [geography measurements](extensions/geography.md) | Follow **Prepare map data** below: two `MATCH` lines, then `bb test:routing` with `3` tests and `223` assertions, then the dual-city demo. The in-process cache spike still names the removed `data-ext/` directory. |
| [Split-delivery analysis](ai-briefs/ba-split-delivery.md) | No execution journal retained | [Split-linehaul experiment](experiments/split-linehaul-last-mile.md), [spike with both original simulators](../dev/spikes/split-linehaul-last-mile/README.md), and [business analysis](extensions/split-linehaul-last-mile.md) | Run the 1,000-line command in the experiment. Expected `Unique valid: 992`, Rule A `634`, and zero slip everywhere. The `606878` full-load figure stays reported; no million-order rerun is supplied. |
| [Extension data](ai-briefs/routing-ext-data.md) | [Routing journal slices 11 to 15](../dev/journals/cc4-routing-journal.md) | [Extension inputs](../data/ext/), [promise-tuning spike](../dev/spikes/routing-promise-joint-tuning/), [address cold start](../dev/spikes/address-cold-start/README.md), and [address evaluation](extensions/address-nlp.md) | `bash dev/spikes/address-cold-start/rerun.sh`; expected two tests, 16 assertions, and hybrid `full=39/42`, `auto=34/42`, `prec=34/34`. |
| [Cleanup and AI write-up](ai-briefs/cleanup-and-ai-writeup.md) | No separate execution journal retained | [Working with AI](working-with-ai.md) and [brief archive](ai-briefs/README.md) | `mise exec -- bb check:docs` and `mise exec -- bb check:public-safe-generic`; expected exit `0`, with the generic scan explicitly partial. |

### Additional HTTP evidence

The [HTTP interrogation experiment](experiments/http-server-interrogation.md) links the preserved examiner's report, request scripts, and concurrency checks in [its spike](../dev/spikes/http-server-interrogation/). The [HTTP stack comparison experiment](experiments/http-stack-comparison.md) links the contract suite, adapters, build recipe, and retained logs in [its spike](../dev/spikes/http-stack-comparison/).

Both packages run against Git commit `46cb165`, not the changing application source. The report and logs are historical evidence. A newly reconstructed wrapper is identified as reconstruction, not as an original agent command. The two experiment records state that registration happened after execution.

No saved original launch brief was found for either HTTP investigation. The examiner's retained report describes the questions and methods, but does not replace an exact prompt transcript. Neither HTTP experiment has a reciprocal ADR link yet. ADR 0006 is relevant to HTTP delivery; ADR 0009 is relevant to hold policy. The ADR owner must decide and add both links together.

## Reproduce everything

Run commands from `coding-challenges-twvn-2026/coding-challenge-4/last_minute/`, unless a block changes directory. Obtain the full repository, including `coding-challenge-4/data/`, `examples/`, `load/`, and Git history containing `46cb165`. A source archive without that commit is insufficient for the HTTP historical replays.

### Install prerequisites and separate downloads from timing

Install [mise](https://mise.jdx.dev/getting-started.html), Git, Bash, curl, gzip, tar, and `shasum` (standard on macOS; on Linux install the Perl `Digest::SHA` package that provides it). macOS supplies the latter utilities. The historical JVM script also uses macOS `gzcat` and `/usr/bin/time -l`; do not assume its resource fields work on Linux.

Run:

```bash
cd coding-challenge-4/last_minute
mise install
./run.sh --setup-only
```

The `cd` assumes your shell starts at the repository root. [mise.toml](../mise.toml) pins OpenJDK `25.0.2`, Clojure CLI `1.12.7.1681`, Babashka `1.13.230`, clj-kondo `2026.10.26`, uv `0.12.21`, and Python `3.14.7`. Babashka runs the repository's `bb` tasks. Clojure library versions are in [deps.edn](../deps.edn); the Clojure language is `1.12.7`.

First use needs network access to tool distributions, Maven Central, and Clojars. Budget several minutes for downloads, an estimate rather than a fixed timeout. The archived engine journal reports a `61.68 s` clean JDK 25 setup through its planning evidence; network conditions dominate. Setup is outside the challenge's 60-second quoting budget. Expected setup result is exit `0` and a built engine, not identical console wording.

### Run the current baseline


```bash
mise exec -- bb test:checks
mise exec -- bb check:engine
mise exec -- bb test:worked-examples
mise exec -- bb bench:load --with-oracle
```

| Step | Inputs and seed | Expected result | Planning allowance, not a new measurement |
| --- | --- | --- | --- |
| Check fixtures | Isolated temporary fixtures generated by [test_checks.clj](../scripts/last_minute/coding_challenge_4/checks/test_checks.clj); no random seed | `Summary: 10 passed, 0 failed.` | A few seconds |
| Engine tests | Repository `test/`; test-specific property seeds are defined there | Lint has zero errors and warnings; tests have zero failures and errors | About 5 to 15 seconds warm |
| Worked examples | `../data/` and `../examples/worked-examples.json`; no random seed | `Worked examples summary: 19/19 blocks passed (22 orders).` | About 5 to 15 seconds warm |
| Load and independent oracle | `../load/orders-1m.jsonl.gz`, `../load/data/`, and archived `oracle.py`; no new data generation | `1000000` output lines, engine under `60.00 s`, equal engine/oracle SHA-256, then `[load-bench] PASS` | About 30 to 60 seconds with a warm build; oracle time is separate |

The exact load checksum is in the engine-brief trace row. The load task creates and removes its output directory. So, use the current task for full-load agreement. It does not reproduce the old JVM timing.

For a smaller build outcome, read [the engine brief](ai-briefs/test-first-engine-build.md), the engine journal's checked-value slice, and [normalize_test.clj](../test/last_minute/coding_challenge_4/normalize_test.clj). Run its recorded green command:

```bash
mise exec -- bb check:engine last-minute.coding-challenge-4.normalize-test
```

Expected result is three tests, 51 assertions, zero failures, and zero errors. The earlier missing-namespace failure remains historical evidence in the journal. The build brief did not produce a separate experiment record.

The [unit-change experiment](experiments/domain-values-catch-unit-mixup.md) belongs to [the ADR 0002 deepening brief](ai-briefs/adr-0002-deepen.md), not the engine-build brief. Its original activity journal is missing. It is upstream design evidence for the rebuild, not a continuous build-agent transcript. Run its two commands with the pinned toolchain:

```bash
mise exec -- bash -c 'cd dev/spikes/domain-values-catch-unit-mixup && clojure -M -m threeway.live-change ../../../../data && CC4_DATA=../../../../data clojure -M:test -e "(require (quote threeway.live-cap-test) (quote [clojure.test :as t])) (let [r (t/run-tests (quote threeway.live-cap-test))] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"'
```

Expected live-change behavior is documented in that experiment. Plain maps return `37000` for the wrong-unit probe; checked unit records raise an assertion rather than accepting grams as money. The test suite expects `2250` before the cap date and `1350` after it. The shell wrapper makes test failures return nonzero; the original `clojure.test/run-tests` expression alone does not set the process exit status.

### Run the historical HTTP experiments

Use the complete commands in [HTTP interrogation](experiments/http-server-interrogation.md) and [HTTP stack comparison](experiments/http-stack-comparison.md). Their spike READMEs explain how a temporary checkout receives the historical source without modifying your working tree. Each record names the inputs, runtime, expected violations, and limits.

Run the deterministic concurrency sequence before the input probes. Run the stack contract before its small benchmark. A historical contract failure is expected evidence of a bug only when the adapter and failed assertions match the record. A missing class, failed download, occupied port, or different failure is not a successful reproduction.

Do not run the large-memory or long-idle lifecycle stress probes in an ordinary smoke check. Read their explicit resource limits first. Race winner counts and throughput are machine-dependent. The retained logs are not a promise of identical timing.

### Prepare map data, then routing and address work

Run these steps in order from `coding-challenge-4/last_minute/`. They recreate the two city slices that the routing code reads, then run the routing checks:

```bash
mise exec -- bb ext:fetch-osm
out=$(mktemp -d "${TMPDIR:-/tmp}/cc4-slices.XXXXXX")/slices
bash dev/spikes/osm-city-extraction/rerun.sh "$out"
cp "$out/hanoi-center.osm.pbf" "$out/hcmc-center.osm.pbf" .map-cache/
mise exec -- bb ext:fetch-osm
mise exec -- bb test:routing
mise exec -- bb ext:routing-demo
mise exec -- clojure -M:ext-routing dev/spikes/routing-promise-joint-tuning/tune_promise.clj
```

The first `ext:fetch-osm` downloads OpenStreetMap (OSM) data from Geofabrik, `vietnam-261209.osm.pbf`, about 320 MB, and checks SHA-256 `e950bfff…3ddf`. The slicer needs uv and the network once to install pyosmium `4.3.2`. It must print two `MATCH` lines; on `MISMATCH`, stop and report it rather than copying the files. The second `ext:fetch-osm` must print `SHA-256 verified` for all three files. The [city-slice experiment](experiments/osm-city-extraction.md) gives the provenance: the Hà Nội script was recovered unchanged, and the Hồ Chí Minh command comes from the routing agent's recall of its saved session. Equal bytes show the recipe works now. Equal bytes do not identify the historical pyosmium version, which nobody recorded.

Geofabrik may remove the dated file. In that case, obtain the same bytes elsewhere and pass `--source <file>` to `ext:fetch-osm`; a different extract fails the check. Map extracts and GraphHopper graph caches are not committed. GraphHopper `11.1` is the embedded street router; its first import builds `.map-cache/gh-cache` and is slower than the warm runs below.

The promise-tuning spike uses seeds `2026`, `101` to `105`, and `42` to `51`, as defined in its source. The archived journal slice 15 gives the reported held-out results. No empirical delivery data is claimed. The original in-process cache spike still reads `data-ext/hanoi-center.osm.pbf`; that stale path needs its owner's repair before its command works on the current tree.

For Vietnamese address normalization, run the isolated cold start:

```bash
bash dev/spikes/address-cold-start/rerun.sh
```

The wrapper calls `bb ext:setup-address-nlp --venv` with a new temporary directory, so it never touches an existing `.venv-address-nlp`. That task uses the mise pins, uv `0.12.21` and Python `3.14.7`, installs the hash-locked packages in [address-nlp-requirements.txt](../data/ext/address-nlp-requirements.txt), and fails unless the new interpreter reports `3.14.7`. The wrapper then runs `bb test:address` and `bb ext:address-eval` against that interpreter. First use downloads about two dozen wheels. Tests and evaluation use [the 42-case labeled set](../data/ext/address-eval-set.json), aliases, wards, and the supplied province and mapping files. Expected: `Ran 2 tests containing 16 assertions. 0 failures, 0 errors.` and the hybrid summary `full=39/42 (92.9%) | auto=34/42 (81.0%) prec=34/34 (100.0%)`. The evaluation does not assert those numbers itself, so compare them. Java prints native-access warnings from the Python bridge; they do not change results. Throughput varies by machine.

### Replay the remaining historical experiments

The following audit covers every pre-existing file in `docs/experiments/`. Each record already links its ADR, except where noted. A missing duration means the record does not meet the reproduction bar, even if the source appears runnable. `Reported` outputs below are historical expectations, not reruns from this restoration.

| Experiment and source | Exact entry in the record | Inputs, seed, and version | Expected evidence and run allowance | Readiness defect for its owner |
| --- | --- | --- | --- | --- |
| [Board lookup](experiments/board-lookup-binary-search.md), [spike](../dev/spikes/board-lookup-binary-search/) | `clojure -M -m spike.e1-e2-e3` inside spike | Seed `42`, 500 trials, 4 and 64 boards; JDK `21.0.2`, Criterium `0.4.6` | Reported 500/500 properties; latency spread not retained; duration missing | Source calls absent `lookup-sorted-map`, overwrites a lookup definition, requires a profiler alias not selected, and skips the board benchmark in `-main`. |
| [Cold setup](experiments/cold-setup-cost.md), [spike](../dev/spikes/cold-setup-cost/) | Prototype `./run.sh --setup-only` | Historical JDK 21; spike pin is major-only and includes `clj-kondo=latest` | Reported `81.6 s` setup; download time varies | Prototype launcher is absent; input named `one.jsonl` differs from archived `order-1.jsonl`; AppCDS recipe incomplete. |
| [Unit mix-up](experiments/domain-values-catch-unit-mixup.md), [spike](../dev/spikes/domain-values-catch-unit-mixup/) | `clojure -M -m threeway.live-change ../../../../data`, then its test command | Supplied data plus synthetic fuel boards; no random seed; historical JDK 21 and Malli `0.20.3` | `2250`/`1350`; six test assertions; warm allowance 3 to 10 seconds | Registration chronology, edit failures, and exact historical test time cannot be recreated from the finished code. No duration in the original record. |
| [Representation cost](experiments/domain-values-cost-under-three-percent.md), [spike](../dev/spikes/domain-values-cost-under-three-percent/) | Its Criterium and full-load commands | Requires local `orders-100k.jsonl` and `orders-1m.jsonl`; JDK 21 | Output checksum parity and warmed representation timings; allow minutes | No slice-creation command or complete run duration. Generate slices explicitly before execution; do not assume the files exist. |
| [DuckDB ASOF](experiments/duckdb-asof-audit-speed.md), [spike](../dev/spikes/duckdb-asof-audit-speed/) | `python3 bench_asof.py` | DuckDB `2.0.1`, supplied load and fuel boards; deterministic aggregate | Reported duplicate counts `4869` and `49884`; warm allowance under 5 seconds | Source hardcodes `$TMPDIR/cc4-spikes/orders-100k.jsonl`; no Python lock or slice command. Aggregate parity is not ordered per-order audit parity. |
| [Duplicate-store memory](experiments/duplicate-store-memory-per-order-id.md) | Historical jar and `<pid>` heap probe | One-million-order fixture; JDK 21 | Retained bytes per ID, not cumulative allocation; duration missing | No spike folder or jar recipe exists. A `dev/spikes/` mention passes the structural check but does not supply evidence. |
| [Trace cost](experiments/explain-a-quote-cost.md), [spike](../dev/spikes/explain-a-quote-cost/) | Its build and trace-enabled jar commands | Supplied load set; historical logs include JDK `17.0.2`, while prose says 21 | Byte-identical stdout and separate trace output; reported 5 to 11 seconds per run | Runtime provenance conflicts; fidelity verification, Clerk, and Portal commands are not preserved. |
| [Pipe flushing](experiments/flush-policy-interactive-pipe.md) | Named-pipe block and `<variant>.jar` | First three load orders; JDK `21.0.2` | Per-line policy shows 1, 2, then 3 lines; three-second waits; allow about 10 seconds per interactive variant | No spike folder, variant source, or complete build recipe. The current CLI tests prove current behavior, not the historical timing table. |
| [Hub skew and burst](experiments/hub-scale-skew-and-burst.md), [spike](../dev/spikes/hub-scale-skew-and-burst/) | Generator followed by `hubext.bench` | Seed `20251111`, generated hub and skew cases; JDK 21 | Scenario tables and slip distributions; full duration missing | Command consumes `real-100k.jsonl` that the generator does not create; no exact command for the real 1M row. |
| [Independent oracle](experiments/independent-oracle-agrees.md), [spike](../dev/spikes/independent-oracle-agrees/) | `python3 e6_diff.py` and oracle load command | Seeds `1`, `2`, `3`, 300 orders each; three datasets; historical JDK 21 | Zero differences across 900 orders, then full-load parity; historical 1M runs about 12 to 16 seconds | Differential script hardcodes temporary jars, Java, and datasets; no build recipe. Current `bb bench:load --with-oracle` is the supported full-load command. |
| [Exact decimals](experiments/json-keeps-exact-decimals.md), [spike](../dev/spikes/json-keeps-exact-decimals/) | `clojure -M -m spike.e1-e2-e3`, Java probe, then `clojure -M:fory -m spike.e3b-fory` | Seed `42`; Jsonista `1.0.2`, Charred `1.043`, Fory `1.7.3` | Reported parser matrices and exact-decimal behavior; duration missing | `:fory` alias and dependency are absent; 100k path is temporary and not generated. |
| [JVM choice](experiments/jvm-version-choice.md), [spike](../dev/spikes/jvm-version-choice/) | `./bench_jvms.sh ../../../..` inside spike | JVMs `21.0.2`, `25.0.2`, `27.0.1.1`; fixed load | `INSTALL`, `BUILD`, and `RUN` rows with identical output digests; allow minutes plus downloads | Script is self-contained but uses macOS utilities; no retained result log or full duration. Historical prose says latest patch while the script pins a release. |
| [Parallel pricing](experiments/parallel-pricing-gain.md), [spike](../dev/spikes/parallel-pricing-gain/) | `clojure -M:cp -m cp.bench` among its commands | 100k slice, batch `256`, several depot counts; JDK 21 | Equal output digest; historical 1M log about five seconds | `:cp` alias is absent; slice path is temporary. Only a partial timing log survives. |
| [Refactor attribution](experiments/refactor-gap-jfr-attribution.md), [spike](../dev/spikes/refactor-gap-jfr-attribution/) | `java -XX:StartFlightRecording ...` with prototype and refactor jars | 100k and 1M inputs; JDK 21 | Saved timing logs; allocation attribution requires fresh Java Flight Recorder files | Both jars, five ablation variants, build recipes, and original recordings are absent. Duration missing; inferred remainder is not causal attribution. |
| [Rule representations](experiments/rule-representation-comparison.md), [spike README](../dev/spikes/rule-representation/README.md) | Four README command groups | Statecharts `1.4.0`, O'Doyle `1.3.1`, test.check `1.1.1`; JDK 21 | Policy examples and reported cost tables; duration missing | Working directory was removed. Prototype is recoverable from `8179b68`, but README does not pin that commit. Reading cases are unmatched and the original judge was the authoring model. |
| [Virtual-thread locking](experiments/virtual-threads-with-locking.md), [spike](../dev/spikes/virtual-threads-with-locking/) | `clojure -J-XX:StartFlightRecording=filename=... -M -m vtlock.bench ../../../../load/data orders-100k.jsonl locking-park 5`, then `python3 jfr_pins.py` | Three modes, two warmups and five measured runs; JDK 21 versus 25 | `jdk=`, `median_ms=`, and `sha256=` rows plus pin counts; duration missing | No slice-creation or JDK-switching instructions, and no retained complete logs. Artificial sleep limits the conclusion. |

To create load slices where an owner supplies a repaired command, use:

```bash
work=$(mktemp -d "${TMPDIR:-/tmp}/cc4-inputs.XXXXXX")
gzip -dc ../load/orders-1m.jsonl.gz > "$work/orders-1m.jsonl"
head -n 100000 "$work/orders-1m.jsonl" > "$work/orders-100k.jsonl"
wc -l "$work/orders-100k.jsonl" "$work/orders-1m.jsonl"
```

Expected line counts are `100000` and `1000000`. Expanding the fixture takes seconds and uses several hundred megabytes. Record the input checksum and current Git commit before comparing timings. But creating these files does not repair hardcoded paths or absent code in a spike.

Two additional old check spikes have no experiment record. [Clock-free core](../dev/spikes/clock-free-core-check/) contains only sample source, and [mutation score](../dev/spikes/mutation-score-check/) lacks a documented entry command. ADR 0004 cites both. The checks owner must supply the invocation, expected violations or killed mutants, input path, and runtime. Do not equate either sample with the current tested purity guard.

## What cannot be reproduced

Model outputs vary between runs, even with the same prompt. Most historical launch settings and full action transcripts were not retained. The repository preserves the actual saved briefs and available journals; it cannot reconstruct unrecorded reasoning.

NotebookLM answers require the author's notebook and change with the service. Instead, inspect the cited book passages. The [ADR resolution log](../dev/journals/adr-review/rework.toon) names author, title, publisher, edition or release, heading, and evidence limits in `attribution_review`. Current ADRs also carry citations. The two Clojure books in the [cold-reader map](../dev/journals/cold-reader/mental-map.md) remain `NotebookLM-reported, chapter not verified` where no passage was inspected. A notebook summary is not an independent source.

Timings, race schedules, and cold download times vary by machine. Still, no new speed ranking follows from this restoration. Retained timings identify workloads and known limitations; a small smoke run establishes execution, not a comparative performance claim.

Every current check and test has a repository-local command. Seeded simulations and benchmark commands can be replayed only when their source, pinned dependencies, and inputs are complete. The audit above identifies exceptions. In particular, the original routing comparison, pipe variants, memory probe, and refactor ablations are not fully reproducible today. The split-delivery simulators now run, but only a 1,000-line run was executed; the million-order figures stay reported.

## Repairs outside this task's ownership

The repository is not yet a complete replay of every historical experiment. The owner boundaries prevent changing the legacy experiment records, application source, manifests, data, and ADRs in this task.

- Owners of existing experiments and spikes must repair each readiness defect in the table. Each experiment needs its spike path, exact command, input files, seeds, versions, expected output, and duration in the experiment file itself. A companion guide does not satisfy that file-level requirement.
- The routing owner must update the old map path in the in-process cache spike and add standalone records for the cache and joint-tuning spikes. Preserve and publish the original seven routing-research scripts and dependency pins, not only the later demo. The city-slice recipe is now in [its spike](../dev/spikes/osm-city-extraction/README.md); the routing owner may link it from the extension pages.
- The ADR owner must choose the decision informed by each HTTP experiment and add reciprocal links in one change. No new one-way experiment-to-ADR link is presented as complete.
- The evidence owner must recover missing original activity journals and the 18-row ADR-writer-round-2 dispositions if they exist. Do not replace absent records with fabricated red runs or synthetic transcripts.

## Observed reruns on 2026-12-10

These are integration runs after the replay source was complete, not copied historical results. Java was guarded at `25.0.2`. Dependencies were cached. Several commands ran concurrently on the same machine. Each duration is one wall-clock observation for planning, not a performance comparison or confidence interval.

| Command from `last_minute/` | Observed output | Exit | Wall time | Complete output |
| --- | --- | --- | --- | --- |
| `bash dev/spikes/http-stack-comparison/rerun.sh contract` | `\|**total pass**\|10/18\|18/18\|18/18\|`; exactly the eight documented JDK failures | 1, expected | 3.87 s | [Contract log](../dev/journals/reproduction-verification/http-stack-contract.log) |
| `HTTP_PORT=18281 bash dev/spikes/http-stack-comparison/rerun.sh smoke` | Six bursts, each `:n 500`, `:conc 16`, `:errors 0` | 0 | 15.50 s | [Smoke log](../dev/journals/reproduction-verification/http-stack-smoke.log) |
| `HTTP_PORT=18282 bash dev/spikes/http-server-interrogation/rerun.sh expiry-seq` | `capacity_g=80000`, `confirmed_g=160000`, `remaining_g=-80000` | 0; invariant violated | 4.13 s | [Expiry sequence](../dev/journals/reproduction-verification/http-expiry-sequence.log) |
| `HTTP_PORT=18283 bash dev/spikes/http-server-interrogation/rerun.sh input all` | Wrong-method GET holds and DELETE books; encoded-slash booking succeeds; malformed escapes return HTML 400 | 0; historical violations observed | 2.22 s | [Request probes](../dev/journals/reproduction-verification/http-input-probes.log) |
| `HTTP_PORT=18284 bash dev/spikes/http-server-interrogation/rerun.sh life paths` | Root returns HTML 404; a `/hub-state` suffix returns JSON 200 | 0 | 2.66 s | [Socket probe](../dev/journals/reproduction-verification/http-lifecycle-paths.log) |
| `bash dev/spikes/http-server-interrogation/rerun.sh inprocess occupied` | `second start java.net.BindException: Address already in use`; first server still returns 200 | 0 | 2.17 s | [In-process probe](../dev/journals/reproduction-verification/http-lifecycle-occupied.log) |
| Unit-change command under **Run the current baseline**, copied from the experiment with a failing-test exit wrapper | All three options report `2250` then `1350`; plain maps accept the wrong unit as `37000`; records raise `AssertionError`; `Ran 3 tests containing 6 assertions. 0 failures, 0 errors.` | 0 | 3.86 s | [Complete experiment output](../dev/journals/reproduction-verification/unit-change.log) |
| `bash dev/spikes/osm-city-extraction/rerun.sh <new-dir>` | `51,965` nodes and `14,922` ways for Hà Nội; `44,119` and `12,730` for Hồ Chí Minh; two `MATCH` lines | 0 | 47.85 s | [Slice log](../dev/journals/reproduction-verification/osm-city-slices.log) |
| `bb ext:fetch-osm`, `bb test:routing`, `bb ext:routing-demo` | Three `SHA-256 verified` lines; `Ran 3 tests containing 223 assertions. 0 failures, 0 errors.`; demo for both cities | 0, 0, 0 | 1.01 s, 2.28 s, 2.77 s | [Routing log](../dev/journals/reproduction-verification/routing-cold-path.log) |
| `bash dev/spikes/address-cold-start/rerun.sh` | Fresh venv on Python `3.14.7`; `Ran 2 tests containing 16 assertions. 0 failures, 0 errors.`; hybrid `full=39/42`, `auto=34/42`, `prec=34/34` | 0 | 12.79 s, wheels cached | [Address log](../dev/journals/reproduction-verification/address-cold-path.log) |
| Split simulation with a new `--output` directory | `Unique valid: 992`, Rule A `634`, B `236`, C `301`; zero slip in every summary; manifest `status: complete` | 0 | 0.16 s | [Run log](../dev/journals/reproduction-verification/split-leg-scaled-1000.log) and [manifest](../dev/spikes/split-linehaul-last-mile/evidence/scaled-1000/manifest.json) |

The stack contract was reproduced end to end using only the setup and command in its experiment file. The unit-change experiment also ran both its executable trial and its test namespace. Neither run recreates a historical edit sequence. The routing run reused the author's GraphHopper cache in `.map-cache/gh-cache`; the slices it read are byte-identical to the newly created ones. A cold graph import was not timed.

A fresh Google Gemini session then reran the city slicing, routing, isolated address setup, and split simulation from this guide alone. All four paths exited `0` with matching hashes, counts, and stdout digests. It reported four documentation defects: an unredacted user name in the recall file, uv missing from the pin list, an unnamed `shasum` prerequisite, and two stale sentences. All four are fixed. See [the reader report](../dev/journals/reproduction-verification/cold-reader-gemini-recovery.md) and [its command records](../dev/journals/reproduction-verification/cold-reader-recovery-commands.json). The report predates those fixes, and no later independent PASS is claimed. Its runs used cached wheels, Maven artifacts, and the warm graph cache, so cold network installs remain unproven.

The [first reconstructed input run](../dev/journals/reproduction-verification/http-input-probes-before-isolation.log) exposed a fixture defect. An unreleased hold from finding `F6` filled the day later used by findings `F9` and `F10`. That hold hid their intended observations. Separate fixture days fixed the probe interaction. The final request log above was captured after that source edit. The historical adapter and the imported original request script were not changed.

No out-of-memory stress, long idle stall, full historical load benchmark, map import, or current application regression suite was run in this restoration. Remaining reconstructed lifecycle modes are documented but not newly verified. The archived concurrency harness emits a Clojure warning about its external source path; the saved copy redacts the local prefix. That warning does not change the observed responses.

## Independent cold-reader check

A fresh Google Gemini 4 Neon High session received only this guide as its entry document. It followed the links and ran the checked-value trial, the journal's normalization check, the historical stack contract, the framework-only contract, and the small stack smoke. The [reader report](../dev/journals/reproduction-verification/cold-reader-gemini.md) and [executed-command records](../dev/journals/reproduction-verification/cold-reader-commands.json) preserve the evidence.

The reader reproduced all chosen runtime expectations. It still returned `ISSUES`, correctly. It found an incorrect brief-to-experiment relationship, missing expected JDK failure names, and an inaccurate inner command that would encounter mise trust prompts. The guide now separates the build check from the upstream ADR experiment. The stack experiment now lists all eight historical failures and shows the plain Clojure command used after tool resolution. No application source or authorization setting changed.

The reader also confirmed legacy gaps in the unit-change record and the absent ADR backlink. Those remain owner actions. The first reader attempt timed out without a verdict; [the incomplete-attempt log](../dev/journals/reproduction-verification/cold-reader-first-attempt.log) is retained. The successful reader report predates the documentation fixes. No post-fix independent PASS is claimed.
