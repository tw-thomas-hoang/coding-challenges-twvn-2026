# Independent cold-reader rerun of the repaired paths

Model: Google Gemini 4 Neon High, fresh session, 2026-12-10. The report predates the corrections listed in the reproduction guide. Local prefixes and session identifiers are redacted; file links are made relative.

Running `dev/spikes/osm-city-extraction/rerun.sh` into a fresh temporary directory; waiting for extraction to complete before continuing so wall times remain uncontended.
Verified the OSM extraction (both city slices matched pinned SHA-256 hashes byte-for-byte in `44.89 s` without copying into `.map-cache/`), `bb test:routing` (`3` tests, `223` assertions, `1.73 s`), and `bb ext:routing-demo` (`2.63 s`) against the warm GraphHopper cache. Now waiting for `dev/spikes/address-cold-start/rerun.sh` to finish.
## Verdict: **ISSUES** *(Execution: **PASS** across all repaired paths; docs/evidence defects remain)*

All three repaired execution paths documented from [docs/reproduce.md](../../../docs/reproduce.md) ran end-to-end with exit code `0`, zero stuck points, byte-identical expected SHA-256 digests, and exact metric agreement. No repository files were edited, staged, or committed. The overall verdict is **ISSUES** because of an unredacted personal username in a newly added evidence file and minor prerequisite/count inaccuracies in the guide and spike README.

---

## 1. Observed Toolchain & Runtime Environment

Host: macOS (`Darwin arm64`), working directory `coding-challenge-4/last_minute/`.

| Tool / Package | Observed Version | Notes |
| --- | --- | --- |
| `mise` | `2026.9.12 macos-arm64 (2026-09-20)` | Matches [mise.toml](../../../mise.toml) pins |
| `java` | `openjdk version "25.0.2" 2026-01-20` (build `25.0.2+10-69`) | Pinned `openjdk-25.0.2` |
| `clojure` | `Clojure CLI version 1.12.7.1681` | Pinned `1.12.7.1681` |
| `bb` | `babashka v1.13.230` | Pinned `1.13.230` |
| `clj-kondo` | `2026.10.26` | Pinned `2026.10.26` |
| `python` | `Python 3.14.7` | Pinned `3.14.7` |
| `uv` | `uv 0.12.21 (7af826859 2026-09-29 aarch64-apple-darwin)` | Pinned `0.12.21` |
| `pyosmium` / `libosmium` | `pyosmium 4.3.2` / `libosmium 2.23.1` | Resolved by `uv run --with osmium==4.3.2` on Python `3.14.7` |
| Address NLP key packages | `underthesea==9.5.0`, `underthesea-core==3.3.2`, `rapidfuzz==3.14.7` | 24 hash-locked packages from [address-nlp-requirements.txt](../../../data/ext/address-nlp-requirements.txt) |

---

## 2. Executed Commands, Exit Codes, Timings & Key Outputs

### Path A: Cold OSM City Extraction & Routing Tests / Demo

1. **Verify existing parent extract & existing city slices**
   - Command: `mise exec -- bb ext:fetch-osm`
   - Exit code: `0` | Wall time: `0.69 s` (`user 0.59`, `sys 0.07`)
   - Key output:
     - `Using existing .map-cache/vietnam-261209.osm.pbf`
     - `SHA-256 verified: .map-cache/vietnam-261209.osm.pbf e950bfff45f3f4c2083d8b66be3e16b5fa3f6a2faa5c4d1c097bd8f9b9273ddf`
     - `SHA-256 verified: .map-cache/hanoi-center.osm.pbf 9611cf25f380f6040c5311f64f476f8a2e5a9a3ffa9b4e7953187f6b1bd58b93`
     - `SHA-256 verified: .map-cache/hcmc-center.osm.pbf 7966fa94a8b4ba43f2ccc479875223cf4f7c3c2bff984fb84325a76f1da2fdea`
   - **Note:** Reused the existing 335,349,899-byte parent file; the 335 MB Geofabrik network download itself was **not** executed or proven.

