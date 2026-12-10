---
aliases: [duckdb-asof-timing]
category: problem-exploration
---

# DuckDB scans 1,000,000 gzipped orders and joins fuel boards in 0.43 seconds

This spike explores tool boundaries between live quoting in Clojure and offline analytical audits in DuckDB. It is a test of the idea that a columnar SQL engine belongs in the audit layer rather than the stateful dispatch loop.

## Pre-registration

- Question: How fast does DuckDB scan 1,000,000 compressed JSON orders, mark duplicate `order_id` rows, and run an as-of (ASOF) join against `fuel-prices.json`?
- Hypothesis: DuckDB's vectorized engine scans the gzipped 1,000,000-order file and joins fuel boards in under 1 second, making it strong for offline audits while leaving stateful first-fit dispatch outside SQL.
- Metric: Wall clock across 2 runs on 100,000 uncompressed orders and 1,000,000 gzipped orders, plus duplicate-row count compared against the Clojure engine (`49,884`).
- Decision rule: Keep DuckDB strictly in the offline audit and archive-query layer if it scans 1,000,000 orders under 1 second and matches the duplicate count, while keeping online quoting in Clojure.
- What would falsify it: DuckDB taking longer than Clojure to scan and ASOF-join 1,000,000 orders, or miscounting duplicates.
- Verdict: Supported for offline audits (`437.9 ms` and `429.5 ms`, `49,884` duplicates matched), with per-order line-order verification still unrun.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported).
- Runtime and library: Python 3 with DuckDB `2.0.1` (reported).
- Inputs: `load/data/fuel-prices.json`, `load/data/mapping.csv`, uncompressed `orders-100k.jsonl`, and compressed `load/orders-1m.jsonl.gz` (2 runs per input; observed in spike `bench_asof.py`).
- Query steps: load fuel and mapping tables, scan newline-delimited JSON with `row_number() OVER ()`, mark repeats via `ROW_NUMBER() OVER (PARTITION BY order_id ORDER BY line_num)`, run `ASOF LEFT JOIN` on `created_date >= eff_date`, and return one summary row.

## Command

```bash
cd dev/spikes/duckdb-asof-audit-speed
python3 bench_asof.py
```

## Result

Two runs per input (reported):

| Input | Run 1 | Run 2 | Duplicates counted |
| --- | ---: | ---: | --- |
| 100,000-order slice, uncompressed | 43.0 ms | 34.2 ms | 4,869 |
| Full 1,000,000-order file, gzipped | 437.9 ms | 429.5 ms | 49,884 (matches Clojure engine) |

Two caveats restrict every claim drawn from these numbers:

- DuckDB's `0.43 s` scan is not comparable with Clojure's `4.88 s` to `5.85 s` full run. DuckDB returned one aggregate row and skipped name normalization, exact whole-number checks, shortest-path routing, first-fit dispatch, and writing `236 MB` of JSON quotes.
- Matching the duplicate count (`49,884`) does not prove the query picked the exact first line per `order_id`. Because `row_number() OVER ()` had no explicit ordering column, parallel scanning relied on insertion order. Promoting this script to an audit oracle requires pre-numbering input lines and diffing chosen board dates against [the explain-a-quote trace](explain-a-quote-cost.md). That per-order diff has not run yet.

## What limits the number

Multi-threaded gzip decompression, columnar JSON parsing, and hash partitioning for `ROW_NUMBER()` bound this `430 ms` scan. Full challenge 4 execution hits a different wall in SQL: arrival-ordered first-fit bin packing with post-merger hub slips maps poorly to relational set operations (inferred, not benchmarked in SQL).

## Decision informed

Informs [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md) (as-of lookup as an analytical alternative) and [ADR 0007](../decisions/0007-from-1m-to-20m-orders.md) (live quoting in Clojure versus offline audits in DuckDB). The measured aggregate does not validate a per-order historical audit or its output order.

## Reproduce

- Spike folder: [dev/spikes/duckdb-asof-audit-speed/](../../dev/spikes/duckdb-asof-audit-speed/) (`bench_asof.py`).
- Install `duckdb==2.0.1` and run `python3 bench_asof.py` from inside that spike folder against `coding-challenge-4/load/`.
