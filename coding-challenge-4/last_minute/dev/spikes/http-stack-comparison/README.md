# HTTP stack comparison at commit `46cb165`

Compare the historical JDK HTTP server with a shared Ring handler on Jetty and http-kit without changing the current application. The [experiment report](../../../docs/experiments/http-stack-comparison.md) separates saved measurements from expected contract results.

The important result is a red contract run. The historical JDK adapter is expected to pass **10/18** cases; Jetty and http-kit are expected to pass **18/18** each. The combined command must return **exit 1**. A green combined run would not reproduce the reported historical result.

## Setup and contract

Run from the repository root. Install Git, Bash, mise, curl, Perl and tar. Fetch repository history containing `46cb165` if the clone is shallow. Maven Central and Clojars access is needed for an uncached dependency download.

```bash
mise install java@openjdk-25.0.2 clojure@1.12.7.1681 babashka@1.13.230 clj-kondo@2026.10.26
bash coding-challenge-4/last_minute/dev/spikes/http-stack-comparison/rerun.sh contract
```

The second command alone reconstructs the historical engine and runs the contract once the prerequisites are installed. The wrapper performs these steps.

```text
commit 46cb165 --git archive--> temporary data/, src/ and mise.toml
spike files   --copy---------> temporary last_minute/
contract     --HTTP calls---> historical JDK, Ring/Jetty, Ring/http-kit
```

No current `src/`, `test/`, `deps.edn` or data files participate. The archive contains only `coding-challenge-4/data`, `coding-challenge-4/last_minute/src` and `coding-challenge-4/last_minute/mise.toml`. The wrapper overlays this spike's adapters, harnesses, standalone dependencies and build file. The working directory is the archived `last_minute`, because the harness reads `../data`.

The wrapper resolves tools before entering the archive with `mise -C "$spike" exec java@openjdk-25.0.2 clojure@1.12.7.1681`. The actual contract invocation inside the archive then uses plain Clojure:

```bash
clojure -M:ext-http-ring:ext-http-jetty:ext-http-httpkit:ext-http-contract \
  -m last-minute.coding-challenge-4.http-contract jdk jetty httpkit
```

Expected summary, also observed in the integration rerun recorded in [the reproduction guide](../../../docs/reproduce.md):

```text
|**total pass**|10/18|18/18|18/18|
```

The harness also prints a case matrix and failure detail. Every adapter starts on an ephemeral loopback port and stops in `finally`. `rerun.sh` preserves the Clojure process's non-zero status and deletes the temporary archive on exit. It never converts the expected JDK failures into a pass. To isolate the framework adapters, pass `contract jetty httpkit`; the expected status for that command is 0.

Compare the eight JDK failure names and response modes in [the experiment contract expectations](../../../docs/experiments/http-stack-comparison.md). A count of 10/18 alone is insufficient. The [complete observed log](../../journals/reproduction-verification/http-stack-contract.log) records the matrix. Ignore Markdown column padding. Do not invoke mise from inside the temporary archive or change its trust settings.

Budget seconds to tens of seconds with cached dependencies (an estimate, not a saved timing). First-time tool and dependency downloads take longer. The wrapper and comparison script reject any Java version other than **25.0.2** with exit 2. Install the pinned tools and retry if the version guard fails. If Git cannot resolve the commit, fetch the missing history and retry.

## Small benchmark smoke

```bash
cd coding-challenge-4/last_minute/dev/spikes/http-stack-comparison
HTTP_PORT=18281 bash rerun.sh smoke
```

The smoke runs 500 preview requests and 500 hold requests per adapter, at concurrency 16, without cold launches or the full benchmark warm-up. Override `BURST_N`, `BURST_CONC` or `HTTP_PORT` when needed. Every result includes `:n`, `:conc`, `:errors`, percentiles and attempted requests/s. Read `:errors`; benchmark exit 0 does not assert an error-free run.

The comparison script waits at most 30 seconds for server readiness, prints the server log on failure, and kills and reaps each server on normal exit, failure, interrupt or termination. Choose an unused `HTTP_PORT` if startup fails. Contract ports are independent of `HTTP_PORT`.

