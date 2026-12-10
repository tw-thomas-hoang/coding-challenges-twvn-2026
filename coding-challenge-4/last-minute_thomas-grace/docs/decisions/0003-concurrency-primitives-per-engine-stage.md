# 0003: Concurrency primitives per engine stage

- Status: proposed, 2026-12-01
- Proposed by: Thomas and Grace

## Context

The engine streams 1,000,000 orders under a 60-second budget, emits byte-identical quotes across runs, and stays easy to change during a 10-minute live rule change. Because Clojure ships many concurrency tools (`atom`, `ref` with `dosync`, `agent`, `volatile!`, `future`, `pmap`, `reducers/fold`, `core.async`, and Java 21 virtual threads), adding them by habit can hurt readability without helping speed.

Most stages of this engine transform immutable rule data with pure functions and need no concurrency primitive at all. Only daily hub capacity and seen order identifiers change across orders. Both depend strictly on arrival order, so running dispatch across several threads breaks correctness.

## Decision

We default to pure functions and one ordered writer for the stream. We add a concurrency primitive only when state rules or measured throughput justify the extra moving parts.

**Stream concurrency boundary (single-process engine, stage-level data flow):**

```mermaid
flowchart LR
    stdin["stdin reader (serial)"] -->|raw JSON line| price["parse and price (pure, optional parallel batch)"]
    price -->|ordered batch| dispatch["dispatch and dedup (single writer)"]
    dispatch -->|quote line| stdout["stdout and optional trace (serial)"]
```

Not shown: startup file loading, startup route precomputation, and interactive demo state.

### Stage-by-stage selection

| Engine stage | Code location | Candidates | Proposed default and rationale |
| --- | --- | --- | --- |
| Load 7 data files | `delivery.shell.data` | Sequential reads, or one `future` per file | Sequential reads. Startup loading took about 1.4 ms in total, so spawning threads adds coordination with nothing to win. |
| Normalise names | `delivery.core.normalize` | Pure function, or shared memo cache | Pure function. Stateless normalisation avoids shared mutable state across orders. |
| Shortest-path routing | `delivery.core.routes` | On-demand `HashMap` cache (current), eager sequential all-pairs, or parallel all-pairs | Eager sequential all-pairs at load time. On `load/data/roads.json` (16 depots, 22 roads, 120 pairs), precomputing takes 0.30 ms and about 12 KB, searches each depot pair once, and leaves a read-only table for streaming. |
| Price each order | `delivery.core.pricing` | Sequential, batched `core.async/pipeline`, or batched Java 21 virtual threads | Sequential by default (about 5.1 s for 1,000,000 orders, over 11x inside the 60 s budget). Batched parallel pricing ahead of dispatch cuts the 1,000,000-order run to about 2.6 s with identical stdout; see `submission-pricing-mode` in Open questions. |
| First-fit dispatch and deduplication | `delivery.core.dispatch`, `delivery.core.stores` | Single writer behind store protocols, `atom`, `ref`, or `agent` | Single writer behind `CapacityStore` and `DedupStore` (`MemoryCapacityStore`, `MemoryDedupStore`). Arrival order decides pickup days, merger hub slips, and duplicate first output. |
| Write trace lines | `delivery.shell.stream`, `delivery.core.trace` | Synchronous `BufferedWriter`, `agent`, or `core.async` channel | Synchronous `BufferedWriter` on the dispatch loop. Output stays ordered and cannot build an unbounded `agent` queue on a 1.37 GB full-run trace. |
| REPL and demo state | `dev/demo_notebook.clj` | One `atom` holding loaded rules, plus `tap>` | One `atom` so a developer can reload rules with `reset!` during the live change. Keep `tap>` on small slices only, because the runtime drops tapped values once the queue fills. |

### Why dispatch and deduplication stay single-writer

Take a hub with a 60 kg daily limit receiving three 25 kg parcels followed by one 10 kg parcel. The third 25 kg parcel slips to day 2, leaving 10 kg open on day 1, so the fourth parcel fits back into day 1. Running those four orders on two threads makes the pickup day depend on thread scheduling.

Arrival order also governs the first recorded quote for a duplicate `order_id`, plus pre-merger Binh Duong orders that slip past the merger date into the Ho Chi Minh hub. Any concurrent interleaving changes stdout bytes.

### Where software transactional memory (`ref` and `dosync`) fits

