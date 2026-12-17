# 0007: From 1,000,000 orders on one machine to 20,000,000 on several

- Status: Proposed, 2026-12-07
- Drivers: `scale-question`, `arrival-order` ([drivers](../drivers.md))

## Decision

For 20,000,000 orders a day, we propose one active writer with a standby before any partitioning. The submitted command stays single-process. The multi-machine design below is not built and not benchmarked.

Daily volume alone does not require concurrent writers. Peak rate, retained state and recovery needs decide whether one writer is enough.

## Context

The brief asks how next year's 20,000,000-order sale day should run across several machines: which stages parallelize, which must keep arrival order, and where run state lives ([drivers](../drivers.md)). Faced with that number, it is tempting to reach straight for Kafka brokers and partitioned workers.

Checking the arithmetic first changes the picture, while keeping four distinct workload measures separate. Spread over 86,400 seconds, 20,000,000 orders average `231.5` orders/s (daily average) and roughly `4,630 MB` of input per day (inferred from the observed `231.5 MB` per 1,000,000 orders). A hypothetical burst of 10,000,000 orders in 10 minutes (`16,667` orders/s) sits well below both the historical `204,900` orders/s laptop spike (uncompressed file, single run, OpenJDK 21, `flush-at-eof`, observed; [parallel pricing gain](../experiments/parallel-pricing-gain.md)) and the delivered `last_minute/` CLI (`9.39 s` README baseline / `9.94 s` cold-read audit on OpenJDK 25.0.2 with `flush-per-line`, roughly `100,600` to `106,500` orders/s, reported). Neither daily averages nor batch file throughput establish burst-tail latency, retention, or a 20,000,000-in-60-seconds target; those production requirements remain open. Meanwhile, the real load fixture has only seven hubs (four motorbike and three truck, observed in its `capacity.json`), while the 37-hub figures below come from generated data; hub capacity state itself grows only with hub count and retained dates (exact size at long retention unverified).

What actually pushes a team off one machine is not daily throughput alone, but retained duplicate state and host failure. After 1,000,000 orders, the prototype held about `386` bytes per unique `order_id` (one run, observed; [duplicate store memory](../experiments/duplicate-store-memory-per-order-id.md)). If deduplication must span 30 peak days of 20,000,000 distinct IDs (`600,000,000` IDs), that extrapolates linearly to roughly `232 GB` before other JVM overhead (inferred). Because the brief scopes deduplication to a single run (section 2.8), the true production retention window remains an open question.

## Options

| Option | State ownership | Illustrative compute cost, one month | Wins when | Fails how |
| --- | --- | --- | --- | --- |
| `single-host-standby` | One active JVM process on one large host, with a standby (see Recovery) | Two `r7g.2xlarge` nodes (8 vCPU, 64 GiB each): `2 x $0.4284/h x 730 h` is about `$625`. The hourly rate is reported and undated. Storage, replication traffic and snapshots are not included, and instance capacity against the laptop was not compared | State fits in RAM and one writer keeps up | Retention outgrows RAM. A host loss needs the recovery design below |
| `actor-per-hub` | One Elixir process per hub on a cluster. A Clojure `agent` lives inside one JVM and gives no cluster | Not priced | Load spreads evenly over hubs | Per-hub ownership can concentrate work on one hub. The 1,000,000-order trace filled one hub to `86,997,647 g` of its `87,000,000 g` daily cap on one day ([explain-a-quote cost](../experiments/explain-a-quote-cost.md)). The in-process experiments saw skew, not mailbox saturation. Durability and routing need their own design |
| `partitioned-streams` | Durable intake log, dedup partitions by `order_id`, stateless pricing workers, hub allocators keyed by post-merger hub | Three `kafka.m7g.large` brokers on Amazon Managed Streaming for Apache Kafka at `$0.204/h` each, plus 2 to 4 worker nodes and cross-zone traffic: about `$700` to `$1,400` (reported; storage and traffic unclear) | Retained state outgrows RAM, several readers replay history, or sustained arrival exceeds one writer | Broker operations, skew, waiting for earlier orders, and handoff complexity (see Obligations) |

We do not use the cost column to rank the options. It shows the order of magnitude of compute only.

Skew limits partitioned speed-up. In all 10 spike scenarios, measured speed-up stayed at or below 1 divided by the busiest hub's share of orders. On the seven-hub load fixture, `truck:nam` had `33.9%` of dispatched orders, and eight threads sped up dispatch by `1.67x`. The inverse share (`2.95x`) is an equal-order-cost model, not a universal timing ceiling. In a synthetic 37-hub case with steep skew, one hub took `43.2%` of orders and `86.9%` of the checks for candidate dates, and eight threads gave `1.23x`. That exceeds the inverse probe share (`1.15x`), which also cannot serve as a strict timing bound. These runs used one process with a fixed thread pool. No broker was tested ([hub scale, skew, and burst](../experiments/hub-scale-skew-and-burst.md)).