2. **Extract both city slices into an EMPTY new temporary directory and compare hashes (without copying into `.map-cache/`)**
   - Command:
     ```bash
     out=$(mktemp -d "${TMPDIR:-/tmp}/cc4-slices.XXXXXX")/slices
     bash dev/spikes/osm-city-extraction/rerun.sh "$out"
     shasum -a 256 "$out/hanoi-center.osm.pbf" .map-cache/hanoi-center.osm.pbf "$out/hcmc-center.osm.pbf" .map-cache/hcmc-center.osm.pbf
     cmp -s "$out/hanoi-center.osm.pbf" .map-cache/hanoi-center.osm.pbf && cmp -s "$out/hcmc-center.osm.pbf" .map-cache/hcmc-center.osm.pbf
     ```
   - Exit code: `0` | Wall time (`rerun.sh`): `44.89 s` (`user 63.08`, `sys 1.51`)
   - Key output:
     - `Sliced hanoi -> hanoi-center.osm.pbf: 51,965 nodes, 14,922 ways, 0.79 MB in 22.0s`
     - `Sliced hcmc -> hcmc-center.osm.pbf: 44,119 nodes, 12,730 ways, 0.71 MB in 22.0s`
     - `MATCH hanoi-center 9611cf25f380f6040c5311f64f476f8a2e5a9a3ffa9b4e7953187f6b1bd58b93`
     - `MATCH hcmc-center 7966fa94a8b4ba43f2ccc479875223cf4f7c3c2bff984fb84325a76f1da2fdea`
     - `shasum -a 256` and `cmp -s` confirmed both newly extracted slices are **byte-for-byte identical** to the existing `.map-cache/` slices and the `bb.edn` pins. New slices were **not** copied into `.map-cache/`; `.map-cache/*.osm.pbf` timestamps remained unchanged (`Dec 10 14:53`, `Dec 10 16:17`).

3. **Routing test suite (warm GraphHopper cache)**
   - Command: `mise exec -- bb test:routing`
   - Exit code: `0` | Wall time: `1.73 s` (`user 8.73`, `sys 0.63`)
   - Key output: `Testing last-minute.coding-challenge-4.ext-routing-graphhopper-test` -> `Ran 3 tests containing 223 assertions. 0 failures, 0 errors.`
   - **Cache state:** `.map-cache/gh-cache/{hanoi-demo,hanoi-test,hcmc-demo,hcmc-test}` already existed before execution; **the GraphHopper graph cache was warm** (cold graph import was not executed or timed).

4. **Routing demo (warm GraphHopper cache)**
   - Command: `mise exec -- bb ext:routing-demo`
   - Exit code: `0` | Wall time: `2.63 s` (`user 10.97`, `sys 0.95`)
   - Key output:
     - Hà Nội (`decision 01/2026/QĐ-UBND`): 4 sample quotes (`DEMO-BIKE-01` ok `2440m`, `DEMO-TRUCK-PEAK-02` snap-rejected `1019m`, `DEMO-TRUCK-MIDDAY-03` ok `3517m`, `DEMO-FLAG-ALLEY-04` snap-rejected `116m`); peak truck-ban `42/50 (84.0%)` blocked; cache hit `92.16% (4608/5000, 392 entries)`; calibrated `p90` `SLI=90.28% late=9.72%`.
     - Hồ Chí Minh (`decision 23/2019/QĐ-UBND`): 4 sample quotes (`DEMO-BIKE-01` ok `4137m`, `DEMO-TRUCK-PEAK-02` snap-rejected `546m`, `DEMO-TRUCK-MIDDAY-03` ok `3168m`, `DEMO-FLAG-ALLEY-04` ok `2920m`); peak truck-ban `47/50 (94.0%)` blocked; cache hit `92.16% (4608/5000, 392 entries)`; calibrated `p90` `SLI=90.34% late=9.66%`.
   - **Cache state:** GraphHopper graph cache was **warm**.

---

### Path B: Isolated Fresh Python Address Setup, Tests & Evaluation

- Command: `bash dev/spikes/address-cold-start/rerun.sh`
- Exit code: `0` | Wall time: `11.40 s` (`user 27.94`, `sys 2.10`)
- Key output:
  - `uv 0.12.21 (7af826859 2026-09-29 aarch64-apple-darwin)`
  - Created fresh isolated temp venv under `$TMPDIR/cc4-address-cold.Q6PIUG/venv` using mise CPython `3.14.7` (`--no-python-downloads`).
  - `Resolved 24 packages in 1ms`, `Installed 24 packages in 15ms` (`--require-hashes` against [address-nlp-requirements.txt](../../../data/ext/address-nlp-requirements.txt)).
  - `Verified address-NLP venv: .../venv/bin/python (Python 3.14.7 )` and `Python 3.14.7`.
  - `bb test:address`: `Ran 2 tests containing 16 assertions. 0 failures, 0 errors.`
  - `bb ext:address-eval`:
    - `Deterministic only | prov=40/42 dist=37/42 ward=33/42 full=33/42 (78.6%) | auto=32/42 (76.2%) prec=32/32 (100.0%)`
    - `Hybrid (+Python)   | prov=41/42 dist=39/42 ward=40/42 full=39/42 (92.9%) | auto=34/42 (81.0%) prec=34/34 (100.0%)`
    - `Python fallback    | invoked=10/42 | newly recovered exact matches=6`
    - Throughput (machine-dependent): Deterministic `35849 addresses/s (27.9 us/address)`, Hybrid `1790 addresses/s (558.7 us/address)`.
  - Java emitted expected native-access (`com.sun.jna.Native`) and `sun.misc.Unsafe` warnings as documented; no impact on results.
  - Verified author's existing `.venv-address-nlp` was untouched (directory mtime stayed `Dec 10 16:20`) and not used.

