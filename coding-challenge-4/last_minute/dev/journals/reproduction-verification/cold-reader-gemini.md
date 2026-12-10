# Independent cold-reader reproduction

Model: Google Gemini 4 Neon High. Date: 2026-12-10. The report below predates the integration fixes to its three owned-document findings. Local path prefixes and conversation identifiers were removed. File citations were made relative; historical line locators may have moved. The verdict is retained, not rewritten to PASS.

Waiting for the HTTP stack comparison smoke run to finish.
## Verdict: **ISSUES**

Both chosen reproductions ran cleanly and matched their expected runtime outputs (including the expected historical contract failure on JDK), so the executable commands work. The verdict is **ISSUES** because a cold reader hits two genuine traceability/verification defects in the owned docs (`docs/reproduce.md` misattributes an experiment across briefs, and `docs/experiments/http-stack-comparison.md` does not list the 8 expected JDK failure cases needed to verify its red exit from that file alone), alongside already-documented legacy gaps.

---

## 1. Chosen cases and evidence links

- **Entry guide:** [reproduce.md](../../../docs/reproduce.md)
- **Brief chain:** [test-first-engine-build.md](../../../docs/ai-briefs/test-first-engine-build.md) → [cc4-build-journal.md](../../../dev/journals/cc4-build-journal.md#L12-L17) (Slice S1; provenance in [dev/journals/README.md](../../../dev/journals/README.md)) → [domain-values-catch-unit-mixup.md](../../../docs/experiments/domain-values-catch-unit-mixup.md) → spike [deps.edn](../../../dev/spikes/domain-values-catch-unit-mixup/deps.edn), [live_change.clj](../../../dev/spikes/domain-values-catch-unit-mixup/src/threeway/live_change.clj), [live_cap_test.clj](../../../dev/spikes/domain-values-catch-unit-mixup/test/threeway/live_cap_test.clj) (compared against [unit-change.log](../../../dev/journals/reproduction-verification/unit-change.log)).
- **Standalone experiment (from its experiment file alone):** [http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md) → [README.md](../../../dev/spikes/http-stack-comparison/README.md) → [rerun.sh](../../../dev/spikes/http-stack-comparison/rerun.sh) (compared against [http-stack-contract.log](../../../dev/journals/reproduction-verification/http-stack-contract.log) and [http-stack-smoke.log](../../../dev/journals/reproduction-verification/http-stack-smoke.log)).

---

## 2. Executed commands, exit codes, elapsed times, and observed outputs

All commands were executed directly (read-only on the repo; `git status` unchanged). Because the default sandbox blocks `~/.local/share/mise`, parent `.git`, `../data`, and loopback sockets, commands ran with sandbox bypass after verifying sandbox rejection.

### A. Brief chain (`test-first-engine-build` / checked-value chain)

1. **Guide command ([reproduce.md](../../../docs/reproduce.md#L130-L132)):**
   ```bash
   mise exec -- bash -c 'cd dev/spikes/domain-values-catch-unit-mixup && clojure -M -m threeway.live-change ../../../../data && CC4_DATA=../../../../data clojure -M:test -e "(require (quote threeway.live-cap-test) (quote [clojure.test :as t])) (let [r (t/run-tests (quote threeway.live-cap-test))] (System/exit (if (zero? (+ (:fail r) (:error r))) 0 1)))"'
   ```
   - **Exit:** `0` | **Elapsed:** `2.121 s`
   - **Observed output:** All three options printed `red-surcharge=2250 -> green-surcharge=1350`; CLI uninstrumented probe: `plain-maps` `{:result 37000, :caught? false}`, `malli-ns-maps` `NullPointerException`, `unit-records` `AssertionError: Assert failed: (money? surcharge)`; Malli-instrumented probe: `plain-maps` `{:result 37000, :caught? false}`, `malli-ns-maps` and `unit-records` `ExceptionInfo: :malli.core/invalid-input`; `Testing threeway.live-cap-test` → `Ran 3 tests containing 6 assertions. 0 failures, 0 errors.`

2. **Journal Slice S1 green command ([cc4-build-journal.md](../../../dev/journals/cc4-build-journal.md#L15-L16)):**
   ```bash
   mise exec -- bb check:engine last-minute.coding-challenge-4.normalize-test
   ```
   - **Exit:** `0` | **Elapsed:** `1.208 s`
   - **Observed output:** `linting took 127ms, errors: 0, warnings: 0` (2 `info` lines in `ext/story_demo.clj:112`); `Testing last-minute.coding-challenge-4.normalize-test` → `Ran 3 tests containing 51 assertions. 0 failures, 0 errors.` (matches journal S1 exactly).

### B. Standalone experiment (`http-stack-comparison.md`)

1. **Setup ([http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L28)) from repo root:**
   ```bash
   mise install java@openjdk-25.0.2 clojure@1.12.7.1681 babashka@1.13.230 clj-kondo@2026.10.26
   ```
   - **Exit:** `0` | **Elapsed:** `0.571 s` (`4 already installed`).

2. **Combined contract ([http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L29)) from repo root:**
   ```bash
   bash coding-challenge-4/last_minute/dev/spikes/http-stack-comparison/rerun.sh contract
   ```
   - **Exit:** `1` (**expected**) | **Elapsed:** `2.915 s`
   - **Observed output:** `| **total pass** | 10/18 | 18/18 | 18/18 |`. Jetty and http-kit passed all 18/18 cases. JDK failed 8 cases:
     - `405 GET /holds` → `400` (`invalid_vehicle`)
     - `405 POST /hub-state` → `200` (JSON hub state)
     - `400 malformed JSON POST /holds` → `IOException: HTTP/1.1 header parser received no bytes`
     - `400 missing now_epoch_s POST /holds` → `IOException: HTTP/1.1 header parser received no bytes`
     - `400 missing day POST /holds/book` → `IOException: HTTP/1.1 header parser received no bytes`
     - `400 missing now_epoch_s GET /hub-state` → `IOException: HTTP/1.1 header parser received no bytes`
     - `413 2 MiB body POST /holds` → `201` (`held`)
     - `404 GET /nope` → `404` HTML (`<h1>404 Not Found</h1>...`)
   - Cross-checked against [http-stack-contract.log](../../../dev/journals/reproduction-verification/http-stack-contract.log): all 8 failing cases and their failure details match line for line.

3. **Framework-only contract ([http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L57)) from repo root:**
   ```bash
   bash coding-challenge-4/last_minute/dev/spikes/http-stack-comparison/rerun.sh contract jetty httpkit
   ```
   - **Exit:** `0` (**expected**) | **Elapsed:** `2.848 s`
   - **Observed output:** `| **total pass** | 18/18 | 18/18 |`, empty failure detail.

4. **Small benchmark smoke ([README.md](../../../dev/spikes/http-stack-comparison/README.md#L46-L47)):**
   ```bash
   cd coding-challenge-4/last_minute/dev/spikes/http-stack-comparison && HTTP_PORT=18281 bash rerun.sh smoke
   ```
   - **Exit:** `0` | **Elapsed:** `14.592 s`
   - **Observed output:** 6 bursts (`jdk`, `jetty`, `httpkit` × `preview`, `holds`), each `:n 500`, `:conc 16`, `:errors 0`, `:error-rate 0.0` (attempted RPS `3751`–`4183`, p50 `1.58`–`2.12 ms`, p99 `58.71`–`62.76 ms`).

---

## 3. Stuck points and repairs

### A. Defects in the owned guide and new HTTP spike docs

1. **Brief-to-experiment misattribution in [reproduce.md](../../../docs/reproduce.md#L72) and [reproduce.md](../../../docs/reproduce.md#L128):**
   - **Stuck point:** The guide presents `test-first-engine-build.md` → `cc4-build-journal.md` (Slice S1) → `domain-values-catch-unit-mixup.md` → `dev/spikes/domain-values-catch-unit-mixup/` as one brief chain. Reading the brief and journal breaks that chain: [test-first-engine-build.md](../../../docs/ai-briefs/test-first-engine-build.md#L11) explicitly forbade editing experiments, and [cc4-build-journal.md](../../../dev/journals/cc4-build-journal.md#L12-L17) S1 builds `core/domain.clj`/`normalize.clj` and runs `bb check:engine last-minute.coding-challenge-4.normalize-test` without mentioning `domain-values-catch-unit-mixup`. That experiment was produced by `adr-0002-deepen.md` (whose activity journal is missing).
   - **Repair:** Remove `domain-values-catch-unit-mixup.md` from the `test-first-engine-build` trace row (or label it explicitly as an upstream ADR-0002 input rather than an output of the engine build), and point the smaller S1 verification to `mise exec -- bb check:engine last-minute.coding-challenge-4.normalize-test`.

2. **Expected 8 JDK failure names missing inside [http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L51-L67) and [README.md](../../../dev/spikes/http-stack-comparison/README.md#L33-L39):**
   - **Stuck point:** Running strictly from `http-stack-comparison.md` yields exit `1`, `10/18 | 18/18 | 18/18`, and 8 failing JDK rows, but the experiment file never enumerates *which* 8 cases are expected to fail (it only summarizes all 18 categories in prose and points vaguely to `docs/reproduce.md` for the contract log). A reader cannot verify that the 8 observed failures match the expected 8 without leaving the experiment file for [http-stack-contract.log](../../../dev/journals/reproduction-verification/http-stack-contract.log).
   - **Repair:** List the 8 expected JDK failing case names and failure modes directly in `http-stack-comparison.md` (and link `http-stack-contract.log` directly from line 67). Also fix the minor table spacing mismatch (`| **total pass** | 10/18 | 18/18 | 18/18 |` vs documented `|**total pass**|10/18|18/18|18/18|`).

3. **Inaccurate inner command and ambiguous wording in [http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L23) and [http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L44-L49) (mirrored in [README.md](../../../dev/spikes/http-stack-comparison/README.md#L26-L31)):**
   - **Stuck point:** Both files state that the exact command inside the archived temp directory is `mise exec -- clojure ...`, whereas [rerun.sh](../../../dev/spikes/http-stack-comparison/rerun.sh#L5-L8) deliberately resolves `mise` *before* entering `$archived` (`# Resolve tools before entering the archive; never change mise trust permissions`) and runs plain `clojure ...` inside `$archived`. Running `mise exec` manually inside a `KEEP_WORKDIR=1` temp dir would hit mise's untrusted-config prompt. Additionally, line 23 ("does not depend on a temporary source checkout") reads as contradicting lines 37–42 (`git archive 46cb165` into a temporary tree) unless clarified as "no pre-existing author-side temporary checkout".
   - **Repair:** Update the inner-command snippet to match `rerun.sh` (show `mise -C <spike> exec ...` wrapping plain `clojure ...`), and clarify line 23 to say "no external author-side temporary checkout".

### B. Legacy / owner-needed gaps (outside owned guide/new HTTP spikes)

1. **[domain-values-catch-unit-mixup.md](../../../docs/experiments/domain-values-catch-unit-mixup.md#L24-L32) (legacy experiment owner):**
   - Line 31 runs `clojure.test/run-tests` without exiting non-zero on failure (`reproduce.md` line 134 had to add a `System/exit` wrapper); omits `mise exec --`; cites historical JDK `21.0.2` without expected wall-clock duration.
   - Line 24 states inputs add synthetic boards on both `2025-09-10` and `2025-10-01`, whereas [live_change.clj](../../../dev/spikes/domain-values-catch-unit-mixup/src/threeway/live_change.clj#L22-L33) only adds `2025-10-01` (with an unused `pre-order` binding) and simulates red→green by mutating `:cap_percent` to `9`; only [live_cap_test.clj](../../../dev/spikes/domain-values-catch-unit-mixup/test/threeway/live_cap_test.clj#L12-L16) adds both boards and tests both dates.
   - Historical edit-sequence evidence (diff hunks, intermediate compile/arity errors, `7.3 ms` timing) cannot be replayed from the finished code (already acknowledged by `reproduce.md`).
2. **Reciprocal ADR link ([http-stack-comparison.md](../../../docs/experiments/http-stack-comparison.md#L100-L104)):** ADR 0006 has no reciprocal link yet (explicitly left to the ADR owner).
3. **Missing original primary outputs:** No original primary contract log, `hold_scale.clj` output, or jar-size output was retained for `http-stack-comparison` (explicitly stated in the experiment file).

---

## 4. What was not reproduced

- **Historical TDD red runs and live-edit sequence:** Slice S1's original failing run (`Could not locate last_minute/coding_challenge_4/core/domain.clj`) and `domain-values-catch-unit-mixup`'s diff-hunk/compile-error edit trial cannot occur on the completed source tree.
- **Full benchmarks and optional probes (kept small/local per instructions):** Did not run `bb bench:load --with-oracle` (1M load), `rerun.sh bench` (5,000-request concurrency-256 bursts), `rerun.sh cold`, `rerun.sh jars`, `rerun.sh hold-scale`, or any other brief chains/experiments.

---

## 5. Honesty check: completeness claims and log freshness

- **Does the guide overstate completeness?** Mostly **no** — [reproduce.md](../../../docs/reproduce.md) is transparent about missing/broken baseline evidence (35 present / 13 missing / 12 broken), unreplayable historical failures, and owner-needed repairs. It does make **two localized overstatements** in the tested scope:
  1. Presenting `test-first-engine-build` → S1 → `domain-values-catch-unit-mixup` as a single chain ([reproduce.md](../../../docs/reproduce.md#L128)) when the spike came from `adr-0002-deepen`.
  2. Claiming the stack contract was reproduced end to end "using only the setup and command in its experiment file" ([reproduce.md](../../../docs/reproduce.md#L241)): execution works from that file alone, but verifying the *specific 8 expected JDK failures* requires leaving the experiment file for `http-stack-contract.log`.
- **Does it present old logs as fresh results?** **No.** Historical logs (`burst-run1-conc256.log`, `burst-run2-conc256-conc64-jdkidle.log`, historical `domain-values-catch-unit-mixup` figures) are cleanly separated from the `2026-12-10` integration rerun logs in `dev/journals/reproduction-verification/`, and our fresh executions reproduced those `2026-12-10` logs closely.
