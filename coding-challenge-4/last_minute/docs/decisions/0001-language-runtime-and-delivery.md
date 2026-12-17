# 0001: Language, runtime, and delivery

- Status: Proposed, 2026-12-08
- Drivers: `load-budget`, `live-rule-change`, `run-sh-contract` ([drivers](../drivers.md))

## Decision

We choose Clojure on OpenJDK 25.0.2, a Java Development Kit (JDK) build. Judges need no preinstalled Java, Clojure, or Docker, provided `mise` is installed: `./run.sh --setup-only` installs the pinned tools and builds the uberjar before timed quoting begins.

The language choice and the one-time setup stay separate. The 60-second load budget counts quoting after a one-time `./run.sh --setup-only` pass (confirmed by the team and documented in `README.md` and `AGENTS.md`). Once the tools are installed, Clojure clears the 60-second budget with a wide margin.

Why Clojure and not another language that also clears the budget: the team prefers to learn functional programming on this challenge (team preference, not measured). Both developers know JVM tooling, and one uses Java and Kotlin regularly. Kotlin runs on the same JVM, so learning Clojure, not a measured Kotlin weakness, breaks the tie.

## Context

When a judge grades this submission, they run `./run.sh` on their own laptop, where Java, Clojure, or Docker may not be installed. That laptop also has to quote 1,000,000 orders in under 60 seconds and let us apply a small rule change live during a 10-minute demo. So the language choice and the bootstrap script pull on each other: a runtime that is fast once installed can still fail a timed run if downloading the toolchain eats the budget.

On the team side, both developers work in class-based languages and already know JVM tooling, with one using Java and Kotlin day to day (reported by the team). Kotlin would clear the same JVM bar with less syntax shift. Still, the team wants to learn functional programming in Clojure on this challenge, so learning Clojure breaks the tie rather than any measured weakness in Kotlin.

## Development tools and feedback

Staying on the JVM lets the team adopt Clojure's functional style while keeping familiar operational tools: Maven dependency management, Java interop, and Java Flight Recorder (JFR) profiling. That shared ground lowers the learning cost, though it is a familiarity advantage rather than proof that Clojure outperforms Kotlin here.

The same class-based background explains why [ADR 0002](0002-domain-values.md) leans toward named domain values. Clojure still welcomes plain maps and local integer math; the goal is catching cross-unit mistakes at explicit boundaries, not rebuilding a Java class hierarchy.

During the 10-minute live change, an interactive Clojure session lets a developer reload one edited function and rerun a focused test without restarting the JVM. That shortens the code-test loop, yet it only covers one slice of the clock: reading the judge's prompt, updating callers, rebuilding the jar, and running the full checks still take human time.

Alternative runtimes shift where that work lands. Babashka would drop the separate JDK install at the cost of a different runtime environment, while a GraalVM native image trades startup work for a slower, platform-specific build. Neither is a drop-in swap until we verify exact decimal parsing, output parity, and edit speed, so we leave both as open options without claiming unmeasured gains.

## Options

| Option | 1,000,000 orders | Delivery | Live 10-minute edit | Evidence |
| --- | --- | --- | --- | --- |
| `clojure-jvm` | `4.765 s` median on `openjdk-25.0.2` (spike engine, 3 interleaved runs, range `4.681` to `4.917 s`, observed) | JDK 25 install `27.84 s` for `215.4 MB` (one run). Full bootstrap `61.68 s` on JDK 25 (2026-12-08) and `81.6 s` on JDK 21 at about 3 MB/s (2026-12-01); different networks, single runs, observed | A rule-edit trial reran its small test suite in `7.3 ms` in an already-loaded session (JDK 21; the edit time itself was not measured). The jar rebuilt in `3.40 s` on JDK 25 (one run, dependencies cached) | [JVM version choice](../experiments/jvm-version-choice.md), [parallel pricing gain](../experiments/parallel-pricing-gain.md) (the spike engine), [cold setup cost](../experiments/cold-setup-cost.md), [virtual threads with locking](../experiments/virtual-threads-with-locking.md) |
| `native-binary` (GraalVM native image of the same code) | Not measured | A prebuilt image avoids the Java download. Platform coverage and native-image build time are unverified | Not measured. A judge who allows a JVM for live edits could still use a prebuilt image for the timed run (inferred) | Gap |
| `babashka` | Not measured. Interpreter speed at 16,667 orders/s is unknown | Needs no separate JDK (inferred). Download size per platform is unverified | Not measured | Gap |
| `python-oracle` | `12.09 s` on Python `3.14.7` and `16.09 s` on the test Mac's Python `3.9.6` (one run each, observed) | Whether judges have Python is unverified | Not measured | [Independent oracle agrees](../experiments/independent-oracle-agrees.md) |
| `elixir` | Not measured | Needs an Erlang/Elixir install (inferred) | Has an interactive shell (`iex`). No edit-time comparison | None |
| `kotlin` | Not measured | Same JVM. A fair comparison uses the same JDK and a reproducible package | Not measured | None |
| `go` | Not measured | A prebuilt executable avoids a runtime install on its own platform. Cross-platform delivery and toolchain setup are unverified | Not measured. A rebuild is needed after each edit | None |