---

### Path C: Saved Split-Delivery BA Simulators (1,000-Order Smoke Fixture)

1. **Verify recovered original source checksums**
   - Command: `(cd dev/spikes/split-linehaul-last-mile/original && shasum -a 256 -c SHA256SUMS)`
   - Exit code: `0`
   - Key output: `split_leg_experiment.py: OK`, `split_leg_rule_c.py: OK` (matching `a8c9d503...` and `6c3cf4b4...`).

2. **Execute both original simulators via the bounded 1,000-line runner into a new temp directory**
   - Command:
     ```bash
     out=$(mktemp -d "${TMPDIR:-/tmp}/split-leg.XXXXXX")/run
     mise exec python@3.14.7 -- python dev/spikes/split-linehaul-last-mile/rerun.py \
       --orders ../load/orders-1m.jsonl.gz \
       --data ../load/data \
       --output "$out"
     ```
   - Exit code: `0` | Wall time: `0.17 s` (`user 0.11`, `sys 0.04`); child times `0.047 s` (`split_leg_experiment.py`) and `0.047 s` (`split_leg_rule_c.py`).
   - Key output & manifest comparison against [dev/spikes/split-linehaul-last-mile/evidence/scaled-1000/manifest.json](../../../dev/spikes/split-linehaul-last-mile/evidence/scaled-1000/manifest.json):
     - Console header: `NEW scaled run: first 1000 input lines; original full-load capacities unchanged`
     - Both children exited `0`; both `*.stderr.txt` files were `0` bytes; `manifest.json` recorded `"status": "complete"`.
     - Exact SHA-256 match on `orders_prefix_sha256` (`d983b211...1c77f1`), all 6 `data_sha256` files, both `source_sha256` files, `runner_sha256` (`00df00af...1ca5`), and both child stdout digests:
       - `split_leg_experiment.stdout.txt`: `81ff5faecb716239f5122abfeaacf4a15b68ec5d98a5ab8921c718f711402fad` (EXACT MATCH)
       - `split_leg_rule_c.stdout.txt`: `7e7c3390f43a7e79765d6c07ec32c013913abb802e91a293278690d9234967e5` (EXACT MATCH)
     - Counts: `Total lines: 1000, Unique valid: 992, Dups: 0, Rejected: 8`; Rule A `634` (`63.91%`), Rule B `236` (`23.79%`), Rule C `301` (`30.34%`); all baseline and destination slip summaries `mean=0.00, p50=0, p90=0, p99=0, max=0`.

---

## 3. Provenance Classification (Recovered Original vs. Recall vs. New Reconstruction) & Proof Limits

| Path | Recovered Original Source | Retrospective Recall | New Reconstruction | Provenance & Verification Limits |
| --- | --- | --- | --- | --- |
| **OSM city extraction** ([osm-city-extraction.md](../../../docs/experiments/osm-city-extraction.md)) | [original/slice_hanoi.py](../../../dev/spikes/osm-city-extraction/original/slice_hanoi.py) (evidence only; references `$TMPDIR/cc4-geo-fit`) | [evidence/route3-session-recall.txt](../../../dev/spikes/osm-city-extraction/evidence/route3-session-recall.txt) (HCMC command & bbox; not an original log) | [slice_city.py](../../../dev/spikes/osm-city-extraction/slice_city.py), [rerun.sh](../../../dev/spikes/osm-city-extraction/rerun.sh) | Historical `pyosmium` version was never recorded (byte match proves `pyosmium 4.3.2` / `libosmium 2.23.1` reproduces the pins today, not which exact release originally ran). Parent 335 MB network download from Geofabrik was **not** proven. `uv` wheel cache was warm. GraphHopper cache in `.map-cache/gh-cache` was **warm** (cold graph build not proven). |
| **Address cold start** ([address-cold-start/README.md](../../../dev/spikes/address-cold-start/README.md)) | None (app tests/eval & hashed requirements exist in repo) | None | [rerun.sh](../../../dev/spikes/address-cold-start/rerun.sh) calling repaired `bb ext:setup-address-nlp --venv` | Fresh isolated venv creation and hash-locked install on `Python 3.14.7` succeeded, but `uv` resolved/installed all 24 wheels from local cache (`1ms`/`15ms`), and Maven/Clojars deps were cached—cold network download was **not** proven. `bb ext:address-eval` does not programmatically assert accuracy thresholds; checked manually. |
| **Split-delivery simulation** ([split-linehaul-last-mile.md](../../../docs/experiments/split-linehaul-last-mile.md)) | [original/split_leg_experiment.py](../../../dev/spikes/split-linehaul-last-mile/original/split_leg_experiment.py) (311 lines) & [original/split_leg_rule_c.py](../../../dev/spikes/split-linehaul-last-mile/original/split_leg_rule_c.py) (144 lines), executed unchanged | [historical-results.json](../../../dev/spikes/split-linehaul-last-mile/historical-results.json) (transcribed from BA doc §5; not raw stdout) | [rerun.py](../../../dev/spikes/split-linehaul-last-mile/rerun.py) | No contemporaneous checksum, historical Python version, or raw historical 1M stdout exists. Full-gzip checksum is `null` by design. Only 1,000-line mechanics were proven; the million-order figures (`606,878` splits, `54 d` max slip) remain `reported`, not reproduced. |

