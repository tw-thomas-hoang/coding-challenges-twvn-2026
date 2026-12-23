# 0006: One writer and ordered output

- Status: Accepted, 2026-12-08
- Drivers: `arrival-order`, `load-budget`, `run-sh-contract` ([drivers](../drivers.md))

## Decision

Process orders in arrival order. One writer owns the first result of each `order_id` and the hub capacity. For the judged baseline, `./run.sh` reads stdin and writes one quote line per input line to stdout in input order, flushing standard output after every quote line (`flush-per-line`, confirmed by the team, 2026-12-08). Pricing stays sequential by default.

We also write the members of each JSON line in the order of the brief's example. While not required by the brief, fixed key order keeps text comparisons stable.

Organisers are reported to be open-minded on delivery transport, so an HTTP or gRPC wrapper remains possible as a post-baseline extension layer without replacing the judged `./run.sh` stdin/stdout baseline.

## Context

Two pieces of run state make arrival order non-negotiable: daily hub capacity and the first recorded result for each `order_id`. Picture a 60 kg hub receiving three 25 kg parcels followed by one 10 kg parcel (hypothetical, from brief section 2.3). The third parcel slips to tomorrow, leaving 10 kg free so the fourth parcel still fits today. If two threads reserve capacity at once, thread scheduling decides who slips. Arrival order likewise decides which quote gets locked in for a duplicate `order_id`.

On the output edge, the brief asks that input be "read and written one line at a time" (section 3.2), which bundles three separate expectations that are easy to blur:

