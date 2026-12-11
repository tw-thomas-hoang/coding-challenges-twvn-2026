---
aliases: [http-load-and-replicas]
category: decision-driving
---

# HTTP hold server under peak load: one process is fast, replicas need one owner per hub

On one 18-core laptop, a single capacity-hold server handled about 48,000 HTTP requests per second before its latency knee, with p99 under 0.3 ms below the knee. That is about twice the 22,222 requests per second of the heaviest synthetic flash minute for 1,000,000 orders a day. Replicas that each keep hold state in memory broke the capacity invariant under random routing: two replicas acknowledged 1.63 times a hub's daily capacity. Routing each hub to one owner from a shared table kept every hub at or under capacity. The replica runs could not measure scaling. The load generator and the balancer shared the machine with the servers, and that shared path capped every replica count at about 32,000 requests per second.

Terms used below: compare-and-swap (CAS) is the retry loop inside Clojure's `swap!`. Java Flight Recorder (JFR) records JVM events. The memory collection (GC) comparison sets the JVM's default collector (G1) against its low-pause collector (ZGC). The Universal Scalability Law (USL) fits throughput against replica count N.

## Pre-registration

Registered on 2026-12-11 before the first HTTP measurement run. Reading the inputs and historical logs came first. The protocol changes made after registration are listed under [Changes after registration](#changes-after-registration).

- Question: What limits one Ring/Jetty hold server, and can independent local replicas increase useful throughput without acknowledging bookings beyond a hub-day's capacity?
- Hypothesis: Independent replicas duplicate capacity ownership under random routing. Stable vehicle/hub routing preserves ownership while concentrating hot-hub work. Read-heavy traffic can scale differently from state-changing commands.
- Metric: Offered and completed arrivals, dropped arrivals, transport/status errors, HTTP throughput, HdrHistogram p50/p99/p99.9/max latency, server-side handler duration, mean in-flight work and Little's law, acknowledged booked grams by vehicle/hub/day, CAS attempts per command, JFR pinning and GC events, and async-profiler samples. Report successes and business rejections separately.
- Decision rule: A run with acknowledged bookings above effective capacity cannot support a deployment recommendation. Define an exploratory knee as the first step completing less than 95% of offered arrivals or with p99 above twice the preceding step. The exploratory knee is not an HTTP service-level objective. Compare five interleaved trials for runtime choices; effects smaller than their ranges are inconclusive. Fit USL descriptively, with residuals, not as a cloud forecast.
- What would falsify it: Random routing preserves the global capacity invariant during deliberate oversubscription; stable routing violates the invariant without membership changes; an offered-load increase continues to increase useful throughput proportionally without queue growth; or observed generator scheduling contradicts the claimed open model.
- Verdict: Supported for the invariant: random routing violated capacity at N = 2 and N = 8, and hub-owner routing never did. Supported for the single-server knee at about 48,000 requests/s in all three read mixes. Inconclusive for replica scaling: the shared-host load path capped every N at the same throughput, so the USL fit describes the test harness, not the server.

## Workload model

The fixture `../load/orders-1m.jsonl.gz` has 1,000,000 orders, all dated `2025-11-11`, and no time of day (observed). The traffic model therefore has two parts with different standing.

**Measured from the fixture.** Running the engine's own functions over the file gives 940,437 unique dispatched orders, 49,884 duplicate replays and 9,679 rejections (observed). The busiest hold key is the truck hub Nam with 33.9% of dispatched orders, so `1/p_max` is 2.95. Hồ Chí Minh City is the busiest origin, with 40.6% of raw rows, but its motorbike hub takes 24.7% of dispatched orders, because inter-province parcels move to the regional truck hubs. Both shares come from the [traffic analysis](../../dev/spikes/http-load-and-replicas/traffic-findings.md).

**Assumed.** The intraday shape is synthetic: hourly weights `1 1 1 1 1 2 3 5 7 7 6 5 5 6 7 8 8 7 6 5 4 3 2 1` (sum 102), with a flash minute at ten times the peak hour's baseline. Each hold is one `POST /holds` and one `POST /holds/book`. R reads per hold are half quote previews and half hub-state reads, swept at R = 1, 10 and 100.

| Reads per hold (R) | Average HTTP req/s | Peak-hour HTTP req/s | Flash-minute HTTP req/s | Flash minute at 20,000,000 orders/day (inferred, ×20) |
| --- | --- | --- | --- | --- |
| 1 | 34.7 | 65.4 | 653.6 | 13,072 |
| 10 | 138.9 | 261.4 | 2,614.4 | 52,288 |
| 100 | 1,180.6 | 2,222.2 | 22,222.2 | 444,444 |

The load generator draws hubs by these fixture weights with a seeded generator (seed `20251111`) and sends 1 g holds, so capacity exhaustion does not hide contention. The server's own capacity board (`../data/capacity.json`) is small, 40–100 kg per hub-day. The oversubscription runs therefore use 5 kg parcels to fill each hub-day within seconds.

## Method

All runs used one Apple Silicon laptop with 18 cores, OpenJDK `25.0.2`, a 2 GiB fixed heap, and Jetty 12 on virtual threads, as shipped. The load generator, balancer and every server shared the machine.

**Server observability.** The server gained three opt-in features for this study, each covered by tests in `bb test:http`:
- per-route HdrHistogram service time at `GET /metrics`, drained by `DELETE /metrics` between steps;
- per-hub counts of `swap!` attempts and completed commands, so `attempts - commands` is the number of compare-and-swap (CAS) retries;
- `GET /health`, and a shared assignment table that every replica and the balancer read. The server rejects a table with an overlap, a gap or an unknown hub, and answers `421 hub_not_owned` for a hub it does not own.

Service time runs from Ring handler entry to return. It excludes Jetty's queues and the response write.

**Load generator.** A comparison of k6 and Gatling against a 200 ms server pause chose k6 `0.57.0` with its `constant-arrival-rate` executor ([generator comparison](../../dev/spikes/http-load-and-replicas/generators/findings.md)). With enough virtual users (VUs), the pause appeared in k6's p99 (about 181 ms) with zero dropped arrivals. With 2 VUs, about 9% of arrivals were dropped and p99 read 36–43 ms. That is coordinated omission, visible only through the drop counter. In the Gatling `3.13.4` runs, p99 reached 84–325 ms with no pause at all, from an unidentified source. The server histogram never exceeded 1.1 ms, including during the pause. On arm64, the pinned wrk2 source does not build.

**Single server.** For each R, a fresh JVM, a 15 s warmup on a separate day, then 20 s steps at 1,000 to 64,000 requests/s, each step on a new day. Every step records client latency from k6's summary, the server histogram, CAS counts, CPU seconds of the server and of k6, and the capacity check.

**Capacity invariant.** After every step and every replica run, a checker compares, for each hub on that day, the bookings acknowledged to the client and the confirmed grams summed across replicas with the hub's effective capacity. A run fails if either exceeds capacity.

**Replicas.** N = 1, 2, 4 and 8 JVMs behind Caddy `2.11.9`, with two routing policies:
- `random`: every request goes to any replica;
- `hub`: requests carrying `X-Hub-Key` go to the hub's owner from the shared table, and quote previews go to any replica.

The table assigns hubs with rendezvous hashing over the replica identifiers. For each N and policy, three probes ran in order:
1. A full-capacity hold sent directly to every replica for every hub.
2. Oversubscription: 200 orders/s of 5 kg parcels for 10 s.
3. A throughput ladder at R = 10 from 8,000 to 48,000 requests/s.

**Profiling and runtime choices.** At 48,000 requests/s and R = 10, one run carried Java Flight Recorder (JFR) and async-profiler `4.2`; its latency is excluded. G1 and ZGC then ran five alternating fresh-JVM trials each at that load. A closed-model k6 run at 1, 8 and 64 VUs checked Little's law.

## Results

### Single server: knee at about 48,000 requests/s

Observed, one run per step, R = 10 shown; R = 1 and R = 100 follow the same pattern.

| Offered req/s | Completed req/s | Dropped | p50 (ms) | p99 (ms) | p99.9 (ms) | Server µs CPU per request | k6 µs CPU per request | CAS retries / commands |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 8,000 | 7,992 | 0 | 0.06 | 0.14 | 2.34 | 43.8 | 104.0 | 4 / 26,642 |
| 16,000 | 15,995 | 0 | 0.05 | 0.17 | 1.24 | 40.6 | 86.5 | 6 / 53,320 |
| 32,000 | 31,991 | 0 | 0.06 | 0.27 | 2.22 | 46.9 | 85.0 | 29 / 106,642 |
| 48,000 | 47,991 | 150 | 0.09 | 0.67 | 3.99 | 60.4 | 97.7 | 225 / 160,002 |
| 64,000 | 63,913 | 1,635 | 0.14 | 1.52 | 3.84 | 73.5 | 124.1 | 1,622 / 213,322 |

By the pre-registered rule, the knee is the 48,000 requests/s step for R = 1, 10 and 100. At each of those steps, p99 more than doubled: 0.24 to 0.52 ms at R = 1, 0.27 to 0.67 ms at R = 10, and 0.22 to 0.51 ms at R = 100. Arrivals started to drop at the same steps. Completed throughput stayed above 99% of offered.

**Where the knee comes from.** The knee is not hold logic. At the knee, an async-profiler CPU profile put 31.8% of server samples in `kevent`, 18.6% in thread waits (`__psynch_cvwait`) and about 13% in socket reads and writes. The hold state machine took about 1%, pricing about 3%, `swap!` 0.5% and the HdrHistogram recording 0.01% (observed, one profiled run). Server CPU per request rose from about 41 µs to 74 µs between 16,000 and 64,000 requests/s. Over the same steps, the generator used 1.6–2.4 times the server's CPU per request. So the generator and the server competed for one machine. Separating their limits needs the generator on another host (inferred).

**CAS contention is small.** Even at 64,000 requests/s and R = 1, retries were 2.4% of hold and book commands (18,501 of 765,380). At R = 100 they stayed under 0.1%. The hot hub's atom is not the limit at these rates (observed).

**Little's law holds.** In the closed-model control, throughput times mean latency gave 0.84, 6.98 and 60.6 requests in flight for 1, 8 and 64 VUs, that is 84%, 87% and 95% of the known concurrency. The shortfall is k6's own time between requests, which `http_req_duration` excludes (inferred). In the open-model steps, the same product stayed between 0.2 and 13 requests in flight.

**Virtual threads did not pin.** A 40 s JFR recording at the knee recorded 0 `jdk.VirtualThreadPinned` and 0 `jdk.JavaMonitorEnter` events, and 47 G1 collections with a longest pause of 11.8 ms (observed).

### GC choice: ZGC trades handler time for tail latency

Five alternating fresh-JVM trials per collector, 48,000 requests/s, R = 10, 2 GiB heap (observed).

| Collector | Client p99.9 (ms) | Client max (ms) | Dropped arrivals | Server handler p99.9 (ms) | Server µs CPU per request |
| --- | --- | --- | --- | --- | --- |
| G1 | 6.05–6.37 | 10.9–17.1 | 670–1,061 | 0.06–0.07 | 60.5–62.6 |
| ZGC | 1.94–2.22 | 7.3–28.2 | 51–122 | 0.64–0.75 | 65.6 |

With ZGC, client p99.9 fell by about two thirds and dropped arrivals by about a factor of eight. The ranges do not overlap. That said, handler p99.9 rose tenfold and CPU per request by about 7%. Both collectors saw 0–22 connection resets per run near the knee. Client p99.9 is what a caller waits for, so the client column decides the comparison.

### Replicas: random routing overbooks, hub owners do not

**Direct last-capacity race.** For each of the seven hubs with capacity, a full-capacity hold went straight to every replica (observed):

| N | `random`: replicas accepting each hub | `hub`: replicas accepting each hub | `hub`: replicas answering `421` per hub |
| --- | --- | --- | --- |
| 1 | 1 | 1 | 0 |
| 2 | 2 | 1 | 1 |
| 4 | 4 | 1 | 3 |
| 8 | 8 | 1 | 7 |

Under `random`, every replica owns every hub, so each accepts the full capacity. Under `hub`, exactly one replica per hub accepted. The ownership claim in this record therefore rests on that observation and on the table check, not on configuration alone.

**Oversubscription through the balancer.** 2,000 orders of 5 kg each over 10 s (observed):

| N | Policy | Holds granted | Bookings acknowledged | Failed bookings | Hubs over capacity | Worst acknowledged / capacity |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | random, hub | 100 | 100 | 0 | 0 | 1.00 |
| 2 | random | 200 | 110 | 90 | 4 | 1.63 |
| 4 | random | 380 | 85 | 295 | 0 | 1.00 |
| 8 | random | 688 | 90 | 598 | 2 | 1.38 |
| 2, 4, 8 | hub | 100 | 100 | 0 | 0 | 1.00 |

Random routing fails in two ways at once. A booking that lands on a replica that never saw the hold returns `404`, so most bookings fail as N grows. The bookings that do succeed can exceed capacity, because each replica counts only its own. At N = 4 no hub went over, only because so few bookings reached the right replica. That is luck, not a guarantee.

**Throughput ladder.** Every N and both policies completed about 32,000 requests/s with under 1% dropped. Every N collapsed at 48,000 requests/s to 2,300–6,600 completed requests/s, with p99 above 5 s (observed). The USL fit is degenerate: normalized throughput is 1.00 at every N, so α fits at 1.00. Still, the flat line belongs to the shared load path, not the replicas. The generator used 73–77 CPU-seconds per 640,000 requests at every N. Server CPU rose from 47 to 84 CPU-seconds as N went from 1 to 8. The balancer's CPU was not measured.

**Hub ownership is uneven.** With 9 hubs, rendezvous hashing gave the busiest replica 67.3% of hold traffic at N = 2 and 76.8% at N = 4 and N = 8. Under the equal-cost model, the hold-traffic ceiling from ownership is then 1.49× at N = 2 and 1.30× at N = 4 or 8, against the 2.95× that one-hub-per-owner would allow (inferred from the table and fixture weights). Reads are not owned and can go to any replica.

## Limits

- **One shared machine.** Generator, balancer and servers competed for 18 cores. The single-server knee is the knee of this whole setup. The replica ladder measured the harness.
- **Coarse ladder.** The replica steps jumped from 32,000 to 48,000 requests/s. A finer ladder could find a different peak per N, but the step that collapses would still be shared.
- **Synthetic timing and parcel mass.** The intraday profile is assumed. Throughput runs use 1 g holds and oversubscription uses 5 kg; neither replays real parcel weights against the small HTTP capacity board.
- **No durability.** Hold state is volatile in every replica. Restart, failover and membership changes were not tested; the table is static during a run.
- **One run per step.** Single-server steps and replica steps ran once each. Only the GC comparison has five trials per side.
- **Thread model not compared.** The virtual-thread pool showed no pinning, and a platform-thread variant was not built. Thread waits took 18.6% of CPU samples, so the question stays open.

## Decisions for Thomas

The study gives evidence for each choice; it does not set product requirements.

1. **Peak traffic to plan for.** The fixture supports only a daily total. The synthetic flash minute for 1,000,000 orders/day is 654 to 22,222 HTTP requests/s by read mix. At 20,000,000 orders/day it is 13,072 to 444,444. One laptop process reached its knee at about 48,000 requests/s.
2. **HTTP latency target.** Below the knee, measured p99 stayed under 0.3 ms and p99.9 under 4 ms on loopback. Pick a target before choosing a collector: with ZGC at the knee, p99.9 was 1.9–2.2 ms instead of 6.1–6.4 ms.
3. **Deployment target: decided.** Thomas set it from the organisers' kickoff (reported by Thomas): for this challenge, everything runs on the team's own laptop, to keep the scope controlled. On a laptop, one process covers the 1,000,000-order flash minute with about twice the headroom, so the replica runs stay a demonstration of hub ownership rather than a capacity requirement. A cloud test would need a separate generator host before any scaling number means anything; it is out of scope.
4. **May replicas share state?** Independent in-memory replicas with random routing overbooked by up to 1.63×. Hub owners from a validated shared table never overbooked, but they concentrate up to 77% of hold traffic on one replica with this table. The alternatives are shared state (a store with an atomic capacity check) or a better hub assignment, and the measured hold contention does not yet require either.

## Balancer choice

HAProxy and nginx are the standard production balancers on Linux. Neither runs here without touching the Mac toolchain. Building HAProxy `3.2.9` through mise from its checksum-pinned source failed at the link step: `ld: tapi error: malformed file … unknown architecture arm64e.x1-macos`. An nginx install would need Homebrew or the same source build. Installing Caddy `2.11.9`, by contrast, needs no compiler, because mise fetches a pinned prebuilt binary. A few lines of configuration cover both policies, so it is the simplest tool that works locally. The two routing policies tested here are random choice and a header-to-owner map. All three products offer both, so the result does not depend on Caddy (inferred). At the 20,000,000-order scale, any of the three adds one process per balancer node and no new operational burden.

## Changes after registration

- The stall in the generator comparison first reached the `mise` launcher instead of the server JVM, so no pause happened. The run was discarded and repeated after the script found the JVM by its listening port.
- The Gatling simulation moved from Java to Kotlin `2.2.20` before the reported run.
- Single-server steps rose from a planned top of 16,000 requests/s to 64,000 after the first run showed no knee below 16,000.
- The assignment table gained an explicit replica list, so a replica that owns no hub can still serve quote previews.
- CPU accounting for the server and k6 was added to every step after the first single-server run; the reported tables come from the rerun.

## Reproduce

Spike folder: [dev/spikes/http-load-and-replicas/](../../dev/spikes/http-load-and-replicas/README.md). The README pins every tool in a spike-local `mise.toml`, gives the commands in order, the inputs and seed, and the expected output and run time of each stage. Observed wall times: generator comparison 2 min 38 s, single-server steps 9 min 8 s, profiling and GC trials 8 min, replica runs 19 min 15 s. Raw output stays in temporary directories outside Git. The judged `./run.sh` and its 1,000,000-order checksum are unchanged.

## Prior evidence and decision informed

The [HTTP stack comparison](http-stack-comparison.md) reported closed-loop bursts; this study replaces those with open-model arrivals. The [hub scale, skew and burst study](hub-scale-skew-and-burst.md) supplied the `1/p_max` model used above.

This experiment informs [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md). The judged single-writer contract in ADR 0006 is unchanged.
