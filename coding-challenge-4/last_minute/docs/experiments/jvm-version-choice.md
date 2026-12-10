---
aliases: [jvm-version-choice]
category: decision-driving
---

# OpenJDK 25 has the lowest measured median stream time

## Pre-registration

- Question: How do OpenJDK `21.0.2` (the previous Long-Term Support (LTS) release), OpenJDK `25.0.2` (the current LTS release), and OpenJDK 27 (the latest stable feature release) compare on cold setup, uberjar build time, 1,000,000-order wall clock, and byte-identical stdout?
- Hypothesis: Both the current LTS release (`25.0.2`) and the latest stable feature release (OpenJDK 27) will match or beat OpenJDK `21.0.2` on throughput and build speed with a modest download increase (`~20 MB`) while keeping byte-identical output.
- Metric: The official macOS `arm64` tarball size (MB), the cold `mise` install time (seconds), the `clojure -T:build uber` wall clock (seconds), the 1,000,000-order median and min/max spread across 3 interleaved runs, and the exact SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012`.
- Decision rule: Pin the current LTS release (`openjdk-25.0.2`) if it matches or beats `21.0.2` on 1,000,000-order runtime and uberjar build time, keeps cold install within 15% of `21.0.2`, and produces identical SHA-256 output. Prefer OpenJDK 27 only if it beats `25.0.2` cleanly enough to offset a shorter feature-release support window.
- What would falsify it: Any SHA-256 mismatch, Clojure `1.12.7` incompatibility on Java Development Kit (JDK) 25 or 27, or `25.0.2` regressing in runtime or cold install time relative to `21.0.2`.
- Verdict: Supported. OpenJDK `25.0.2` won on 1,000,000-order speed (`4.765 s` vs `5.096 s` on `21.0.2` and `4.987 s` on OpenJDK 27), cut uberjar build time by 22.6% (`3.40 s` vs `4.39 s`), installed fastest (`27.84 s`), and matched SHA-256 on every run.

## Setup

- Release status came from [jdk.java.net](https://jdk.java.net/), [jdk.java.net/27](https://jdk.java.net/27/), and the [Adoptium release API](https://api.adoptium.net/v3/info/available_releases) (`opened` on 2026-12-08). The reported current LTS line is JDK 25; `25.0.2` is the tested patch. The comparison script pins the JDK 27 build explicitly; its exact pin is in `bench_jvms.sh`.
- Machine: Apple Silicon laptop, 18 cores (`arm64`), Clojure CLI `1.12.7.1681`, `mise` isolated per JDK inside a clean `$TMPDIR` folder (observed).
- Engine: `dev/spikes/parallel-pricing-gain/src/spike/engine.clj` built as a standalone `9 MB` uberjar per JDK using a shared local Maven cache (pure compile and packaging time, with zero network traffic in the build step).
- Load input: uncompressed `load/orders-1m.jsonl` (`1,000,000` lines, `231.5 MB`), `1` warmup run followed by `3` interleaved timed runs across all three JDKs.

## Command

```bash
cd dev/spikes/jvm-version-choice
./bench_jvms.sh ../../../..
```

## Result

Official download sizes (`opened` via HTTP `HEAD` on `download.java.net`), cold `mise` installs (single clean run each), uberjar builds (single run each), and 1,000,000-order interleaved timings (3 runs each, observed):

| OpenJDK version | Release tier (`opened`) | Tarball / unpacked size | Cold `mise` install | Uberjar build (`9 MB`) | 1,000,000-order median (3 runs) | Min to max spread | Stdout SHA-256 |
| --- | --- | --- | ---: | ---: | ---: | --- | --- |
| `openjdk-21.0.2` | Previous LTS | `197.5 MB` / `328 MB` | `29.09 s` | `4.39 s` | `5.096 s` | `4.988 s` to `5.155 s` | `9d1266d6...a012` (3/3) |
| `openjdk-25.0.2` | Current LTS | `215.4 MB` / `370 MB` | `27.84 s` | `3.40 s` | `4.765 s` | `4.681 s` to `4.917 s` | `9d1266d6...a012` (3/3) |
| OpenJDK 27 (latest patch) | Latest stable GA | `219.4 MB` / `375 MB` | `36.68 s` | `3.35 s` | `4.987 s` | `4.984 s` to `5.218 s` | `9d1266d6...a012` (3/3) |

Every single run across all three JDKs emitted byte-identical stdout (`9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012`). OpenJDK `25.0.2` ran `6.5%` faster than `21.0.2` on 1,000,000 orders (non-overlapping ranges: `4.681` to `4.917 s` vs `4.988` to `5.155 s`), built the uberjar `0.99 s` faster (`3.40 s` vs `4.39 s`), and includes [JDK Enhancement Proposal (JEP) 491](https://openjdk.org/jeps/491) (`opened`, shipped in JDK 24).

## What limits the number

Network throughput fluctuates across single-run downloads, which explains why `25.0.2` (`215.4 MB`) finished downloading slightly ahead of `21.0.2` (`197.5 MB`) while OpenJDK 27 (`219.4 MB`) took `36.68 s`. On execution, both newer JDKs shortened `tools.build` ahead-of-time compilation by roughly `1 s`, and `25.0.2` delivered the fastest warm 1,000,000-order stream while carrying long-term support.

## Decision informed

Informs [ADR 0001](../decisions/0001-language-runtime-and-delivery.md), which pins `openjdk-25.0.2` (current LTS), and [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), which cites the JDK 25 pricing time.

## Reproduce

- Spike folder: [dev/spikes/jvm-version-choice/](../../dev/spikes/jvm-version-choice/) (`bench_jvms.sh`).
- Run `./bench_jvms.sh ../../../..` from inside that spike folder with `mise` and `clojure` available.