### Expected Scientific Differences vs. Execution Failures
- **Execution failures:** None (`0` failures across all commands).
- **Expected scientific differences (not defects):**
  - Split-delivery 1,000-line smoke run yields `0` slip across every policy/hub (`mean=0.00, max=0`) vs. reported 1,000,000-order congestion (`54 d` max slip). Expected because 992 valid orders are evaluated against unchanged full-load daily hub capacities (`8,000`–`87,000 kg/day`).
  - Wall times (`44.89 s` vs `47.85 s` slicing; `11.40 s` vs `12.79 s` address cold start) and address throughput (`35,849/s` deterministic, `1,790/s` hybrid) vary by machine/load.

---

## 4. Missing Prerequisites & Required Corrections

1. **Unredacted personal username in newly added recall evidence (public-safety defect)**
   - **Where:** [dev/spikes/osm-city-extraction/evidence/route3-session-recall.txt](../../../dev/spikes/osm-city-extraction/evidence/route3-session-recall.txt#L9-L12)
   - **Defect:** The `ls -la` listing retains a personal username (`<user>`), conflicting with [AGENTS.md](../../../AGENTS.md) public-safety rules and the redaction claim in [dev/spikes/osm-city-extraction/README.md](../../../dev/spikes/osm-city-extraction/README.md#L36).
   - **Required correction:** Redact the owner column (e.g., `<user>`) in lines 9–12 of `route3-session-recall.txt`.

2. **Missing/underspecified prerequisites in `docs/reproduce.md`**
   - **Where:** [docs/reproduce.md](../../../docs/reproduce.md#L133) and [docs/reproduce.md](../../../docs/reproduce.md#L143)
   - **Defect A:** Line 143 lists the `mise.toml` pins as OpenJDK, Clojure CLI, Babashka, clj-kondo, and Python, omitting `uv 0.12.21` (which IS pinned in [mise.toml](../../../mise.toml#L7) and required by both OSM slicing and address setup).
   - **Defect B:** Line 133 says `"a SHA-256 utility"`, but both [bb.edn](../../../bb.edn#L77) (`ext:fetch-osm`) and [dev/spikes/osm-city-extraction/rerun.sh](../../../dev/spikes/osm-city-extraction/rerun.sh#L10) hardcode `shasum -a 256` (standard on macOS, often absent on Linux hosts that only ship `sha256sum`).
   - **Required correction:** Add `uv 0.12.21` to line 143 and state `shasum` specifically (not any generic SHA-256 utility) on line 133, or note the macOS/`perl-Digest-SHA` dependency.

3. **Stale documentation count and status text**
   - **Where:** [docs/reproduce.md](../../../docs/reproduce.md#L36) and [dev/spikes/address-cold-start/README.md](../../../dev/spikes/address-cold-start/README.md#L13)
   - **Defect A:** `docs/reproduce.md` line 36 states `"The two new records show before / after explicitly"`, while the table directly below (lines 58–61) and line 63 contain **four** new records.
   - **Defect B:** `dev/spikes/address-cold-start/README.md` line 13 still says `"this is an estimate until the integration run is recorded"`, although `docs/reproduce.md` line 289 already records the `12.79 s` cached integration run and log link.
   - **Required correction:** Change `"two new records"` to `"four new records"` on `docs/reproduce.md` line 36, and update `dev/spikes/address-cold-start/README.md` line 13 to reference the recorded integration run.
