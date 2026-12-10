---
aliases: [e06, python-oracle-1m]
category: decision-driving
---

# Independent Python oracle agrees across 900 synthetic orders and 1,000,000 load orders

## Pre-registration

- Question: Does an engine written independently from the brief agree with ours across 900 orders on 3 data folders, then 0 parsed-JSON diffs on 1,000,000 orders?
- Hypothesis: An independent pure-Python oracle built solely from `coding-challenge-4/README.md` without reading our Clojure code will agree on every quote and rejection. The Python oracle will run slower than Clojure yet still clear 60 seconds.
- Metric: The count of parsed-JSON differences on 900 randomized orders (`ds0`, `ds1`, `ds2`), the count of parsed-JSON differences on `load/orders-1m.jsonl`, and the wall clock on Python `3.14.7` and macOS Python `3.9.6`.
- Decision rule: Zero parsed-JSON differences across all 900 synthetic orders and all 1,000,000 load orders clears our rule interpretation. Any mismatch stops work until resolved against the brief.
- What would falsify it: Even one parsed-JSON mismatch on `ds0`, `ds1`, `ds2`, the worked examples, or the 1,000,000-order load file.
- Verdict: Supported. Both engines agreed with `0` diffs across `900` orders on 3 data folders (reported) and `0` parsed-JSON diffs across all `1,000,000` load orders (observed).

## Setup

- Machine: Apple Silicon laptop, 18 cores (observed).
- Runtimes and tools: OpenJDK `21.0.2`, Clojure `1.12.7.1681`, Python `3.14.7`, macOS `/usr/bin/python3` (`3.9.6`), standard library only (`json`, `csv`, `heapq`, `unicodedata`, `bisect`, `datetime`, `decimal`, `fractions`, `functools.lru_cache`). OpenAI Codex CLI `0.160.0` authored `oracle.py` from `coding-challenge-4/README.md` only, with zero access to Clojure source (reported).
- Synthetic inputs: 3 data folders (`ds0`, `ds1`, `ds2`), 300 generated orders each (`900` orders total), plus `examples/worked-examples.json`. Folder `ds1` shifted transition dates (`2025-08-01` and `2025-10-01`) and dropped Da Nang from `roads.json`; `ds2` shifted dates (`2025-07-15` and `2025-07-20`), dropped Ho Chi Minh, and used odd fees (`15111` and `22333`).
- Load inputs: `load/data` with `orders-100k.jsonl` and `load/orders-1m.jsonl` (`1,000,000` lines, `231.5 MB` uncompressed).

## Command

```bash
cd dev/spikes/independent-oracle-agrees
python3 e6_diff.py
/usr/bin/time -p python3 oracle-work/oracle.py ../../../../load/data < orders-1m.jsonl > oracle-1m.out
/usr/bin/time -p /usr/bin/python3 oracle-work/oracle.py ../../../../load/data < orders-1m.jsonl > oracle39-1m.out
```

## Result

Differential agreement (900 synthetic orders reported; 1,000,000-order line-by-line parsed-JSON check observed directly):

| Suite | Orders compared | Parsed-JSON diffs | Notes |
| --- | ---: | ---: | --- |
| Worked examples (`examples/worked-examples.json`) | All 19 blocks | 0 | Both engines passed every block (reported) |
| Synthetic `ds0`, `ds1`, `ds2` (mutated dates and odd fees) | 900 | 0 | Confirms zero hardcoded data values (reported) |
| Load file (`load/orders-1m.jsonl`) | 1,000,000 | 0 | Exact match across all 1,000,000 JSON objects (observed) |

Python oracle runtime (single runs per runtime and input size, observed in saved `/usr/bin/time -p` logs):

| Runtime and input | Wall clock (`real`) | CPU (`user` / `sys`) | Throughput | Output bytes |
| --- | ---: | ---: | ---: | ---: |
| Python `3.14.7`, 100,000 orders | `1.12 s` | `0.79 s` / `0.31 s` | ~89,300 orders/s | `23,642,370` |
| Python `3.14.7`, 1,000,000 orders | `12.09 s` | `8.89 s` / `3.17 s` | ~82,700 orders/s | `236,419,496` |
| macOS `/usr/bin/python3` (`3.9.6`), 1,000,000 orders | `16.09 s` | `12.57 s` / `3.42 s` | ~62,200 orders/s | `236,419,496` |

Both 1,000,000-order Python runs produced identical SHA-256 `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4` (observed). Raw byte counts matched Clojure (`236,419,496` bytes). Raw SHA-256 differed from Clojure's `9d1266d6...` solely because Python emitted keys in brief section 2.7 insertion order while Clojure hash maps emitted hash order (observed).

## What limits the number

Differential agreement catches divergences between two implementations, not shared ambiguities in the brief. Pairing the oracle with boundary tests and organiser questions closes that gap (see [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md)). On speed, CPython bytecode execution and `Decimal` parsing bound the loop, yet even macOS Python `3.9.6` clears the 60-second budget by `3.7` times with zero setup download.

## Decision informed

Informs [ADR 0001](../decisions/0001-language-runtime-and-delivery.md) (honest `python-oracle` baseline), [ADR 0003](../decisions/0003-dated-data-and-board-lookup.md) (no hardcoded data values), [ADR 0004](../decisions/0004-contracts-for-agent-edited-code.md) (independent differential check), and [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md) (matching the brief's exact JSON key order).

## Reproduce

- Spike folder: [dev/spikes/independent-oracle-agrees/](../../dev/spikes/independent-oracle-agrees/) (`e6_diff.py`, `oracle-work/oracle.py`, `oracle-work/codex-e6.log`, `e6-data/ds0..ds2`).
- Build the engine uberjar or point `e6_diff.py` at `./run.sh`, run `python3 e6_diff.py`, then stream `load/orders-1m.jsonl` through both engines and compare parsed JSON line by line.
