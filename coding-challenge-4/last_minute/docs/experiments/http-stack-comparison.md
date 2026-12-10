---
aliases: [http-stack-comparison]
category: decision-driving
---

# HTTP adapter correctness before throughput


Registered after the run. Integration reruns and their complete outputs are recorded in [the reproduction guide](../reproduce.md).
## Pre-registration

- Question: Can the historical JDK HTTP adapter satisfy the same wire contract as a Ring handler on Jetty or http-kit, and what startup and burst costs accompany each stack?
- Hypothesis: Framework routing, JSON decoding and request coercion remove HTTP-boundary inconsistencies, while adding startup and dependency cost.
- Metric: Passed cases out of 18 live-server contract cases; burst transport/status errors, attempted requests/s and p50/p99 milliseconds; five fresh-JVM readiness times per condition; optional jar bytes and pure hold-command microseconds/op.
- Decision rule: Retrospectively, require 18/18 contract cases before comparing speed. Prefer zero saved burst errors over higher attempted requests/s with failures. Do not infer production capacity from same-machine bursts.
- What would falsify it: The historical JDK adapter passes all 18 cases on the pinned runtime, a framework adapter fails the shared contract, or saved reliability results reverse under the same workload and configuration.
- Verdict: The saved bursts favour Jetty for transport reliability, not universal throughput. The integration rerun reproduced JDK 10/18, Jetty 18/18, and http-kit 18/18, with the expected combined exit 1. The small smoke had zero errors in all six bursts. Those observations do not upgrade the old full-burst measurements.

These six fields were reconstructed after the original comparison. No before-run pre-registration was retained. The decision rule is an interpretation of the available evidence, not a claimed original threshold.

## Setup and one-command contract reproduction

The [spike README](../../dev/spikes/http-stack-comparison/README.md) contains the artifact inventory and optional benchmark, cold-start, jar-build, and hold-scale commands. No pre-existing author-side temporary checkout is needed. The wrapper creates a fresh archive itself.

Prerequisites are Git history containing `46cb165`, Bash, mise, curl, Perl, tar, and access to Maven Central and Clojars for uncached dependencies. Install the tools from the historical configuration. Run these commands from the repository root:

```bash
mise install java@openjdk-25.0.2 clojure@1.12.7.1681 babashka@1.13.230 clj-kondo@2026.10.26
bash coding-challenge-4/last_minute/dev/spikes/http-stack-comparison/rerun.sh contract
```

After prerequisite installation, the second command alone is enough. The wrapper rejects Java versions other than **25.0.2**. Clojure CLI is pinned to `1.12.7.1681`; the Clojure library is `1.12.7`. The standalone dependency file also pins data.csv `1.1.0`, Jsonista `1.0.2`, Malli `0.20.3`, Reitit `0.11.0`, Muuntaja `0.6.12`, ring-jetty-adapter `1.15.6`, http-kit `2.9.0`, slf4j-nop `2.0.17` and tools.build `0.10.14`.

The reconstruction has three inputs and one working directory:

```text
46cb165 data/ + src/ + mise.toml --git archive--> temporary challenge tree
spike adapters + harnesses + deps + build ------copy--> archived last_minute/
archived last_minute/ --load ../data; serve loopback--> shared HTTP contract
```

Specifically, `git archive 46cb165` selects `coding-challenge-4/data`, `coding-challenge-4/last_minute/src` and `coding-challenge-4/last_minute/mise.toml`. The wrapper overlays only the spike files, then changes into the archived `last_minute`. The harness's `../data` path is cwd-relative. The current application's source and dependencies do not participate.

Before entering the archive, the wrapper resolves tools with `mise -C "$spike" exec java@openjdk-25.0.2 clojure@1.12.7.1681`. Inside the archived directory, the actual command uses those tools directly:

```bash
clojure -M:ext-http-ring:ext-http-jetty:ext-http-httpkit:ext-http-contract \
  -m last-minute.coding-challenge-4.http-contract jdk jetty httpkit
```

The historical expected summary is:

```text
|**total pass**|10/18|18/18|18/18|
```

**Expected process status is 1**, because the JDK adapter has historical contract failures. The wrapper preserves that status. A green exit is not the expected reproduction. Individual failure details appear after the matrix. Framework-only `rerun.sh contract jetty httpkit` is expected to return 0. The harness starts each server on an ephemeral loopback port and stops the server in `finally`.

Allow seconds to tens of seconds with cached dependencies; that range is an estimate, not a retained timing. Tool and Maven downloads add unmeasured time. If the version guard fails, install the pinned tools and retry. If the commit is absent, fetch the missing history. Temporary archives are removed on exit unless `KEEP_WORKDIR=1` is set.

## What the shared contract tests

The 18 cases call real servers through Java's HTTP/1.1 client. The cases cover wrong methods, malformed JSON, missing required fields in bodies and query parameters, a 2 MiB request rejected as too large, unknown routes, hold creation/book/release, hub-state arithmetic, quote preview, invalid vehicle and weight, over-capacity rejection, and a 64-client race for the final room.

The race expects exactly one 201, 63 responses of 409, zero remaining capacity and no over-allocation. Error cases require the expected status, a JSON content type and the `{"error": <code>}` shape. The test is shared across all three adapters; the Ring handler is shared between Jetty and http-kit.

The JDK adapter must fail exactly these eight cases. Jetty and http-kit must pass every case. A different set of failures is a discrepancy, even when the total remains 10/18. Markdown column padding is not significant.

