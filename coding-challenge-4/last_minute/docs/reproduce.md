# Reproduce `last_minute` from an empty clone

Run every command from `coding-challenges-twvn-2026/coding-challenge-4/last_minute/` unless a block changes directory. Clone the submission branch with its full history. Set `team_fork` to the URL of the team fork before running these commands.

```sh
git clone --single-branch --branch coding-challenge-4/last_minute "$team_fork" cc4-submission
cd cc4-submission/coding-challenge-4/last_minute
git rev-parse HEAD
git show --stat a13071c d974bd7
```

The two revisions passed to `git show` identify the test for the numeric-token regression and its implementation. Use the [submission revision map](submission-revision-map.md) to find the reachable revision for an older reference. The clone includes the public `data/`, `examples/` and `load/` folders and historical commits `8179b68` and `46cb165` for the optional replays in Step 5.

## Step 1: Install prerequisites and build the engine

Before starting, install [mise](https://mise.jdx.dev/getting-started.html), Git, Bash, `curl`, `gzip`, `tar`, and `shasum` (preinstalled on macOS; on Linux install the Perl `Digest::SHA` package). First run requires network access to tool distributions, Maven Central, and Clojars.

Why these tools are pinned in [mise.toml](../mise.toml):
- OpenJDK `25.0.2` (the Java Development Kit, JDK) and Clojure CLI `1.12.7.1681` build and run the judged uberjar (`target/last-minute-engine.jar`).
- Babashka `1.13.230` runs all `bb` verification and extension tasks in [bb.edn](../bb.edn).
- `clj-kondo` `2026.10.26` enforces the clock-free purity hook in `core.*`.
- `uv` `0.12.21` and Python `3.14.7` support the optional OpenStreetMap (OSM) city slicer and the isolated `libpython-clj` natural language processing (NLP) address extension. Running `./run.sh --setup-only` invokes `mise install`, so all six pinned tools install together even if you run only the judged engine.

Run the one-time setup:

```bash
mise install
./run.sh --setup-only
```

Expect exit `0` with stderr confirming `java` and `target/last-minute-engine.jar` are ready (exact console wording varies by `mise` cache state). Budget several minutes on a cold network download, or about `5` to `15` seconds warm. Setup sits outside the 60-second quoting budget ([ADR 0001](decisions/0001-language-runtime-and-delivery.md)).

Concurrent launches share a build lock. Each build uses a private staging directory and replaces the JAR only after compilation and packaging succeed. A failed rebuild leaves the previous JAR available.

## Step 2: Confirm the toolchain and check scripts

Once Step 1 succeeds, confirm the pinned versions and run the seeded check-script fixtures:

```bash
mise exec -- java -version
mise exec -- bb --version
mise exec -- clojure --version
mise exec -- python3 --version
mise exec -- bb test:checks
```

Expect Java `25.0.2`, Babashka `1.13.230`, Clojure CLI `1.12.7.1681`, Python `3.14.7`, and `Summary: 12 passed, 0 failed.` (exit `0`). That verification takes about `2` to `5` seconds.

## Step 3: Reach the judged checksum (`320e51cf...`)

With Step 2 passing and `../data/`, `../examples/worked-examples.json`, and `../load/` in place, run the three baseline checks:

```bash
mise exec -- bb check:engine
mise exec -- bb test:worked-examples
mise exec -- bb bench:load --with-oracle
```

| Command | Inputs | Expected output | Run time (warm) |
| --- | --- | --- | --- |
| `mise exec -- bb check:engine` | `src/` and `test/` (engine + dependency-free extension tests) | `clj-kondo` reports `0` errors and `0` warnings; all `test/` suites pass with `0` failures, `0` errors, and no reflection warnings | `5` to `15` seconds |
| `mise exec -- bb test:worked-examples` | `../data/` and `../examples/worked-examples.json` | `Worked examples summary: 19/19 blocks passed (22 orders).` | `5` to `15` seconds |
| `mise exec -- bb bench:load --with-oracle` | `../load/orders-1m.jsonl.gz`, `../load/data/`, and `dev/spikes/independent-oracle-agrees/oracle-work/oracle.py` | `1000000` lines, engine under `60.00 s`, engine and oracle SHA-256 both equal `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`, then `[load-bench] PASS` | `30` to `60` seconds total (engine ~`10 s`, Python oracle `15` to `25 s`) |

On the default `../load` fixture, `load_bench.clj` asserts SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4` directly (pass `--expected-sha <sha>` for a custom pin, or a custom load directory / `--no-expected-sha` for replacement judge data), and `--with-oracle` fails loudly on any engine/oracle SHA-256 or line-count mismatch.

For release verification, record the exact commit with `git rev-parse HEAD` in a clean checkout of the integrated branch. Run setup and the three baseline checks above, then run `mise exec -- bb check:docs` and `mise exec -- bb check:public-safe`. The scan covers local paths only. Review Git author and committer metadata separately before making the fork public.

### Candidate verification

Each row identifies the revision tested or its reachable counterpart on the submission branch. The [revision map](submission-revision-map.md) links the original and integrated SHAs. See the [documented limits](../README.md#documented-contract-and-demo-limitations) before using replacement data.

| Tested revision | Engine checks | Public worked examples | Million-order benchmark |
| --- | --- | --- | --- |
| `a35ab06` (recorded on `7b6fa3e`) | 42 tests, 367 assertions passed | 19 blocks passed | 10.75 s after setup, matching Python oracle output |
| `6eaa437` (recorded on `6046b07`) | 44 tests, 377 assertions passed | 19 blocks, 22 orders passed | 10.87 s including decompression and excluding setup. Both implementations emitted 1,000,000 lines and matched the canonical SHA-256 above |
| `5d550a0` (recorded on `ac01447`) | 48 tests, 430 assertions passed | 19 blocks, 22 orders passed | 11.25 s including decompression and excluding setup. Both implementations emitted 1,000,000 lines with byte-identical output and the canonical SHA-256 above |
| `dba172497deb6daaf23da7ae007498b34fe7e7e6` | 60 tests, 1,148 assertions passed | 19 blocks, 22 orders passed | 11.11 s including decompression and excluding setup. The engine and oracle matched the canonical digest across 1,000,000 lines. |
| `08466b1ac85dfc6d6cca49c0d99c6a0ecb7ada7d` | 61 tests, 1,153 assertions passed. Lint reported zero warnings and errors. | 19 blocks, 22 orders passed | 11.02 s including decompression and excluding setup. The engine and oracle matched the canonical digest across 1,000,000 lines. |

The [README setup example](../README.md#run-the-submission) describes a separate run on `2d2565f` (reachable as `b566443`) using decompressed input. The fresh export of the original `ac01447` revision (reachable as `5d550a0`) built its JAR in 5.78 s with tools and dependencies cached. The same export passed the documentation check, the 12 check-script fixtures, the HTTP suite (10 tests, 112 assertions) and the hybrid address suite (3 tests, 18 assertions). The map-dependent suite was outside this rerun.

On the fresh clone of `08466b1`, the HTTP suite passed 11 tests and 117 assertions, the routing suite passed 4 tests and 243 assertions, and the hybrid address suite passed 14 tests and 879 assertions. The 12 check-script fixtures passed. The national OSM extract and both cached city slices matched their pinned SHA-256 values. The HTTP race, live routing demo, promise tuning and five-act story completed. The [42-case address panel](extensions/address-nlp.md#evaluation-on-labelled-addresses) matched the integrated branch's counts. The subsequent evidence update changes documentation only.

## Step 4: Verify each current extension

The extensions live behind isolated `deps.edn` aliases (`:ext-http`, `:ext-routing`, `:ext-address-nlp`) and never modify `./run.sh`.

### Step 4a: Current Jetty 12 capacity-hold HTTP server

After Step 2 passes (with network access for first-time `:ext-http` and `:ext-http-test` Maven dependencies), run the automated contract suite and bounded live race:

```bash
mise exec -- bb test:http
mise exec -- bb ext:demo
```

Expect `bb test:http` to pass all contract, adversarial, 64-shop race, and concurrent `test.check` tests with `0` failures, `0` errors, and zero reflection warnings, and expect `bb ext:demo` to finish its loopback Jetty 12 last-room race with zero over-allocation (exit `0`). Warm runs take about `5` to `15` seconds.

To exercise the live HTTP server manually (`ext:serve`), start the loopback server in one terminal (`mise exec -- bb ext:serve 8080 ../data`), probe it from a second terminal, and stop it with `Ctrl-C`:

```bash
curl -i "http://localhost:8080/hub-state?vehicle=motorbike&hub=H%C3%A0%20N%E1%BB%99i&day=2025-07-01"
```

Expect HTTP `200`, a JSON body containing `capacity_g`, `confirmed_g`, `active_held_g`, and `remaining_g`, and response header `X-Hold-Durability: volatile-in-memory`.

### Step 4b: Map slices and GraphHopper routing

With Step 2 passing, `uv` available, and network access for Geofabrik (~`320 MB` extract), `pyosmium 4.3.2`, and `:ext-routing` Maven dependencies on first use, fetch the national extract, slice both cities, verify all three files, and run the routing suite:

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

Check each stage in order:
- First `bb ext:fetch-osm` prints `SHA-256 verified: .map-cache/vietnam-261209.osm.pbf e950bfff45f3f4c2083d8b66be3e16b5fa3f6a2faa5c4d1c097bd8f9b9273ddf`. Fetching the national extract alone is necessary but insufficient for live city routing; stop if the slicer prints `MISMATCH`.
- The slicer script prints two `MATCH` lines for `hanoi-center.osm.pbf` and `hcmc-center.osm.pbf`.
- Second `bb ext:fetch-osm` prints three `SHA-256 verified` lines.
- The routing suite (`bb test:routing`) prints `Ran 4 tests containing 243 assertions. 0 failures, 0 errors.`
- The routing demo (`bb ext:routing-demo`) prints five sections for both Hà Nội and Hồ Chí Minh City, with flagged sample orders (`DEMO-TRUCK-PEAK-02`, `DEMO-FLAG-ALLEY-04`) showing `route=skipped-flagged` and assigned orders using city-calibrated `p90` models.
- The tuning script (`tune_promise.clj`) completes the multi-seed joint tuning grid (seeds `2026`, `101` to `105`, `42` to `51`) and exits `0`.

First OSM download and slicing take `1` to `5` minutes depending on network; warm `test:routing` and `ext:routing-demo` take `3` to `10` seconds each.

If Geofabrik removes `vietnam-261209.osm.pbf`, supply the same bytes locally via `mise exec -- bb ext:fetch-osm --source <file>`. Downloads and local copies enter the cache only after SHA-256 verification; an interrupted download can be retried. Map extracts and `.map-cache/gh-cache/` are gitignored.

The [in-process cache spike](../dev/spikes/routing-inprocess-and-cache/) uses the installed `.map-cache/` extracts and effective ban areas. Check fixture generation without maps using:

```bash
mise exec -- clojure -M:ext-routing -i dev/spikes/routing-inprocess-and-cache/bench_routing.clj -e '(bench-routing/-main "--fixtures-only")'
```

Expect both fixture generators to complete without opening a router. Follow the spike README for map-backed measurements.

### Step 4c: Vietnamese address normalization (`libpython-clj`)

With Step 2 passing, `uv` and Python `3.14.7` installed via `mise`, and network access for ~two dozen Python wheels on first run, run the isolated cold-start verification:

```bash
bash dev/spikes/address-cold-start/rerun.sh
```

To create a persistent local venv at `.venv-address-nlp/` for interactive use instead of a temporary directory, run `mise exec -- bb ext:setup-address-nlp`, then `mise exec -- bb test:address` and `mise exec -- bb ext:address-eval`.

An existing environment must contain `pyvenv.cfg` and use the pinned Python version. Every setup invocation reruns the hashed dependency installation, including retries after a failed install. `--force` rebuilds recognized environments only; unrelated directories and directory symlinks are refused.

Expect `0 failures, 0 errors.` Compare the evaluation summary with the [42-case observations](extensions/address-nlp.md#evaluation-on-labelled-addresses). `ext:address-eval` prints the figures. Java native-access warnings from `libpython-clj` are expected. Budget `10` to `30` seconds with cached wheels, or `1` to `2` minutes on cold wheel download.

### Step 4d: Full five-act story demo

After Steps 4a and 4b complete (so both city slices sit in `.map-cache/` for Act 2), run the five-act demonstration:

```bash
mise exec -- bb ext:story-demo
```

Expect five acts on stdout: deterministic address parsing with personally identifiable information (PII) redaction, dual-city vehicle-fit and live GraphHopper street routes (`truck@07:30=snap-rejected`), per-city `p90` promises on a 6-minute base leg, a 16-shop Jetty 12 race (`winners=1 conflicts=15 remaining_g=0`) with four printed adversarial HTTP statuses, and the zero-code-edit JSON motorbike cap reload from `20 kg` to `30 kg`, ending with `Story demo complete.` Because the story driver prints outcomes rather than asserting them, rely on `bb test:http` and `bb test:routing` for pass/fail proof. Warm runs take about `5` seconds.

## Step 5: Optional historical experiments

Use these commands only when auditing earlier design decisions or historical bug reports. None of them modify the delivered engine.

### Focused engine slice and ADR 0002 unit-change trial

With Step 2 passing, run the normalization slice test and the ADR 0002 unit-change spike:

```bash
mise exec -- bb check:engine last-minute.coding-challenge-4.normalize-test
mise exec -- bash -c 'cd dev/spikes/domain-values-catch-unit-mixup && clojure -M -m threeway.live-change ../../../../data && CC4_DATA=../../../../data clojure -M:test -e "(require (quote threeway.live-cap-test) (quote [clojure.test :as t])) (let [r (t/run-tests (quote threeway.live-cap-test))] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"'
```

Expect `normalize-test` to pass `4` tests and `73` assertions (`0` failures, `0` errors). In `threeway.live-change`, plain maps return `37000` for the wrong-unit probe while checked records raise an `AssertionError`; `threeway.live-cap-test` expects `2250` before the cap date and `1350` after it (`Ran 3 tests containing 6 assertions. 0 failures, 0 errors.`). Warm runs take about `5` to `10` seconds.

### Historical HTTP interrogation and stack comparison (commit `46cb165`)

With full Git history containing commit `46cb165`, the `mise` toolchain installed, and a free loopback port (`HTTP_PORT`), follow the complete recipes in [HTTP interrogation](experiments/http-server-interrogation.md) and [HTTP stack comparison](experiments/http-stack-comparison.md) (for example, `HTTP_PORT=18080 bash dev/spikes/http-server-interrogation/rerun.sh expiry-seq` and `bash dev/spikes/http-stack-comparison/rerun.sh contract`).

The wrapper extracts commit `46cb165` into a temporary directory without touching your working tree. Still, a historical contract failure is expected evidence only when the adapter and failed assertions match the record (for example, `10/18` on legacy JDK `HttpServer` versus `18/18` on Jetty/Undertow, or `confirmed_g=160000`, `remaining_g=-80000` in `expiry-seq`). Skip large-memory or long-idle stress probes during smoke checks. Warm bounded probes take `3` to `20` seconds each.

### Remaining historical experiments and load-slice helper

To expand load slices when running historical spikes that expect uncompressed `.jsonl` files, run:

```bash
work=$(mktemp -d "${TMPDIR:-/tmp}/cc4-inputs.XXXXXX")
gzip -dc ../load/orders-1m.jsonl.gz > "$work/orders-1m.jsonl"
head -n 100000 "$work/orders-1m.jsonl" > "$work/orders-100k.jsonl"
wc -l "$work/orders-100k.jsonl" "$work/orders-1m.jsonl"
```

Expected line counts are `100000` and `1000000` (a few seconds, several hundred MB of temporary disk space).

The legacy readiness table in Appendix B below lists every historical experiment file in `docs/experiments/`, its exact command, inputs, expected evidence, and known readiness defects.

---

## Appendix A: Agent provenance and evidence audit

The opening table preserves the pre-restoration audit and gives the state after importing the available evidence. It covers 20 briefs and three links per brief, or 60 links. Before restoration, 23 links were present, 26 were missing, and 11 were broken. After restoration, 36 are present, 12 are missing, and 12 are broken. New experiment records are counted in the field audit below.

| Brief | Saved instructions | Activity trail before / after | Outcome package before / after | Evidence needed and original location |
| --- | --- | --- | --- | --- |
| [adr-writer](ai-briefs/adr-writer.md) | present / present | missing / missing | broken / broken | No activity journal; legacy experiment commands include removed prototype paths. |
| [adr-0002-deepen](ai-briefs/adr-0002-deepen.md) | present / present | missing / missing | broken / broken | No activity journal; Criterium and historical source reconstruction are incomplete. |
| [experiments-curation](ai-briefs/experiments-curation.md) | present / present | missing / missing | broken / broken | Archived spikes exist, but source audits found non-runnable historical commands. |
| [extensions-explorer](ai-briefs/extensions-explorer.md) | present / present | missing / missing | broken / broken | Proposal pages exist; several original research scripts remain outside the repository. |
| [policy-reframe](ai-briefs/policy-reframe.md) | present / present | missing / missing | broken / broken | Rule-representation spikes exist; disabled-engine and enabled-policy runs have different scope. |
| [market-norms](ai-briefs/market-norms.md) | present / present | missing / missing | broken / broken | Carrier links exist; rule-representation reruns use the first prototype kept in Git history at `8179b68`. |
| [adr-0009](ai-briefs/adr-0009.md) | present / present | missing / missing | broken / broken | ADR and experiment exist; the spike README restores the first prototype from Git commit `8179b68`. |
| [adr-review](ai-briefs/adr-review.md) | present / present | missing / present | missing / present | 150 findings and summary are in `$TMPDIR/cc4-adr-review/`. |
| [adr-rework](ai-briefs/adr-rework.md) | present / present | missing / present | broken / broken | Resolution log is outside repo; pipe variants and feeder were not archived. |
| [cold-reader](ai-briefs/cold-reader.md) | present / present | missing / present | missing / present | Mental map and confusions are in `$TMPDIR/cc4-cold-read/`. |
| [controls-and-checks](ai-briefs/controls-and-checks.md) | present / present | missing / missing | present / present | Current `AGENTS.md`, scripts, and `bb test:checks` implement the outcome. |
| [fixture-planning](ai-briefs/fixture-planning.md) | present / present | missing / present | missing / present | Plan and coverage are in `$TMPDIR/cc4-fixture-plan/`. |
| [planner-session-context](ai-briefs/planner-session-context.md) | present / present | missing / present | missing / present | Updated plan and coverage are in `$TMPDIR/cc4-fixture-plan/`. |
| [test-first-engine-build](ai-briefs/test-first-engine-build.md) | present / present | missing / present | present / present | Built source and tests exist; red/green log is `$TMPDIR/cc4-build-journal.md`. |
| [adr-writer-2](ai-briefs/adr-writer-2.md) | present / present | missing / missing | missing / broken | Forwarded findings are in `$TMPDIR/cc4-cold-read/for-cc4-adr.md`. |
| [routing-deepening](ai-briefs/routing-deepening.md) | present / present | missing / missing | broken / broken | Original GraphHopper/Valhalla/tour research is not archived in owned folders. |
| [routing-extension-build](ai-briefs/routing-extension-build.md) | present / present | missing / present | broken / broken | Journal restored and city slices now recreated byte for byte; the cache spike still reads a removed map path and has no experiment record. |
| [ba-split-delivery](ai-briefs/ba-split-delivery.md) | present / present | missing / missing | missing / present | Both simulators recovered unchanged into a spike with an experiment record and an executed 1,000-line run; no activity journal exists. |
| [routing-ext-data](ai-briefs/routing-ext-data.md) | present / present | missing / present | broken / broken | Journal restored, city-slice recipe and isolated address setup now run cold; joint-tuning spike still lacks its own experiment record. |
| [cleanup-and-ai-writeup](ai-briefs/cleanup-and-ai-writeup.md) | present / present | missing / missing | present / present | Public briefs and Working with AI exist; no execution journal was captured. |

A present link resolves inside the repository and supplies the required evidence. A missing link has no repository copy. A broken link resolves to an incomplete or non-runnable evidence package. An outcome package includes the output artifact and the commands, inputs, expected results, and prerequisites needed to check the outcome. Historical editorial output does not require a benchmark. The baseline does not claim that every historical agent saved a journal; no failing run is invented.

### Experiment field audit

The following field audit uses the pre-import source audits. The 16 legacy records were not edited during restoration, so each legacy cell has the same status before and after restoration. The four new records show `before / after` explicitly.

Each experiment contributes five cells. Inputs include data files, seed or deterministic-generation assumptions, and tool/library versions. A command is broken when its documented invocation cannot reproduce all named comparisons. A present expected-output cell means the record states outcomes to compare; it does not mean the command works. A run-time cell requires an end-to-end rerun allowance.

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
| [http-load-and-replicas](experiments/http-load-and-replicas.md) | missing / present | missing / present | missing / present: spike-local `mise.toml` pins k6 `0.57.0` (load generator), Caddy `2.11.9` (balancer), async-profiler `4.2` (CPU profile), Maven `3.9.9` with Gatling `3.13.4`, Kotlin `2.2.20` and HdrHistogram `2.2.2` (generator comparison); seed `20251111` | missing / present | missing / present |

The combined denominator is 160 cells: 60 brief-level cells, 80 cells for the 16 existing experiment files, and 20 cells for the four new records (two HTTP, the city slices, and the split simulation).

| Full-grid status | Before | After |
| --- | ---: | ---: |
| present | 58 | 91 |
| missing | 64 | 30 |
| broken | 38 | 39 |

### Read the evidence chain

A brief is the instruction given to an agent. A journal is the retained record of actions and results. An experiment tests a claim. A spike is the source used for that experiment, separate from the delivered engine. An Architecture Decision Record (ADR) explains the resulting choice. Delivery terms such as hub, board, capacity hold, and promised date are defined in [GLOSSARY.md](../GLOSSARY.md).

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

| Brief and instructions | Activity evidence | Experiment and source | Command and expected result |
| --- | --- | --- | --- |
| [ADR writer](ai-briefs/adr-writer.md) | Not retained; [ADR review resolutions](../dev/journals/adr-review/rework.toon) preserve later evidence corrections | [Experiment directory](experiments/) and [spikes](../dev/spikes/) | Commands belong to individual records; Appendix B identifies broken ones. Model prose is not byte-reproducible. |
| [ADR 0002 deepening](ai-briefs/adr-0002-deepen.md) | Not retained; [unit-change record](experiments/domain-values-catch-unit-mixup.md) reports the trial | [Unit-change spike](../dev/spikes/domain-values-catch-unit-mixup/) and [representation costs](experiments/domain-values-cost-under-three-percent.md) | Run both commands in Step 5. Expected surcharge values are `2250` and `1350`; all three representations pass six assertions. Historical edit errors are reported, not newly observed. |
| [Experiment curation](ai-briefs/experiments-curation.md) | Not retained | [Experiment directory](experiments/) and [doc-check implementation](../scripts/last_minute/coding_challenge_4/checks/doc_links.clj) | `mise exec -- bb check:docs`; expected exit `0`. Structural success does not prove that old commands run. |
| [Extension exploration](ai-briefs/extensions-explorer.md) | Not retained | [Extension proposals](extensions/README.md); [rule-representation experiment](experiments/rule-representation-comparison.md) and [spike](../dev/spikes/rule-representation/) | Public source pages and policy examples can be inspected. Original routing and tour prototypes are not in the repository. |
| [Policy comparison](ai-briefs/policy-reframe.md) | Not retained | [Rule-representation experiment](experiments/rule-representation-comparison.md) and [spike README](../dev/spikes/rule-representation/README.md) | The README has four command groups using a temporary worktree of commit `8179b68`; no current-source performance conclusion follows. |
| [Market research](ai-briefs/market-norms.md) | Not retained | [Capacity-hold sources](extensions/capacity-hold.md), [vehicle limits](extensions/vehicle-fit.md), and [rule spike](../dev/spikes/rule-representation/) | Open the cited carrier pages. Terms may have changed since the research. No model answer is a repeatable result. |
| [ADR 0009](ai-briefs/adr-0009.md) | Not retained | [ADR 0009](decisions/0009-where-business-rules-live.md), [comparison](experiments/rule-representation-comparison.md), and [spike](../dev/spikes/rule-representation/) | Check the decision against the recorded comparison. Enabled-policy timing and human readability remain outside the evidence. |
| [ADR review](ai-briefs/adr-review.md) | [Findings](../dev/journals/adr-review/findings.toon) and [summary](../dev/journals/adr-review/summary.md) | Editorial review, not a benchmark | Inspect all 150 rows and the four original blockers. A new review need not produce the same wording or severity. |
| [ADR rework](ai-briefs/adr-rework.md) | [Resolutions and amendments](../dev/journals/adr-review/rework.toon) | [Pipe-flush experiment](experiments/flush-policy-interactive-pipe.md); original spike missing | Reconcile each disposition with its cited ADR. Current pipe behavior is tested by `mise exec -- bb test:engine last-minute.coding-challenge-4.cli-and-flush-test`. Historical three-way timing is not fully replayable. |
| [Cold reader](ai-briefs/cold-reader.md) | [Mental map](../dev/journals/cold-reader/mental-map.md), [confusions](../dev/journals/cold-reader/confusions.toon), and [comment review](../dev/journals/cold-reader/comments-review.toon) | Editorial artifacts; [baseline oracle experiment](experiments/independent-oracle-agrees.md) supplies the performance context | Follow the map against source, then run Steps 2 through 4 above. The map covers successive historical snapshots, not only the current tree. |
| [Controls](ai-briefs/controls-and-checks.md) | No separate journal retained; [engine journal S0](../dev/journals/cc4-build-journal.md) records later guard verification | [Check implementations](../scripts/last_minute/coding_challenge_4/checks/) | `mise exec -- bb test:checks`; expected `Summary: 12 passed, 0 failed.` (originally 10 before the `load_bench.clj` gate regression tests). |
| [Fixture planning](ai-briefs/fixture-planning.md) | [Plan](../dev/journals/fixture-planning/plan.md) and [coverage](../dev/journals/fixture-planning/coverage.tsv) | Planning artifact, followed by the [engine journal](../dev/journals/cc4-build-journal.md) | Read one row per acceptance criterion, then its named test. Planned commands and names are historical and can differ from the finished implementation. |
| [Planner context](ai-briefs/planner-session-context.md) | [Updated plan](../dev/journals/fixture-planning/plan.md) and [coverage](../dev/journals/fixture-planning/coverage.tsv) | The same planning artifact, not a second experiment | Check baseline-before-extensions ordering against the [engine journal](../dev/journals/cc4-build-journal.md). |
| [Test-first engine](ai-briefs/test-first-engine-build.md) | [Engine journal S0 to S8 and capacity hold](../dev/journals/cc4-build-journal.md) | [Independent oracle record](experiments/independent-oracle-agrees.md) and [oracle source](../dev/spikes/independent-oracle-agrees/oracle-work/oracle.py) are upstream validation inputs, not outputs of the build brief | Use Step 3 above. The load run expects `1000000` lines and SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`. |
| [ADR writer round 2](ai-briefs/adr-writer-2.md) | [Forwarded findings](../dev/journals/cold-reader/for-cc4-adr.md); no complete 18-row resolution journal retained | [Current ADRs](decisions/) and [book passage locators](../dev/journals/adr-review/rework.toon) | Compare each finding with the current text. The research-assistant answers cannot be replayed by a corrector. |
| [Routing research](ai-briefs/routing-deepening.md) | Not retained | [Geography](extensions/geography.md) and [vehicle fit](extensions/vehicle-fit.md) report seven prototype experiments | Original GraphHopper/Valhalla and tour scripts are not archived in an owned spike folder. The later in-process demo is not a replacement for the original comparison. |
| [Routing build](ai-briefs/routing-extension-build.md) | [Routing journal slices 1 to 10](../dev/journals/cc4-routing-journal.md) | [City-slice experiment](experiments/osm-city-extraction.md), [its spike](../dev/spikes/osm-city-extraction/README.md), [in-process spike](../dev/spikes/routing-inprocess-and-cache/), and [geography measurements](extensions/geography.md) | Follow Step 4b above: two `MATCH` lines, then `bb test:routing` with `4` tests and `243` assertions, then the dual-city demo. The in-process cache spike uses `.map-cache/`; its `--fixtures-only` mode checks fixture generation without maps. |
| [Split-delivery analysis](ai-briefs/ba-split-delivery.md) | No execution journal retained | [Split-linehaul experiment](experiments/split-linehaul-last-mile.md), [spike with both original simulators](../dev/spikes/split-linehaul-last-mile/README.md), and [business analysis](extensions/split-linehaul-last-mile.md) | Run the 1,000-line command in the experiment. Expected `Unique valid: 992`, Rule A `634`, and zero slip everywhere. The `606878` full-load figure stays reported; no million-order rerun is supplied. |
| [Extension data](ai-briefs/routing-ext-data.md) | [Routing journal slices 11 to 15](../dev/journals/cc4-routing-journal.md) | [Extension inputs](../data/ext/), [promise-tuning spike](../dev/spikes/routing-promise-joint-tuning/), [address cold start](../dev/spikes/address-cold-start/README.md), and [address evaluation](extensions/address-nlp.md) | Follow [Step 4c](#step-4c-vietnamese-address-normalization-libpython-clj) for the current address test count and evaluation. |
| [Cleanup and AI write-up](ai-briefs/cleanup-and-ai-writeup.md) | No separate execution journal retained | [Working with AI](working-with-ai.md) and [brief archive](ai-briefs/README.md) | `mise exec -- bb check:docs` and `mise exec -- bb check:public-safe`; expected exit `0`. The brief ran the former generic-only scan, which is now the only scan. |
| [PR #1 read-only review](ai-briefs/pr1-review.md) | Public initial `REQUEST_CHANGES` review on [PR #1](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/1); `$TMPDIR/cc4-pr1-review/` handoffs stay outside Git | [PR review loop](working-with-ai.md#the-pr-review-loop-2026-12-13) and [submission revision map](submission-revision-map.md) | Inspect the initial review on PR #1 and replay any mapped RED/GREEN pair with `git show <sha>` from [submission-revision-map.md](submission-revision-map.md). |
| [PR #1 babysitter](ai-briefs/pr1-babysitter.md) | Poll log stayed in `$TMPDIR`; replaced after three no-change polls | [PR review loop](working-with-ai.md#the-pr-review-loop-2026-12-13) | Read-only poller; no repository commits were produced. |
| [PR #1 fixer](ai-briefs/pr1-fixer.md) | Public `🤖` thread replies on [PR #1](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/1) and commit provenance lines | Reachable commits `b501f4e`–`c6e0cc7`, [Review corrections](working-with-ai.md#review-corrections-while-the-author-was-away), and [submission revision map](submission-revision-map.md) | Run `mise exec -- bb check:engine`, `bb test:address`, `bb test:http`, `bb check:index-counts`, and `bb bench:load --with-oracle` (expected SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`). |
| [PR #1 gap tracing addendum](ai-briefs/pr1-gap-tracing.md) | Public `Where this came from` and `Guard now` thread replies on [PR #1](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/1) | [AGENTS.md](../AGENTS.md), [`index_counts.clj`](../scripts/last_minute/coding_challenge_4/checks/index_counts.clj), and metamorphic address tests | `mise exec -- bb check:index-counts` (expected exit `0`) plus `bb check:engine` and `bb test:address`. |
| [PR #1 replacement reviewer](ai-briefs/pr1-reviewer-2.md) | Public Round 1 (`REQUEST_CHANGES`) and Round 2 (`APPROVED`) reviews and thread replies on [PR #1](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/1) | [PR review loop](working-with-ai.md#the-pr-review-loop-2026-12-13) | Inspect both reviews on PR #1; revert-GREEN sensor checks can be replayed locally in a detached worktree. |
| [Address proposer experiment](ai-briefs/address-proposer.md) | Unmerged branch `coding-challenge-4/address-proposer` ([PR #2](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/2), commits `7a8feca`–`631ea78`) | Frozen experiment on [PR #2](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/pull/2); summary in [PR review loop](working-with-ai.md#the-pr-review-loop-2026-12-13) | Check out `coding-challenge-4/address-proposer` and run `mise exec -- bb test:address-proposer` or `bb ext:address-proposer-eval` (held-out seed 2027, `n = 880`). |
| [Final address fix and validation](ai-briefs/final-fix.md) | Commit provenance lines (`1f90478`, `1762652`, `252b01e`, authored by OpenAI Codex) and [PR review loop](working-with-ai.md#the-pr-review-loop-2026-12-13) | [`address_nlp.clj`](../src/last_minute/coding_challenge_4/ext/address_nlp.clj), [address tests](../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj), [hybrid tests](../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj), and [address guide](extensions/address-nlp.md) | At `252b01e`: `bb check:engine` (`62` tests, `1,220` assertions), `bb test:address` (`15` tests, `946` assertions), `bb test:worked-examples` (`19/19` blocks, `22` orders), `bb bench:load --with-oracle` (`10.90 s`, SHA-256 `320e51cf...`), focused normalisation (`4` tests, `73` assertions), duplicate Step 1 `cd` removed; `Q.1` / `P. Tân Hưng` abstains in both orders and modes while `Q.7` stays `:auto`. |

### Additional HTTP evidence

The [HTTP interrogation experiment](experiments/http-server-interrogation.md) links the preserved examiner's report, request scripts, and concurrency checks in [its spike](../dev/spikes/http-server-interrogation/). The [HTTP stack comparison experiment](experiments/http-stack-comparison.md) links the contract suite, adapters, build recipe, and retained logs in [its spike](../dev/spikes/http-stack-comparison/).

Both packages run against Git commit `46cb165`, not the changing application source. The report and logs are historical evidence. A newly reconstructed wrapper is identified as reconstruction, not as an original agent command. The two experiment records state that registration happened after execution.

No saved original launch brief was found for either HTTP investigation. Neither HTTP experiment has a reciprocal ADR link yet; ADR 0006 is relevant to HTTP delivery and ADR 0009 is relevant to hold policy. The ADR owner must decide and add both links together.

## Appendix B: Historical experiment readiness table

Each pre-existing file in `docs/experiments/` already links its ADR, except where noted. A missing duration means the record does not meet the reproduction bar, even if the source appears runnable. `Reported` outputs below are historical expectations, not fresh reruns.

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
| [JVM choice](experiments/jvm-version-choice.md), [spike](../dev/spikes/jvm-version-choice/) | `./bench_jvms.sh ../../../..` inside spike | JVMs `21.0.2`, `25.0.2`, `27.0.1.1`; fixed load | `INSTALL`, `BUILD`, and `RUN` rows with identical output digests; allow minutes plus downloads | Relative `CC4_ROOT` canonicalization is now fixed in `bench_jvms.sh`, but the script still uses macOS `gzcat` and has no retained result log or full duration. |
| [Parallel pricing](experiments/parallel-pricing-gain.md), [spike](../dev/spikes/parallel-pricing-gain/) | `clojure -M -m cp.bench` among its commands | 100k slice, batch `256`, several depot counts; JDK 21 | Equal output digest; historical 1M log about five seconds | Both `spike.e1-e2-e3` and `cp.bench` now read the first 100,000 lines from `load/orders-1m.jsonl.gz` by default (or an optional slice path). Only a partial timing log survives. |
| [Refactor attribution](experiments/refactor-gap-jfr-attribution.md), [spike](../dev/spikes/refactor-gap-jfr-attribution/) | `java -XX:StartFlightRecording ...` with prototype and refactor jars | 100k and 1M inputs; JDK 21 | Saved timing logs; allocation attribution requires fresh Java Flight Recorder files | Both jars, five ablation variants, build recipes, and original recordings are absent. Duration missing; inferred remainder is not causal attribution. |
| [Rule representations](experiments/rule-representation-comparison.md), [spike README](../dev/spikes/rule-representation/README.md) | Four README command groups | Statecharts `1.4.0`, O'Doyle `1.3.1`, test.check `1.1.1`; JDK 21 | Policy examples and reported cost tables; duration missing | Spike README now pins the temporary worktree at commit `8179b68`, but duration is still missing, reading cases are unmatched, and the original judge was the authoring model. |
| [Virtual-thread locking](experiments/virtual-threads-with-locking.md), [spike](../dev/spikes/virtual-threads-with-locking/) | `clojure -J-XX:StartFlightRecording=filename=... -M -m vtlock.bench ../../../../load/data orders-100k.jsonl locking-park 5`, then `python3 jfr_pins.py` | Three modes, two warmups and five measured runs; JDK 21 versus 25 | `jdk=`, `median_ms=`, and `sha256=` rows plus pin counts; duration missing | No slice-creation or JDK-switching instructions, and no retained complete logs. Artificial sleep limits the conclusion. |

Two additional old check spikes have no experiment record: [clock-free core](../dev/spikes/clock-free-core-check/) contains only sample source, and [mutation score](../dev/spikes/mutation-score-check/) lacks a documented entry command. ADR 0004 cites both. Do not equate either sample with the current tested purity guard.

## Appendix C: Limits, observed reruns, and cold-reader checks

### What cannot be reproduced

Model outputs vary between runs, even with the same prompt. Most historical launch settings and full action transcripts were not retained. The repository preserves the actual saved briefs and available journals; it cannot reconstruct unrecorded reasoning.

AI research-assistant answers depend on the author's private setup and change with the service. Instead, inspect the cited book passages. The [ADR resolution log](../dev/journals/adr-review/rework.toon) names author, title, publisher, edition or release, heading, and evidence limits in `attribution_review`. Current ADRs also carry citations. The two Clojure books in the [cold-reader map](../dev/journals/cold-reader/mental-map.md) remain `reported, chapter not verified` where no passage was inspected.

Timings, race schedules, and cold download times vary by machine. Retained timings identify workloads and known limitations; a small smoke run establishes execution, not a comparative performance claim. In particular, the original routing comparison, pipe variants, memory probe, and refactor ablations are not fully reproducible today. The split-delivery simulators run on a 1,000-line sample; the million-order figures stay reported.

### Repairs outside the restoration pass's ownership

- Owners of existing experiments and spikes must repair each readiness defect in Appendix B inside the experiment file itself (spike path, exact command, input files, seeds, versions, expected output, and duration).
- The routing owner must update the old `data-ext/` map path in the in-process cache spike and add standalone experiment records for the cache and joint-tuning spikes.
- The ADR owner must choose the decision informed by each HTTP experiment and add reciprocal links in one change.
- The evidence owner must recover missing original activity journals and the 18-row ADR-writer-round-2 dispositions if they exist, without fabricating red runs or synthetic transcripts.

### Observed reruns on 2026-12-10

These are integration runs after the replay source was complete, not copied historical results. Java was guarded at `25.0.2`. Dependencies were cached. Several commands ran concurrently on the same machine. Each duration is one wall-clock observation for planning, not a performance comparison or confidence interval.

| Command from `last_minute/` | Observed output | Exit | Wall time | Complete output |
| --- | --- | --- | --- | --- |
| `bash dev/spikes/http-stack-comparison/rerun.sh contract` | `\|**total pass**\|10/18\|18/18\|18/18\|`; exactly the eight documented JDK failures | 1, expected | 3.87 s | [Contract log](../dev/journals/reproduction-verification/http-stack-contract.log) |
| `HTTP_PORT=18281 bash dev/spikes/http-stack-comparison/rerun.sh smoke` | Six bursts, each `:n 500`, `:conc 16`, `:errors 0` | 0 | 15.50 s | [Smoke log](../dev/journals/reproduction-verification/http-stack-smoke.log) |
| `HTTP_PORT=18282 bash dev/spikes/http-server-interrogation/rerun.sh expiry-seq` | `capacity_g=80000`, `confirmed_g=160000`, `remaining_g=-80000` | 0; invariant violated | 4.13 s | [Expiry sequence](../dev/journals/reproduction-verification/http-expiry-sequence.log) |
| `HTTP_PORT=18283 bash dev/spikes/http-server-interrogation/rerun.sh input all` | Wrong-method GET holds and DELETE books; encoded-slash booking succeeds; malformed escapes return HTML 400 | 0; historical violations observed | 2.22 s | [Request probes](../dev/journals/reproduction-verification/http-input-probes.log) |
| `HTTP_PORT=18284 bash dev/spikes/http-server-interrogation/rerun.sh life paths` | Root returns HTML 404; a `/hub-state` suffix returns JSON 200 | 0 | 2.66 s | [Socket probe](../dev/journals/reproduction-verification/http-lifecycle-paths.log) |
| `bash dev/spikes/http-server-interrogation/rerun.sh inprocess occupied` | `second start java.net.BindException: Address already in use`; first server still returns 200 | 0 | 2.17 s | [In-process probe](../dev/journals/reproduction-verification/http-lifecycle-occupied.log) |
| Unit-change command in Step 5, copied from the experiment with a failing-test exit wrapper | All three options report `2250` then `1350`; plain maps accept the wrong unit as `37000`; records raise `AssertionError`; `Ran 3 tests containing 6 assertions. 0 failures, 0 errors.` | 0 | 3.86 s | [Complete experiment output](../dev/journals/reproduction-verification/unit-change.log) |
| `bash dev/spikes/osm-city-extraction/rerun.sh <new-dir>` | `51,965` nodes and `14,922` ways for Hà Nội; `44,119` and `12,730` for Hồ Chí Minh; two `MATCH` lines | 0 | 47.85 s | [Slice log](../dev/journals/reproduction-verification/osm-city-slices.log) |
| `bb ext:fetch-osm`, `bb test:routing`, `bb ext:routing-demo` | Three `SHA-256 verified` lines; `Ran 3 tests containing 223 assertions. 0 failures, 0 errors.`; demo for both cities (prior to adding the routing-demo regression test) | 0, 0, 0 | 1.01 s, 2.28 s, 2.77 s | [Routing log](../dev/journals/reproduction-verification/routing-cold-path.log) |
| `bash dev/spikes/address-cold-start/rerun.sh` | Fresh venv on Python `3.14.7`; `Ran 2 tests containing 16 assertions. 0 failures, 0 errors.`; hybrid `full=39/42`, `auto=34/42`, `prec=34/34` | 0 | 12.79 s, wheels cached | [Address log](../dev/journals/reproduction-verification/address-cold-path.log) |
| Split simulation with a new `--output` directory | `Unique valid: 992`, Rule A `634`, B `236`, C `301`; zero slip in every summary; manifest `status: complete` | 0 | 0.16 s | [Run log](../dev/journals/reproduction-verification/split-leg-scaled-1000.log) and [manifest](../dev/spikes/split-linehaul-last-mile/evidence/scaled-1000/manifest.json) |

The stack contract was reproduced end to end using only the setup and command in its experiment file. The routing run reused the author's GraphHopper cache in `.map-cache/gh-cache`; a cold graph import was not timed.

A fresh Google Gemini session then reran the city slicing, routing, isolated address setup, and split simulation from this guide alone. All four paths exited `0` with matching hashes, counts, and stdout digests. It reported four documentation defects (an unredacted user name in the recall file, `uv` missing from the pin list, an unnamed `shasum` prerequisite, and two stale sentences), all of which were fixed. See [the reader report](../dev/journals/reproduction-verification/cold-reader-gemini-recovery.md) and [its command records](../dev/journals/reproduction-verification/cold-reader-recovery-commands.json).

The [first reconstructed input run](../dev/journals/reproduction-verification/http-input-probes-before-isolation.log) exposed a fixture defect where an unreleased hold from `F6` filled the day later used by `F9` and `F10`; separate fixture days fixed that probe interaction.

### Independent cold-reader check

A fresh Google Gemini 4 Neon High session received only this guide as its entry document. It followed the links and ran the checked-value trial, the journal's normalization check, the historical stack contract, the framework-only contract, and the small stack smoke. The [reader report](../dev/journals/reproduction-verification/cold-reader-gemini.md) and [executed-command records](../dev/journals/reproduction-verification/cold-reader-commands.json) preserve the evidence.

The reader reproduced all chosen runtime expectations and returned `ISSUES` for an incorrect brief-to-experiment relationship, missing expected JDK failure names, and an inaccurate inner command that would encounter mise trust prompts; those documentation issues were fixed. The first reader attempt timed out without a verdict; [the incomplete-attempt log](../dev/journals/reproduction-verification/cold-reader-first-attempt.log) is retained.