Python clears the budget. We still prefer Clojure for the team goal above, and we keep the Python program as the independent oracle that checks our quotes ([ADR 0004](0004-contracts-for-agent-edited-code.md)). Elixir can run the same serial design; the team reports prior challenge experience with it. We did not compare Elixir, Kotlin or Go on speed or edit time.

## Delivery rules

1. Pin OpenJDK `25.0.2` and Clojure CLI `1.12.7.1681` in `mise.toml`. JDK 25 is the current long-term-support line (opened: [jdk.java.net](https://jdk.java.net/), 2026-12-08). On the spike, median times for 1,000,000 orders were `4.765 s` (25.0.2), `5.096 s` (21.0.2) and `4.987 s` (OpenJDK 27, exact build pin in `bench_jvms.sh`). All nine runs wrote identical bytes. The one-run jar builds took `3.40 s`, `4.39 s` and `3.35 s`, so JDK 25 is not the fastest builder. One more reason to prefer 25 over 21 applies only if pricing becomes parallel: JDK 25 avoided monitor pinning in the optional spike ([virtual threads with locking](../experiments/virtual-threads-with-locking.md)).
2. Pin the required tools in `last_minute/mise.toml` and write all setup and build logs to stderr, so stdout carries quote lines only. The current `run.sh` (opened) requires a preinstalled `mise` binary and runs `mise install` / `mise exec` with the host's inherited `mise` configuration and default caches rather than setting folder-local isolation variables. In the earlier cold-read audit (reported, before the address-NLP extension added Python and `uv`), `mise install` checked 12 inherited tools rather than only the four tools then pinned in `last_minute/mise.toml` (`babashka`, `java`, `clojure`, `clj-kondo`). Current `last_minute/mise.toml` pins six tools (`babashka`, `java`, `clojure`, `clj-kondo`, `python`, `uv`), so `./run.sh --setup-only` installs Python and `uv` alongside the JVM toolchain even when a caller runs only the judged engine. The earlier cold-setup experiment documented folder-local isolation variables for `mise` and Maven, which are not currently wired into `last_minute/run.sh`.
3. Provide `./run.sh --setup-only` to run `mise install` and build `target/last-minute-engine.jar`. A bare `./run.sh <data-dir>` does not run `mise install`; it assumes the pinned tools are already installed, rebuilds the uberjar only when missing or stale, and executes `java -jar`. On a clean machine without the pinned tools installed, run `./run.sh --setup-only` first.
4. Skip Application Class-Data Sharing (AppCDS). The JDK 21 spike reported `158` to `163 ms` saved for an `18.7 MB` archive; the saving on JDK 25 is unverified.

## Consequences

The spike engine ran 1,000,000 orders in `4.765 s` on OpenJDK 25.0.2 (observed). The earlier JDK 21 prototype ran them in `8.02 s` median with `flush-at-eof` (see [flush policy](../experiments/flush-policy-interactive-pipe.md)). The delivered `last_minute/` engine on OpenJDK 25.0.2 with `flush-per-line` quoted 1,000,000 orders in `9.39 s` (README baseline, reported) and `9.94 s` in the cold-read audit (`bb bench:load --with-oracle`, reported), both byte-identical with the Python oracle (`320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`).

## How to undo

A plain `java -jar` command works if the judge provides the pinned JVM. Babashka and native-image compatibility are unverified. Run the exactness, output and load checks before switching.

## Revisit when

- Organisers say that setup time counts toward the 60 seconds, or `run.sh` fails on a platform judges use. Then compare prebuilt delivery (native image, or a jar plus a judge-provided JVM) on clean machines.
- Only then run the two optional experiments: Babashka throughput on the 1,000,000-order file, and native-image build time, size and startup.

## Open questions

- Should `run.sh` restore the folder-local `mise` and Maven isolation variables from [cold setup cost](../experiments/cold-setup-cost.md) so parent `mise` configurations are ignored?
- Should `run.sh` install `clj-kondo` only for development and check scripts? It adds `19.1 MB` to the judge's install, and `last_minute/mise.toml` pins it today (opened).
- Do we ship a Windows `run.cmd`, or support macOS and Linux shells only?

## Scratchpads

- [00_preflight.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/00_preflight.clj)
- [02c_addresses_python.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02c_addresses_python.clj)
- [02d_routing.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02d_routing.clj)
