---
aliases: [cold-setup-run, e04, appcds-startup-saving]
category: decision-driving
---

# Cold mise toolchain setup exceeds 60 seconds while AppCDS saves only 160 milliseconds

## Pre-registration

- Question: How long does cold toolchain bootstrap take on an empty folder, how fast do repeat setup and warm runs finish, and does Application Class-Data Sharing (AppCDS) save enough startup time to justify rebuilding an archive?
- Hypothesis: Downloading a pinned Java Development Kit (JDK), Clojure CLI, and Maven dependencies exceeds 60 seconds on a home link, while repeat setup stays under 1 second. AppCDS will trim startup by less than 0.3 seconds, which is negligible against a 60-second load budget.
- Metric: Wall clock (`real`) on first `--setup-only`, second `--setup-only`, single-order cold and warm runs with and without `engine.jsa`, uberjar build time, archive size, and warm 1,000,000-order replays.
- Decision rule: Require `./run.sh --setup-only` ahead of timed load tests whenever cold setup exceeds 45 seconds, and skip AppCDS unless it saves at least 1.0 second per run without slowing live rebuilds.
- What would falsify it: Clean cold setup finishing under 30 seconds on a ~3 MB/s link, repeat setup exceeding 2 seconds, or AppCDS saving 1.0 second or more without archive rebuilds.
- Verdict: Supported. Clean cold setup took `81.6 s` (`771 MB` in `.mise/`), repeat setup took `0.16 s`, and AppCDS saved only `158 ms` to `163 ms` at the cost of an `18.7 MB` archive, so we keep `--setup-only` and skip AppCDS.

## Setup

- Machine: Apple Silicon laptop, 18 cores, OpenJDK `21.0.2`, Clojure `1.12.7.1681`, `io.github.clojure/tools.build` `0.10.14`, `mise` `v2026.11.14`, `clj-kondo` `2026.10.26` (observed in setup logs and spike `deps.edn`).
- Network: roughly 2.5 MB/s to 4.8 MB/s (about 3 MB/s average; `github.com` check answered in 1.0 s, reported).
- Clean directory: copy of the prototype folder with no `.mise/`, no `target/`, and no `.cpcache/`.
- Inputs: `--setup-only` twice, `order-1.jsonl` (1 order), `orders-100k.jsonl` (100,000 orders) with and without `-XX:SharedArchiveFile=target/engine.jsa`, and full `load/orders-1m.jsonl.gz`.

## Command

```bash
# Clean-folder bootstrap
/usr/bin/time -p ./run.sh --setup-only
/usr/bin/time -p ./run.sh --setup-only
/usr/bin/time -p ./run.sh ../data < one.jsonl
gzcat ../load/orders-1m.jsonl.gz | /usr/bin/time -p ./run.sh ../load/data > out.jsonl

# Uberjar build and AppCDS startup comparison
cd dev/spikes/cold-setup-cost
clojure -T:build uber
java -jar target/engine.jar ../../../../data jsonista < order-1.jsonl
java -XX:SharedArchiveFile=target/engine.jsa -jar target/engine.jar ../../../../data jsonista < order-1.jsonl
```

## Result

Clean-folder bootstrap timings (single runs, observed in saved `/usr/bin/time -p` logs):

| Step | Wall clock (`real`) | CPU (`user` / `sys`) | Disk footprint |
| --- | ---: | --- | --- |
| First `./run.sh --setup-only` (clean folder) | `81.58 s` (rounded `81.6 s`) | `10.96 s` / `5.03 s` | `771 MB` in `.mise/`, `22 MB` in `target/` (reported) |
| Second `./run.sh --setup-only` (already installed) | `0.16 s` | `0.01 s` / `0.03 s` | Unchanged |
| One order through `./run.sh` after setup | `0.56 s` | `1.19 s` / `0.12 s` | Unchanged |

Uberjar startup with and without AppCDS (`engine.jsa`, `18.7 MB`; uberjar build `3.74 s`; single runs, reported):

| Workload | Plain uberjar | With AppCDS (`engine.jsa`) | Delta |
| --- | ---: | ---: | ---: |
| 1 order (cold) | `384 ms` | `222 ms` | `-162 ms` |
| 1 order (warm) | `380 ms` | `222 ms` | `-158 ms` |
| 100,000 orders | `1,012 ms` | `849 ms` | `-163 ms` |

Warm 1,000,000-order replays after setup (single warm runs on the same laptop, observed in earlier prototype records):

| Build | Wall clock (`real`) | Stdout verification |
| --- | ---: | --- |
| Plain-map prototype | `5.85 s` | 1,000,000 lines; SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` |
| Refactored build (unit records, `clojure.java-time`, store protocols) | `7.88 s` (earlier replay `7.87 s`; separate load script `8.02 s` and `7.89 s`) | 1,000,000 lines, `236,419,496` bytes (`10,165` rejections); exact same SHA-256, `cmp` zero diff |

Three isolation bugs surfaced (reported). The command `curl | sh < /dev/null` killed `curl` with exit 56. The redirection replaced the pipe input. Exporting `MISE_CEILING_PATHS` and an empty `MISE_GLOBAL_CONFIG_FILE` stopped parent-folder discovery. The Maven setting also needed two paths. Passing `-Sdeps` to the build command did not reach `tools.build/create-basis`; `build.clj` needed `:extra {:mvn/local-repo ...}` as well.

### Full bootstrap on the JDK 25 pin

Run on 2026-12-08. The prototype's `run.sh --setup-only` ran in a clean copy with one change: `mise.toml` pinned `openjdk-25.0.2` instead of `21.0.2`. The run took `61.68 s` (`real`; `11.32 s` user, `5.08 s` sys), with `829 MB` in `.mise/` and `22 MB` in `target/` (single run, observed). The network speed was not measured, so this run and the `81.6 s` run on JDK 21 do not compare. Both runs are longer than 60 s.

## What limits the number

Network bandwidth bounds cold setup. Tool downloads took about `43 s`, including `197.5 MB` for OpenJDK and `19.1 MB` for the linter. Maven jars and packaging took about `38 s` more (reported). AppCDS saved only `158` to `163 ms` and needs an `18.7 MB` archive after each build (reported).

The [Java Flight Recorder (JFR) experiment](refactor-gap-jfr-attribution.md) measured a `2.57 s` gap across three interleaved rounds (`5.31 s` vs `7.88 s`). Separate single runs gave `2.03 s` (`5.85 s` vs `7.88 s`). Three changes recovered `0.99 s` together. The remainder was not isolated.

## Decision informed

Informs [ADR 0001](../decisions/0001-language-runtime-and-delivery.md) (isolated `--setup-only`, `MISE_CEILING_PATHS`, skipping AppCDS, explicit Maven isolation in `build.clj`) and [ADR 0002](../decisions/0002-domain-values.md) (baseline gap that triggered profiling). The measured setup still installed `clj-kondo` (`19.1 MB`); keeping it out of the judge path is a proposal in ADR 0001, not a measured result.

## Reproduce

- Spike folder: [dev/spikes/cold-setup-cost/](../../dev/spikes/cold-setup-cost/) (`mise.toml`, `build.clj`, `deps.edn`, `src/spike/engine.clj`, `order-1.jsonl`).
- Copy the setup files into an empty directory without `.mise/`, `target/`, or `.cpcache/` to time bootstrap, or build the uberjar inside the spike folder and record `engine.jsa` with `-XX:ArchiveClassesAtExit=target/engine.jsa`.