| Case name | Expected historical JDK observation |
| --- | --- |
| `405 GET /holds` | Status 400 with `invalid_vehicle`, not 405 |
| `405 POST /hub-state` | Status 200 with JSON hub state, not 405 |
| `400 malformed JSON POST /holds` | `IOException: HTTP/1.1 header parser received no bytes` |
| `400 missing now_epoch_s POST /holds` | The same no-response IOException |
| `400 missing day POST /holds/book` | The same no-response IOException |
| `400 missing now_epoch_s GET /hub-state` | The same no-response IOException |
| `413 2 MiB body POST /holds` | Status 201 with `held`, not 413 |
| `404 GET /nope` | Status 404 with HTML, not the required JSON error body |

All remaining ten cases must pass on JDK. The [complete observed contract log](../../dev/journals/reproduction-verification/http-stack-contract.log) includes every case and the failure details. No original primary contract-output log was retained. The linked integration log is a new run, not a recovered historical transcript.

## Saved burst and cold-start results

Primary logs are [first run, concurrency 256](../../dev/spikes/http-stack-comparison/test-ext-http/results/burst-run1-conc256.log) and [second run, concurrency 256/64 and JDK idle-limit condition](../../dev/spikes/http-stack-comparison/test-ext-http/results/burst-run2-conc256-conc64-jdkidle.log). Both retain all outcomes, including errors. Neither log records the host model, OS, CPU count or a Java-version banner. Java 25.0.2 comes from the prototype's pinned `mise.toml`, not from a runtime banner in those logs.

Each measured burst has 5,000 requests. The suite warms the server with 2,000 previews, then measures three preview and three hold bursts on one server. The following cells list runs 1, 2 and 3 in order; no average or confidence interval has been manufactured.

| Saved condition | JDK errors per burst | Jetty errors per burst | http-kit errors per burst |
| --- | --- | --- | --- |
| First run, preview, concurrency 256 | 19 / 19 / 0 | 0 / 0 / 0 | 0 / 0 / 86 |
| First run, holds, concurrency 256 | 1305 / 966 / 257 | 0 / 0 / 0 | 0 / 0 / 0 |
| Second run, preview, concurrency 256 | 58 / 67 / 99 | 0 / 0 / 0 | 32 / 259 / 236 |
| Second run, holds, concurrency 256 | 1238 / 1070 / 835 | 0 / 0 / 0 | 0 / 16 / 0 |
| Concurrency 64, preview | 0 / 0 / 0 | 0 / 0 / 0 | 7 / 72 / 103 |
| Concurrency 64, holds | 0 / 0 / 0 | 0 / 0 / 0 | 54 / 0 / 0 |
| JDK idle limit 1000, preview, concurrency 256 | 0 / 0 / 2 | not run | not run |
| JDK idle limit 1000, holds, concurrency 256 | 159 / 0 / 0 | not run | not run |

Jetty has zero errors in all saved conditions. The JDK transport failures include `HTTP/1.1 header parser received no bytes`; http-kit failures include `Connection reset by peer`. Lower concurrency eliminates the saved JDK errors. Raising `sun.net.httpserver.maxIdleConnections` to 1000 reduces but does not eliminate JDK errors in the saved concurrency-256 condition. Those interventions limit any claim that an adapter is inherently unreliable under every configuration.

Jetty also pays a startup cost. In the first run, all five JDK readiness times are 998–1019 ms, versus 1813–1997 ms for Jetty and 1659–2402 ms for http-kit. The second concurrency-256 run is slower for every adapter, so a single cold-start number would hide run conditions. These are fresh-JVM launches with unreported OS-cache state.

The evidence does not make Jetty the latency winner. In the first run's third hold burst, Jetty p99 is **822.078417 ms**, versus http-kit **379.746041 ms**; both bursts have zero errors. Read the complete logs for throughput, p50, p99 and maximums rather than treating a reliability verdict as a speed ranking.

## Boundaries of the measurement

Attempted requests/s includes failures. Preview succeeds only at status 200; holds count either 201 or 409 as success. Client request latency excludes semaphore waiting and body construction; wall time includes task scheduling and queued work. Client and server compete on the same machine.

The server is reused across bursts, and unique holds accumulate. A later hold burst therefore measures a larger state than an earlier burst. The imported `hold_scale.clj` can isolate pure command cost at 0, 1,000, 5,000 and 15,000 existing holds, but no primary output from that probe was retained. Likewise, `build_http.clj` supplies a jar-footprint recipe without retained jar-size results. No numerical claim is made for either probe.

The repository-local wrapper adds Java guarding, configurable ports, a 500-request/concurrency-16 smoke, bounded readiness, and server teardown. Those operational changes do not rewrite the saved historical logs. The reproduction guide records the integration contract and smoke executions.

## Decision informed

ADR 0006 is the related HTTP-extension decision. The evidence supports treating the JDK adapter as a minimal demonstration with known historical boundary failures, and Jetty as the strongest saved reliability result among the compared prototypes. The evidence does not justify replacing the current adapter without a separate decision and current-head validation.

Required owner action is a reciprocal reference from ADR 0006 to `docs/experiments/http-stack-comparison.md`. The ADR is outside this import's ownership, so no one-way Markdown ADR link is created. The experiment and [spike README](../../dev/spikes/http-stack-comparison/README.md) link to each other.