The HTTP hold extension shows the same tension between hot hubs and replicas. One laptop process reached its latency knee at about `48,000` HTTP requests/s (observed). Independent in-memory replicas behind random routing acknowledged up to `1.63x` a hub's daily capacity, while routing each hub to one owner from a shared, validated table kept every hub within capacity. With nine hubs, that table put up to `76.8%` of hold traffic on one replica, a `1.30x` ceiling against the `2.95x` inverse share (inferred). The replica runs shared one machine with the load generator, so they do not measure scaling ([HTTP load and replicas](../experiments/http-load-and-replicas.md)).

## Replacement boundaries and migration work

Martin Fowler's [Sacrificial Architecture](https://martinfowler.com/bliki/SacrificialArchitecture.html) argues that an initial architecture can deliver value even when later requirements justify replacing it. Fowler also keeps internal quality and modularity central to graceful replacement. The article does not make a rewrite mandatory, and it warns that premature distribution adds complexity.

Our application is to keep pricing calculations separate from run-state ownership and storage. The store protocols identify what may change when retention or recovery needs change. They do not hide the difference between a local map and a durable distributed store. The latter adds acknowledgements, replay positions, rule versions and failure recovery, all of which the submitted CLI can avoid.

Per-hub ownership remains a plausible alternative when work spreads across hubs. It serializes each hub's reservations but does not own first-seen identity across changed duplicate payloads or restore global output order. An in-memory owner also needs a way to reconstruct state after restart. These are requirements of the proposed design, not measured mailbox failures.

The reason to begin with one active writer is therefore not that several machines are always wasteful. It is that the current evidence does not yet identify which resource needs partitioning. A replay consumer, retained first-result storage and hot-hub dispatch can require different remedies. The narrower alternatives below keep that distinction visible.

Inside a single JVM writer, memory discipline matters as much as raw speed. Michael Fogus and Chris Houser (*The Joy of Clojure*, Second Edition, Manning Publications, 2014, chapters “Being lazy and set in your ways” and “Performance”, reported, chapter not verified) warn that holding onto the head of a lazy sequence prevents garbage collection and triggers `OutOfMemoryError`, and note that even chunked lazy sequences allocate per step compared with eager loops. That is why `shell.stream` loops directly over `BufferedReader.readLine` and retains only the explicit `SeenOrders` and `HubCapacityBook` state (while `core.dispatch/quote-orders-pure` stays test-only because it retains every output). When tuning a single writer further, Ben Vandgrift and Alex Miller (*Clojure Applied: From Practice to Practitioner*, The Pragmatic Bookshelf, 2015, chapter “Collect and Organize Your Data”, reported, chapter not verified) show `transient` cutting bulk-import time on roughly 1,000,000 items within a confined scope (vectors, hash-maps, and hash-sets only). Fogus and Houser (chapter “Performance”, reported, chapter not verified) supply the counterargument: `transient` and `persistent!` carry setup and teardown cost that actually slowed small-vector loops (`846 ms` vs `486 ms` in their benchmark), and transients cannot cross threads. For long-lived writer state across 20,000,000 orders, mutable `HashMap` or disk-backed implementations behind `HubCapacityBook` and `SeenOrders` avoid transient scope limits cleanly.

## Recovery

One active writer is the baseline. Restart recovery can replay a local write-ahead log. After the active machine is lost, a local log cannot recover acknowledged orders: the log is on the lost machine.

A standby therefore needs three things: a log replicated to the standby, a rule that lets only one writer run during a takeover, and a stated amount of tolerated loss and downtime. None of the three is designed, built or tested. Following static-stability and Arm64/JDK 25 guidance in [performance and observability practices](../performance-and-observability.md), the standby should stay pre-provisioned rather than scaling during an outage, and GC/JIT choices should be measured on target hardware rather than copied from defaults.

## When to move to partitioned streams

A trigger starts a review. It does not decide the migration. For each trigger, compare a narrower remedy first.

| Trigger | Narrower remedy to compare first |
| --- | --- |
| Retained state approaches the RAM allowance | Disk-backed deduplication |
| Another reader needs replay from the first order | A separate read log |
| Sustained peak input misses the agreed latency target | A faster writer, or an index for the next day with room |

## Partitioned design (proposed, unbuilt)

Each dedup owner sees a subset of the orders. Something must restore global order before output. The ordered output stage does that.

**Two-stage partitioned stream (component level):**