- **Line order:** one quote line per input line, in arrival order (required by the brief).
- **Member order:** the order of JSON keys inside each line (shown in the brief's example, not required, yet helpful for text diffs).
- **Visibility:** when a waiting caller actually sees a completed quote line, since the brief does not say whether a judge pipes a whole file or waits for each quote before sending the next order.

**Single-process stream (component level, one JVM process):**

```mermaid
flowchart LR
  stdin["standard input: one order per line"] -->|"raw line"| decode["decode JSON, read order_id"]
  decode -->|"order_id"| seen
  subgraph writer["single writer: owns first-seen lines and hub capacity"]
    seen{"order_id seen before?"}
    reserve["reserve capacity for quoted orders only, store first line"]
  end
  seen -->|"yes: stored first line, duplicate true"| out["standard output: complete quote lines"]
  seen -->|"no: decoded order"| price["validate and price (pure function)"]
  price -->|"priced or rejected order"| reserve
  reserve -->|"quote line"| out
  reserve -.->|"opt-in --trace only"| trace["synchronous trace writer"]
```

Not shown: startup loading of the seven data files, memoized route resolution (`core.routes/make-route-resolver`), rejection handling inside "validate and price", and interactive Clojure demo views. A duplicate with a changed payload is never repriced; the writer replays the stored first line.

## Options

### Concurrency per stage

Results below distinguish Java Development Kit (JDK) 21 and 25 and name the workload used for each comparison.

| Stage | Default | Evidence |
| --- | --- | --- |
| Load the data files | Sequential. The spike reported `1.4 ms` for all seven files. A parallel load was not tried | [Parallel pricing gain](../experiments/parallel-pricing-gain.md) |
| Normalize names | A stateless function. Pre-normalising the lookup data is a separate option if profiling shows a gain. Neither was timed | none |
| Shortest-path routes | Delivered code (`core.routes/make-route-resolver`, opened) uses a lazy `ConcurrentHashMap` cache populated on misses via Dijkstra. The earlier spike measured eager sequential all-pairs at load: `0.30 ms` and about `12 KB` on the real 16-depot graph, versus `324.6 ms` and about `71.7 MB` on a synthetic 1,000-depot graph (reported). Memory grows with the pair count | [Parallel pricing gain](../experiments/parallel-pricing-gain.md) |
| Price each order | Sequential. `4.765 s` on Java Development Kit (JDK) 25 (spike, [JVM version choice](../experiments/jvm-version-choice.md)) and `4.88 s` on JDK 21 (observed). Batched pricing on virtual threads reported `2.63 s` on 1,000,000 gzipped orders against `5.12 s` serial (single runs) | [Parallel pricing gain](../experiments/parallel-pricing-gain.md) |
| Dispatch and dedup | One ordered writer. A single writer needs no thread-safe stores. Several owners need an ordering rule, which [ADR 0007](0007-from-1m-to-20m-orders.md) describes. The store protocols exist so ADR 0007's durable stores can replace the in-memory maps; their cost was not timed separately | [Parallel pricing gain](../experiments/parallel-pricing-gain.md) |
| Optional `--trace` | Synchronous `BufferedWriter`. Trace off: median `5.11 s`. Trace on: `10.71 s` and `1.37 GB` on 1,000,000 orders (observed). A slow sink delays the loop. `tap>` dropped `975` of `2,000` rapid events | [Explain-a-quote cost](../experiments/explain-a-quote-cost.md) |

Virtual threads do not speed up CPU-bound work ([JDK Enhancement Proposal (JEP) 444](https://openjdk.org/jeps/444), reported). The batched speed-up came from spreading work over more cores. A fixed platform-thread pool was not tried. In the optional 100,000-order spike, a 2 ms sleep inside a Clojure `locking` block pinned all `2,737` batches (warmups included) on JDK 21, and none on JDK 25. JDK 25 still recorded `53` to `63` start-up pin events. Lock-free routes beat a contended lock on JDK 25 (`158.4 ms` vs `169.7 ms`, median of 5; [virtual threads with locking](../experiments/virtual-threads-with-locking.md)). We keep lock-free routes; for CPU flame graphs, JFR pinning checks, and why continuous off-CPU tracing is deferred, see [performance and observability practices](../performance-and-observability.md).

### State ownership is different from an atomic update

An `atom` can make one state replacement atomic. A transaction over `ref` values can coordinate several changes. Neither primitive decides which arriving order runs first. Michael Fogus and Chris Houser (*The Joy of Clojure*, Second Edition, Manning Publications, 2014, chapter “Mutation and concurrency”, reported, chapter not verified) classify Clojure's reference types along those axes: `ref` (synchronous, coordinated, retriable), `atom` (synchronous, uncoordinated, retriable), and `agent` (asynchronous, uncoordinated, non-retriable). Because `swap!` and `dosync` retry on contention, competing threads do not commit in arrival order, and non-idempotent side effects do not belong inside retriable updaters. Two concurrent callers can each make valid atomic changes and still reserve capacity in the wrong arrival order. One writer is therefore an ownership and scheduling choice, not an argument against using an atom inside that writer (reproduced against real code in [scale and ownership counterexamples](../experiments/scale-ownership-counterexamples.md) and demonstrated interactively in [01_one_million.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/01_one_million.clj)).

Ben Vandgrift and Alex Miller (*Clojure Applied: From Practice to Practitioner*, The Pragmatic Bookshelf, 2015, chapters “State, Identity, and Change”, “Use Your Cores”, and “Creating Components”, reported, chapter not verified) add two practical trade-offs. First, grouping interdependent state into a single map inside one `atom` often avoids multi-`ref` `dosync` overhead when update functions stay small. Our post-baseline `ext.capacity-hold` demo uses that single-atom pattern per hub. Second, building a cross-thread work queue from `PersistentQueue` in an `atom` or `ref` breaks down because `swap!` returns the remaining queue rather than the popped item and `ref` does not block when empty; when cross-thread queuing is genuinely needed, they point to Java `BlockingQueue` or bounded `core.async` channels.

An `agent` queues state changes sequentially and avoids lock starvation, which Fogus and Houser (chapter “Mutation and concurrency”, reported, chapter not verified) note works well for serializing asynchronous I/O such as log output. That is a real argument for an agent on fire-and-forget logging, but not for synchronous quoting: each request still needs its own quote in input order, a clear failure path, and bounded unfinished work. The default single-threaded loop avoids that coordination while clearing the 60-second budget. Multi-owner ordering and durable handoff remain separate obligations in [ADR 0007](0007-from-1m-to-20m-orders.md).

The route cache raises a smaller shared-state trade-off. Eager all-pairs precomputation (measured in the spike) leaves routes read-only before pricing starts, at the cost of startup work and memory for unused depot pairs. The delivered `core.routes/make-route-resolver` (opened) instead starts with an empty `ConcurrentHashMap` and runs Dijkstra on misses, caching unreachable pairs with a private miss sentinel via `putIfAbsent`. In the single-threaded baseline, each pair is computed once per resolver lifetime. If parallel pricing workers ever share that resolver, concurrent misses are thread-safe to publish but not single-flight (two threads can compute the same pair before `putIfAbsent` wins), unless the team switches back to eager precomputation.

Complete tracing and interactive inspection also serve different purposes. A synchronous trace writer makes a slow sink visible as backpressure in the quote loop. An interactive event tap can be useful when missing some events is acceptable. Ordered trace calls alone do not prove a complete trace survives a failed write or a process crash.

### Output flush policy

The prototype's reader and writer buffers each hold 65,536 characters, and it flushes once at the end of input (opened). We fed it one order at a time through a pipe and timed 1,000,000 orders ([flush policy experiment](../experiments/flush-policy-interactive-pipe.md), observed, OpenJDK 21).

| Policy | What a caller sees | 1,000,000 orders, median of 3 |
| --- | --- | --- |
| `flush-at-eof` (the prototype today) | No output until input closes. A caller that waits for each quote never sees one, because it cannot close the input while it waits | `8.02 s` |
| `flush-per-line` | Each completed quote was visible at the 3 s check, including the partial-next-line case | `9.83 s` (`+1.8 s`, 23%) |
| `flush-when-ready-false` (flush only when `BufferedReader.ready()` is false) | A whole-line caller saw its quote at the 3 s check. Quote 2 stayed hidden while only part of line 3 had arrived | `7.98 s` |

All three wrote identical bytes. A caller that sends whole lines never meets the hidden-quote case. We do not know how the judges' harness sends lines.

## Rules

1. Keep the loop single-threaded and single-writer. Route lookups use a per-run memoized `ConcurrentHashMap` cache (`core.routes/make-route-resolver`, opened): sequential calls compute each pair once, and concurrent misses publish safely via `putIfAbsent` without single-flight locking. If parallel pricing workers are ever enabled, either accept benign duplicate miss computation or switch `make-route-resolver` to eager all-pairs precomputation before spawning workers.
2. Flush after every quote line (`flush-per-line`). It is the only policy that passed every interactive case, and its cost is `1.8 s` against a `60 s` budget (confirmed for the judged `./run.sh` baseline).
3. Write the keys in the order of brief section 2.7: `order_id`, `status`, `lane`, `chargeable_g`, `base`, `surcharge`, `total`, `distance_km`, `pickup_date`, `promised_date`, `duplicate`, `reason`. In the earlier key-order epoch, the prototype matched the Python oracle as parsed JSON while differing in raw key order (reported; [independent oracle agrees](../experiments/independent-oracle-agrees.md)). In the delivered `last_minute/` baseline (OpenJDK 25.0.2), `bb bench:load --with-oracle` matched the independent Python oracle byte-for-byte across all 1,000,000 orders with SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4` (reported in README and cold-read audit).
4. Use `--trace <file|stderr>` when every event matters. Use `tap>` only for interactive inspection, where dropped events are acceptable.

## Consequences

- Only the writer changes the capacity and first-result maps. That avoids races on those maps and limits dispatch to one worker.
- Changing key order changes the raw bytes and the reference SHA-256. Before the reference changes, compare old and new output as parsed JSON, line by line. Then record the new checksum.
- If pricing becomes parallel, use bounded batches and restore input order before dispatch. Recheck output and timings.

## How to undo

Switching between sequential and batched pricing touches only the stream namespace. Pricing is pure; if parallel workers share `core.routes/make-route-resolver`, concurrent cache misses are safe to publish via `putIfAbsent` (or can be eliminated by precomputing all pairs at startup). Any flush change must keep interactive progress and the 60-second budget.

## Revisit when

- The organisers confirm that judges only pipe whole files. Then `flush-at-eof` would save `1.8 s`, which the budget does not need.
- A matched run on the judges' type of machine shows `flush-per-line` threatens the 60-second budget.
- Pricing, not input and output, becomes the bottleneck.

## Open questions

- Should `core.routes/make-route-resolver` stay a lazy `ConcurrentHashMap` cache, or switch to eager all-pairs precomputation so the route table is strictly read-only before the first order arrives?
- Do the judges feed an interactive pipe or whole files? The brief does not say.
- Do the judges compare raw text or parsed JSON? The brief does not say.
- After the judged `./run.sh` baseline clears every acceptance criterion, should the team add a thin HTTP or gRPC delivery wrapper as a post-baseline extension?

## Scratchpads

- [01_one_million.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/01_one_million.clj)
- [02a_capacity_hold.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02a_capacity_hold.clj)