Single-process streaming needs no transaction coordinator because one loop owns both `MemoryCapacityStore` and `MemoryDedupStore`. Still, if the engine later runs as a multi-threaded Java Virtual Machine (JVM) server accepting concurrent quote requests, two threads could race across duplicate checks and hub capacity updates. Putting both stores in `ref`s updated inside one `dosync` ensures an order is never recorded as seen without reserving hub room, or the reverse, without manual lock ordering.

### Supporting measurements

All timings ran on an 18-core Apple Silicon laptop with OpenJDK version 21.0.2, Java Development Kit (JDK) 21, and Clojure version 1.12.7.

**Routing on the real graph versus synthetic graphs (medians of multiple runs):**

| Graph | Sequential | Fastest parallel variant | Table memory | Extra OS threads |
| --- | --- | --- | --- | --- |
| Real `load/data/roads.json` (16 depots, 22 roads, 120 pairs) | 0.30 ms | `r/fold` 0.24 ms (stays serial below 512 items); `pmap` 0.78 ms (2.6x slower) | ~12 KB | 0 |
| Synthetic (63 depots, 1,953 pairs) | 9.25 ms | `r/fold` 6.08 ms (1.5x faster) | ~244 KB | not measured |
| Synthetic (1,000 depots, 499,500 pairs) | 324.6 ms | `r/fold` chunk 16: 259.2 ms (1.25x faster) | ~71.7 MB | 8 (fixed pool) vs 0 (virtual threads) |

Parallel routing slows down the real 16-depot graph because task scheduling costs more than 120 shortest-path lookups. Even on the synthetic 1,000-depot graph, merging 499,500 entries on one thread took about 220 ms (70% of runtime), capping multi-core gain under Amdahl's law. Every variant still searched each unordered depot pair once.

**Pricing and full 1,000,000-order stream:**

| Workload | Sequential | Batched `core.async/pipeline` | Batched virtual threads |
| --- | --- | --- | --- |
| 100,000-order slice (median of 5) | 433.2 ms | 178.5 ms (2.4x faster) | 188.9 ms (2.3x faster) |
| Full 1,000,000-order file (single runs) | 5,120.5 ms | not run | 2,634.4 ms (1.95x faster) |

Every measured 1,000,000-order variant produced the exact same stdout SHA-256 (`9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012`). On-demand routing (5,130 ms) and eager all-pairs routing (5,120 ms) matched on the full run.

So the speedup on pricing does not come from virtual threads themselves. Pricing is CPU-bound, and OpenJDK proposal 444 states that virtual threads do not execute CPU work faster than platform threads. The 2.3x to 2.4x gain comes from spreading pricing across multiple cores, while virtual threads avoid adding extra operating-system threads. A fixed pool of platform threads for pricing was not benchmarked yet. On the full 1,000,000-order run, serial gzip line reading and single-writer dispatch take about 1.9 s, capping the parallel pricing gain at 1.95x.

## Consequences

- Core domain namespaces stay free of shared locks and thread pools, keeping edits safe during the 10-minute live rule change.
- Moving `delivery.core.routes` from its current unsynchronized `HashMap` on-demand cache to an immutable all-pairs map at load time removes a data race if pricing ever runs concurrently across threads.
- Single-run 1,000,000-order timings have no spread yet, and full-process resident memory does not isolate duplicate-store heap cost; heap profiling remains separate from this decision.

## Open questions

All three belong to Thomas and Grace.

- Pricing mode (`submission-pricing-mode`): do we ship sequential pricing (about 5.1 s on 1,000,000 orders, zero concurrency machinery) or parallel batched pricing ahead of the single ordered dispatch stage (about 2.6 s, byte-identical output, using Java 21 virtual threads or `core.async/pipeline`)?
- Routing load mode (`routing-load-mode`): do we switch `delivery.core.routes` from its current on-demand `HashMap` cache to eager sequential all-pairs at load time (0.30 ms, about 12 KB, read-only during streaming), or keep on-demand caching? Picking parallel pricing requires either eager read-only routes or replacing the unsynchronized `HashMap` with a thread-safe cache.
- Record scope (`adr-scope`): should this record cover only the single-process CLI engine, or also include the multi-threaded JVM server path (`ref` + `dosync`) and a partitioned stream for 20,000,000 orders per day?

## How to undo

Moving between sequential and parallel pricing touches only `delivery.shell.stream`, because `delivery.core.pricing` is already pure. Switching between on-demand and eager routing touches only `build-road-graph` and `shortest-route` in `delivery.core.routes`. Adopting `ref`-backed or external stores later requires new implementations of `CapacityStore` and `DedupStore` in `delivery.core.stores` without changing dispatch logic.
