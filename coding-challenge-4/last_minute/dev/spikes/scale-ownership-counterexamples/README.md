# Scale and ownership counterexamples

Runnable counterexample probes paired with [the experiment record](../../../docs/experiments/scale-ownership-counterexamples.md).

## Question

Which invariants in the Coding Challenge 4 design come from immutable values, which come from a single ordered writer or per-hub `swap!`, and what breaks when you partition state or swap storage without changing the dispatch and takeover contracts?

## How to run

Supported entry point: run from `coding-challenge-4/last_minute/` (root-only). The probes depend on the parent project's `src/` and `:ext-http` alias, so the local `deps.edn` here is not a standalone working entry point.

Run all four probes from `coding-challenge-4/last_minute/`:

```sh
bash dev/spikes/scale-ownership-counterexamples/rerun.sh
```

Or run one probe namespace at a time from `coding-challenge-4/last_minute/`:

```sh
mise exec -- clojure -Sdeps '{:paths ["src" "dev/spikes/scale-ownership-counterexamples/src"]}' -M:ext-http -m scale-ownership.c1
```

## What each probe shows

- `scale-ownership.c1` (`src/scale_ownership/c1.clj`): concurrent calls on the baseline's mutable `HashMapCapacityBook` lose updates; publishing immutable `ext.capacity-hold` maps with `reset!` grants two 60 kg holds on a 60 kg hub; `ext.http-ring/make-handler` (`swap!`) prevents oversell, while holding an externally-first request A at a latch before the handler runs shows `swap!` does not supply external sequencing (the handler itself receives B first).
- `scale-ownership.c2` (`src/scale_ownership/c2.clj`): routing by hub before deduplicating double-books a changed-hub retry; partitioning by pre-merger province books 95,000 g onto Hồ Chí Minh's 80,000 g July 1 cap; two uncoordinated `http_ring` replicas grant 2x capacity while a validated ownership table returns `421 hub_not_owned`.
- `scale-ownership.c3` (`src/scale_ownership/c3.clj`): an injected `SeenOrders` write failure after `record-weight!` causes a retry to double-book capacity; two `http_ring` replicas with stale vs new tables both book 60 kg unless a monotonic fencing epoch rejects the stale owner.
- `scale-ownership.c4` (`src/scale_ownership/c4.clj`): streams 100,000 real gzipped orders from `../load/orders-1m.jsonl.gz` through `dispatch/dispatch-order!`, measuring prefix throughput, unique-dispatched hub skew (`truck:nam` ~33.7%), ideal dispatch-only equal-cost factor (~2.97x), and distinct-ID memory extrapolation from the reported 386 bytes/ID prototype measurement.

## Limits

Each probe runs in its own fresh JVM with in-process models (`rerun.sh` starts four sequential JVMs). None runs real Kafka or Postgres servers, network round-trips, real host crashes, or a full 20,000,000-order workload. `scale-ownership.c4` includes a second `pricing/evaluate-order` pass for unique-dispatched hub counting and excludes stdout flushing and full-retention collection pauses.