## Full benchmark and cold launches

Run only when the full comparison is wanted. These commands are not the default smoke.

```bash
# Five fresh JVM launches, then 2,000 preview warm-ups and three 5,000-request
# bursts of each workload per adapter, at concurrency 256.
bash rerun.sh bench jdk jetty httpkit

# Lower-concurrency condition from the saved second log.
BURST_CONC=64 bash rerun.sh bench

# JDK idle-connection condition from the saved second log.
SERVER_OPTS=-Dsun.net.httpserver.maxIdleConnections=1000 bash rerun.sh bench jdk

# Cold launches only. Classpath resolution is outside the measured interval.
COLD_RUNS=5 bash rerun.sh cold jdk jetty httpkit
```

Cold time runs from JVM launch to a successful `/hub-state` readiness response. The portability wrapper adds bounded readiness and teardown; the imported original measurements were made before those wrapper changes. Fresh-process launches do not mean cold OS file caches.

The suite uses one live server per adapter. Holds accumulate across measured bursts. A hold response of 201 or 409 counts as success; preview requires 200. Latency starts after the client acquires its concurrency permit and builds the request body, so percentiles exclude waiting for a permit. Requests/s includes failed attempts. Client and server share one machine. The logs do not establish production capacity or an adapter-only hold throughput limit.

## Jar build and hold scaling

```bash
# Preserve the archive so generated jars remain available after the command.
KEEP_WORKDIR=1 bash rerun.sh jars

# Explicit single-jar build through the same reconstructed working directory.
KEEP_WORKDIR=1 bash rerun.sh exec clojure -T:build build-http/uber \
  :aliases '[:ext-http-ring :ext-http-jetty]' :out '"target/sizes/jetty.jar"'

# Pure hold-command cost at 0, 1,000, 5,000 and 15,000 existing holds.
bash rerun.sh hold-scale
```

The jar command prints file sizes in bytes for JDK, Jetty and http-kit. `build_http.clj` AOT-compiles the CLI entry point and packages the selected dependencies. The jars are dependency-footprint probes, not standalone HTTP-server launchers. No historical jar-size output was retained here.

The hold-scale harness performs 2,000 warm-up calls and 2,000 measured calls at each size, printing `us/op`. State construction happens outside the measured interval. No historical hold-scale output was retained here, so rerun the harness rather than quoting an undocumented number.

With `KEEP_WORKDIR=1`, the wrapper prints the retained archived `last_minute` directory. Remove the enclosing `http-stack-comparison.*` temporary directory when finished. By default generated jars and caches disappear with the archive; dependency caches managed by Clojure and mise remain outside the spike.

## Inventory and provenance

- `ext-http/last_minute/coding_challenge_4/ext/http_ring*.clj` contains the original shared Ring handler and two server adapters.
- `test-ext-http/last_minute/coding_challenge_4/{http_contract,http_bench}.clj` contains the original live-server contract and benchmark namespaces.
- `test-ext-http/compare.sh` retains the original launch/workload design with Java guarding, configurable port, smoke mode, bounded readiness and teardown added for reruns.
- `test-ext-http/results/burst-run1-conc256.log` and `burst-run2-conc256-conc64-jdkidle.log` are imported primary output, including failures and dependency-download lines. The results were not regenerated during the import.
- `test-ext-http/results/hold_scale.clj` and `build_http.clj` are original probes. `deps.edn` retains the prototype's base dependency versions and HTTP/build aliases, without unrelated test/routing aliases.
- `rerun.sh` is the repository-local reconstruction wrapper. It imports no original targets, jars or caches.

The source artifacts came from the prototype checkout at `$TMPDIR/StackPrototyper-wt/coding-challenge-4/last_minute`. No source-session transcript has been reconstructed. ADR 0006 is the related decision. Its owner must add a reciprocal reference to `docs/experiments/http-stack-comparison.md`; no one-way ADR Markdown link is added here.
