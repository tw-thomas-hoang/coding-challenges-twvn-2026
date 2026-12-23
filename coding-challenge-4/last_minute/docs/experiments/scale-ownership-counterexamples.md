---
aliases: [scale-ownership-counterexamples]
category: decision-driving
---

# Scale and ownership counterexamples: immutability, partition keys, storage seams, and 20M/day arithmetic

This experiment tests four recollections about how Coding Challenge 4 keeps correctness and scales to 20,000,000 orders per day. Claim 1 asks whether immutable data structures alone prevent concurrent corruption. Claim 2 asks whether partitioning can come before ownership and coordination. Claim 3 asks whether Kafka or Postgres keeps the design unchanged, and claim 4 asks whether 20,000,000 orders per day implies several active writers for throughput.

## Pre-registration

*Status: retrospective probe criteria.* All four claims came from Thomas's recollection before any probe ran. Per-probe predictions and acceptance checks were written by agents during the interrogation, not fixed before the runs.

- Question: Which invariants in Coding Challenge 4 come from immutable values, and which come from a single ordered writer or per-hub `swap!`? What breaks when you partition state or swap storage without changing dispatch and takeover contracts?
- Hypothesis: Immutability alone preserves single-value snapshots without preventing lost updates or preserving arrival order. Naive hub or pre-merger partitioning breaks duplicate replay and merged-hub caps. Separate capacity and first-seen writes double-book on crash, unfenced takeovers overbook, and daily volume alone does not exceed one JVM writer's prefix throughput.
- Metric: Lost updates (`> 0` on mutable `HashMap`, two `:held` answers on `reset!`), split-state duplicate flags, and `ds/used-weight` grams. For `swap!`, we test its external-sequencing limit: holding request A before the handler lets B arrive first without violating any HTTP receipt-order promise. We also record HTTP `201` vs `421` ownership responses, double-booked grams after an injected `SeenOrders` fault, unfenced vs fenced takeover grams, and 100,000-row prefix throughput plus unique-dispatched hub share.
- Decision rule: Any counterexample that breaks a claimed invariant under real `core.dispatch`, `ext.capacity-hold`, or `ext.http-ring` functions refutes the unqualified claim and reinforces the obligations documented in ADR 0006 and ADR 0007.
- What would falsify it: Immutable maps with `reset!` refusing a second 60 kg hold; hub-first or pre-merger partitioning matching single-writer replay and pickup dates; separate `record-weight!` and `remember-first!` surviving an injected fault without double booking; or single-JVM prefix throughput falling below the 231 orders/s daily average.
- Verdict: All four claims required qualification. Real-code probes broke claim 1 with lost updates under mutable `HashMap` and immutable `reset!` calls. The `swap!` probe showed its external-sequencing limit: the handler receives B first while A waits at a pre-handler latch, violating no HTTP receipt-order promise. Probes broke claim 2 with a double-booked changed-hub duplicate, 95,000 g on an 80,000 g merged hub, and 2x oversell on uncoordinated HTTP replicas. Probes broke claim 3 with a double-booked retry after an injected `SeenOrders` failure and 2x oversell on unfenced takeover, while claim 4 showed prefix throughput far above 231 orders/s.

## Setup

- Branch and revision: `demo/cc4-presenter-notes` at commit `84298fe` (plus working tree containing this spike).
- Machine and runtime: Apple Silicon laptop, OpenJDK `25.0.2`, Clojure `1.12.7`, `metosin/jsonista` `1.0.2` (`observed`).
- Workloads: committed judge data (`../data`), load fixture (`../load/data` and first 100,000 lines of `../load/orders-1m.jsonl.gz`), and `data/ext/capacity-hold-policy.json`. Each probe runs in its own fresh JVM (`rerun.sh` starts four sequential JVMs) using real `core.dispatch`, `core.dispatch-state`, `ext.capacity-hold`, and `ext.http-ring` functions, plus in-process fault and takeover models for claim 3.

## Command

```bash
cd coding-challenge-4/last_minute
bash dev/spikes/scale-ownership-counterexamples/rerun.sh
```

## Result

Observed outputs from `bash dev/spikes/scale-ownership-counterexamples/rerun.sh` at `84298fe`:

| Probe | Invariant observed (`observed`) | What it settles |
| --- | --- | --- |
| `scale-ownership.c1` (`C1-MUTABLE-HASHMAP`) | Lost updates or errors `> 0` across 20 concurrent 4-thread trials on `HashMapCapacityBook` | The judged baseline's hot state is mutable `HashMap`; single-writer execution supplies thread safety |
| `scale-ownership.c1` (`C1-IMMUTABLE-RESET`) | Two `:held` answers (`120,000 g` acknowledged on a `60,000 g` hub), `60,000 g` stored, old snapshot stays `0` holds | Immutable maps prevent torn reads, not lost updates when published without compare-and-swap |
| `scale-ownership.c1` (`C1-REAL-HANDLER-SWAP`, `C1-CONTROLLED-ORDER`) | Real `http/make-handler` returns one `[201 "held"]` and one `[409 "rejected-no-capacity"]`; holding an externally-first request A at a latch before the handler runs yields `[[409 "rejected-no-capacity"] [201 "held"]]` | `swap!` prevents lost updates on one hub atom, not external sequencing across callers (the handler itself receives B first; it does not violate an HTTP receipt-order promise) |
| `scale-ownership.c2` (`C2-HUB-DUP`) | Hub-keyed partition books both changed-hub duplicates (`[false false]`, `["quoted" "quoted"]`, `[15000 15000]` g); single writer replays (`[false true]`, `0` g on Hà Nội) | Deduplication by `order_id` must precede hub routing |
| `scale-ownership.c2` (`C2-MERGER-SPLIT`) | Pre-merger province partition books `95,000 g` onto Hồ Chí Minh `2025-07-01` (`80,000 g` cap); single writer slips `hcmc-1` to `2025-07-02` | Hub partitioning must key on post-merger canonical hubs |
| `scale-ownership.c2` (`C2-HTTP-OWNERSHIP`) | Uncoordinated replicas return `[[201 "held"] [201 "held"]]` (`2x` cap); validated assignment table returns `[[201 "held"] [421 "hub_not_owned"]]` | Single-owner routing is required before adding HTTP replicas |
| `scale-ownership.c3` (`C3-STORAGE-FAULT`) | Injected `SeenOrders` failure after `record-weight!` makes retry see `:duplicate false` and book `20,000 g` instead of `10,000 g` | Separate `HubCapacityBook` and `SeenOrders` calls cannot become durable storage without atomic commitment |
| `scale-ownership.c3` (`C3-UNFENCED-TAKEOVER`, `C3-FENCED-EPOCH-MODEL`) | Stale-table replica + new-table replica both grant and book (`120,000 g` acknowledged on `60,000 g` cap); monotonic fencing epoch advances to `3` on `40,000 g` commit and rejects an older epoch `2` write of `10,000 g` (`:rejected-stale-epoch`) even though `10,000 g` fits the remaining `20,000 g` cap | Takeover needs store-enforced monotonic fencing epochs, not only load-balancer table updates |
| `scale-ownership.c4` (`C4-PREFIX-AND-SKEW`) | `100,000` gzipped rows (`94,171` unique dispatched) ran at `97,209 orders/s` in `1.03 s`; busiest hub `[:vehicle/truck "nam"]` took `33.65%` (`2.97x` ideal dispatch-only equal-cost factor, `inferred`) | Daily average (`231 orders/s`, `inferred`) and 10M/10-min burst (`16,667 orders/s`, `inferred`) sit below single-JVM prefix throughput; `386 B/ID` (`reported` from prototype `8179b68`) extrapolates to `7.7 GB` for 1 day vs `231.6 GB` for 30 days (`inferred`) |

## What limits the number

Each probe runs in its own fresh JVM without real Kafka or Postgres servers, network round-trips, real host failures, or stdout flushing. The `C4` prefix rate includes a second `pricing/evaluate-order` pass for unique-dispatched hub counting and excludes full 20,000,000-order heap collection pauses and stdout flush overhead. The `386 B/ID` memory extrapolation (`reported` in [duplicate store memory](duplicate-store-memory-per-order-id.md)) excludes JVM overhead and heap headroom. The `2.97x` inverse-share figure is an ideal dispatch-only equal-cost estimate, not a universal horizontal scaling bound.

## Decision informed

Informs [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) on separating immutable snapshots, atomic `swap!`, and single-writer arrival order. It also informs [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) on ownership before replicas, post-merger hub keys, atomic capacity plus first-result handoff, takeover fencing, and skew versus throughput at 20,000,000 orders/day.

## Reproduce

- Spike folder: [dev/spikes/scale-ownership-counterexamples/](../../dev/spikes/scale-ownership-counterexamples/) (`README.md`, `rerun.sh`, `src/scale_ownership/c1.clj` through `c4.clj`).
- Run `bash dev/spikes/scale-ownership-counterexamples/rerun.sh` from `coding-challenge-4/last_minute/` (root-only entry point; probes require the parent project's `src/` and `:ext-http` dependencies, so running `clojure` directly inside the spike folder is not supported).