```mermaid
flowchart LR
  intake["order intake: assigns a sequence number"] -->|"order and sequence"| log[("orders log")]
  log -->|"partition key: order_id"| dedup["dedup owners"]
  dedup -->|"first copy and sequence"| price["pricing workers"]
  price -->|"partition key: post-merger hub"| hub["hub allocators: buffer by sequence"]
  price -->|"rejection"| dedup
  hub -->|"final quote"| dedup
  dedup -->|"every result with its sequence, duplicates included"| out["ordered output stage"]
  out -->|"quote lines in intake order"| quotes[("quotes log")]
```

Not shown: checkpoint snapshots, rule-version broadcasts, dead-letter channels, and worker failure handling.

Splitting state across two keys leaves six obligations:

- Deduplication before routing (`misaligned-keys`): a duplicate with a changed payload can name another province, so the `order_id` dedup owner decides before hub allocation.
- Hub ownership (`merger-slip-partition`): partition hub allocators by the post-merger hub from `mapping.csv`, so a slipping pre-merger parcel stays on one partition.
- Hub ordering (`arrival-order-restore`): pricing workers finish out of order. A hub allocator takes a buffered order only when upstream confirms that no earlier sequence number can still reach that hub. Failed work must replay from durable intake with the same sequence and rule version. Bounded in-flight work must stop intake before reorder storage fills. These progress requirements are unbuilt and untested.
- Pending duplicates (`in-flight-duplicate`): the dedup owner marks an unseen `order_id` as pending, parks repeats until the final quote returns, and replays that quote without reserving capacity twice.
- Durable handoff (`idempotent-handoff`): an allocator stores the capacity update and the result together. A retry replays the stored result and never allocates again. The team must choose and test the store first; recovery is unverified. In-process counterexamples for ownership, takeover fencing, split-write double booking, and skew ceilings live in [scale and ownership counterexamples](../experiments/scale-ownership-counterexamples.md) and [01_one_million.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/01_one_million.clj).
- Global output ordering (`ordered-output`): the output stage emits one result per sequence number, duplicates included, after all earlier sequence numbers have results. A missing number holds up every later line. Recovery must replay that number or fail visibly; it must never skip the gap. Bounded intake supplies backpressure while the gap is unresolved.

For HTTP overload protection (opt-in `--max-in-flight` `Semaphore` shedding in `ext.http-ring` with default `nil`, deferred Jetty `QoSHandler`, client retry budgets with jitter, and why stateful hub ownership favours hub-partitioned cells over shuffle sharding), see [performance and observability practices](../performance-and-observability.md). Whether to enable `--max-in-flight` in production and what limit `N` to set remain Thomas's product decisions.

## Live quotes, replay and analytical archives

The live engine, a replay log and an analytical archive answer different questions. The writer decides the next reservation. A replay log preserves the accepted order of events and the results needed for recovery. An archive makes a long history easier to query. A fast aggregate over archived rows does not establish the arrival-order semantics needed to allocate capacity or reproduce a duplicate's first result.

DuckDB took about `0.43 s` for a one-million-order aggregate over compressed input and fuel prices (two runs, `437.9 ms` and `429.5 ms`, reported). That run did not check each order's first-seen line. Per-order audit and archived-data speed remain unverified ([DuckDB audit speed](../experiments/duckdb-asof-audit-speed.md)).

Iceberg and a distributed query engine such as Spark remain possible archive choices, not adopted components. A table format does not replace the writer's recovery log, and the volume of one sale day alone does not establish a need for a distributed analytical engine. Choose an archive format or query topology only when retention and actual query needs justify it. This separation is our reasoning, not a claim that the experiments benchmarked those products.

## Consequences

- One machine avoids broker operations while it clears the workload.
- The pure pricing functions and their tests carry over. Moving storage adds durable intake, replay, ordering and recovery code.

## How to undo

The `HubCapacityBook` and `SeenOrders` protocols in `last-minute.coding-challenge-4.core.dispatch-state` let a local log or partitioned backends replace the run-local `HashMap` implementations. That replaces the state implementations and the stream wiring, and it adds the obligations above.

## Revisit when

- Retained state approaches the RAM allowance, another reader needs replay, or sustained peak input misses the agreed latency target.
- The retention window for `order_id` deduplication, or the tolerated loss, changes.

## Open questions

- What is the retention window for `order_id` deduplication: one run, one day, one sale, or 30 days? It decides whether the first trigger fires.
- What are the peak arrival rate and the latency target for sale bursts? The brief gives daily volume only. The organisers or the product owner must state them.
- How much acknowledged-order loss and downtime may a host failure cost? The team must state it before the standby is designed.
