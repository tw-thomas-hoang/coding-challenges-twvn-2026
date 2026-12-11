---
aliases: [duplicate-store-memory]
category: problem-exploration
---

# Live heap grows by about 386 bytes per unique order ID

This experiment measures how much live heap the prototype holds after it processes 1,000,000 orders, to size the duplicate store for the 20,000,000-order question.

## Pre-registration

*Status: recorded after execution.* The 400 to 600 byte estimate already appeared in ADR 0007. The criteria here were written after the run.

- Question: How many bytes of live heap does the prototype's first-seen store hold per unique `order_id` after 1,000,000 orders?
- Hypothesis: The earlier estimate of 400 to 600 bytes per entry holds. Dividing peak process memory by the ID count overstates retained heap because process memory includes JVM overhead and uncollected objects.
- Metric: Live heap after a forced full collection (`jcmd GC.run`, then `jcmd GC.heap_info`), at 1 order and at 1,000,000 orders. Difference divided by `950,116` unique IDs.
- Decision rule: Size the duplicate store with the measured bytes per ID. Keep the earlier 400 to 600 byte range only if the measurement falls inside it.
- What would falsify it: A measurement outside 400 to 600 bytes per ID.
- Verdict: Not supported as stated. The difference was `357,985 KB` for `950,116` unique IDs, about `386` bytes per ID, below the earlier range. The whole-process ratio does overstate it: `1.57 GB` over `950,116` IDs, scaled to 20,000,000 IDs, gives about 33 GB (arithmetic), and the measured figure gives about 7.7 GB. The earlier text said 24 GB to 32 GB; that arithmetic does not reproduce it.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported in the earlier experiments). The first prototype, kept in Git history at commit `8179b68`, OpenJDK `21.0.2`, default JVM options (observed).
- Input: `load/orders-1m.jsonl` (1,000,000 lines, `950,116` unique `order_id` values, counted with a short script). Standard output went to `/dev/null`.
- The prototype keeps each first reply in a `HashMap` and used hub weight in a second map (opened: `stores.clj`). The measurement includes both maps and any other heap growth. It does not isolate the duplicate store.

## Command

```bash
# stdin is a named pipe that stays open, so the process stays alive after the last order.
mkfifo in.fifo
java -jar target/delivery-engine.jar load/data < in.fifo > /dev/null &
exec 4> in.fifo
head -1 orders-1m.jsonl >&4;       sleep 3; jcmd <pid> GC.run; jcmd <pid> GC.heap_info
tail -n +2 orders-1m.jsonl >&4;    sleep 25; jcmd <pid> GC.run; jcmd <pid> GC.heap_info
exec 4>&-
```

## Result

Heap used after a forced full collection (single run, observed):

| Point | Heap used |
| --- | ---: |
| After 1 order | `12,213 KB` |
| After 1,000,000 orders (`950,116` unique IDs) | `370,198 KB` |
| Difference | `357,985 KB` (about `366.6 MB`) |

The difference of `366,576,640` bytes over `950,116` IDs is about `386` bytes per unique ID. At that rate (linear extrapolation, inferred), 20,000,000 IDs need about `7.7 GB`, and 600,000,000 IDs need about `232 GB`, before process overhead and heap headroom.

## What limits the number

- The result comes from one run on the prototype's own store. A durable or off-heap store will differ.
- The difference includes everything the run added to the heap, not only the first-seen map. Route caches and hub entries are small, but this run does not separate them (inferred).
- The stored reply depends on the prototype's reply format. A different stored format changes the figure.
- The collector ran a full collection after the `jcmd GC.run` request. Required heap headroom above live data is not counted.

## Decision informed

Informs [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) (duplicate-store sizing).

## Reproduce

- No folder under `dev/spikes/` holds this script yet. The Command section lists it in full.
- Build the prototype with `./run.sh --setup-only`, then run the commands above with `load/orders-1m.jsonl` unpacked.
