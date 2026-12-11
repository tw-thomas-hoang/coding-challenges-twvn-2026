---
aliases: [flush-policy-interactive-pipe]
category: decision-driving
---

# Per-line flushing keeps an interactive pipe moving

This experiment feeds the prototype one order at a time through a pipe and records when the first quote line appears. It compares three flush policies on that behaviour and on the cost for 1,000,000 orders.

## Pre-registration

*Status: recorded after execution.* The question came from ADR 0006's flush risk. The criteria below describe the comparison retrospectively.

- Question: When a caller writes one order line and waits for its quote, which flush policy shows each quote before the next blocking read, and what does that policy cost on 1,000,000 orders?
- Hypothesis: A caller sees nothing before stdin closes with `flush-at-eof`. A caller receives each quote with `flush-per-line`. With `flush-when-ready-false`, a complete next line is not guaranteed by `BufferedReader.ready()`. A partial next line can hide the preceding quote.
- Metric: Stdout lines visible 3 s after each write (case A: one whole line; case B: one whole line plus the first 40 characters of the next line in one write). Wall clock of 1,000,000 orders, median of 3 interleaved runs after 1 warmup. SHA-256 of stdout.
- Decision rule: Prefer the cheapest policy that passes case A and case B and finishes 1,000,000 orders in under 60 s with unchanged output bytes.
- What would falsify it: `flush-at-eof` showing a quote before stdin closes, `flush-when-ready-false` showing the quote in case B, or a policy changing the output bytes.
- Verdict: The recommendation is `flush-per-line`. A caller received no bytes after three complete orders with `flush-at-eof`; 715 bytes appeared after input closed. The readiness-based variant hid quote 2 until input line 3 was complete. Per-line flushing passed both cases and added about 1.8 s (23%) on 1,000,000 orders. The final output file from each variant had the same checksum.

## Setup

- Machine: Apple Silicon laptop, 18 cores (reported in the earlier experiments). The first prototype, kept in Git history at commit `8179b68`, OpenJDK `21.0.2` (observed from `java -version`). Both reader and writer use 65,536-character buffers (opened: `cli.clj`). The fast stream loop flushes at end of input (opened: `stream.clj`).
- Builds: the baseline is unchanged. The per-line variant adds `(.flush wtr)` after each quote in `process-stream-fast!`. The readiness-based variant adds `(when-not (.ready rdr) (.flush wtr))` there instead. The traced loop was unchanged.
- Interactive input: the first 3 lines of `load/orders-1m.jsonl.gz`, sent through a named pipe.
- Timing input: `load/orders-1m.jsonl` (1,000,000 lines) as stdin from a file, stdout piped to `cat`.
- Not tested: the judges' harness, a slow stdout reader, tracing, or Java Development Kit (JDK) 25.

## Command

```bash
# Interactive cases. The feeder opens a named pipe as the engine's stdin.
line1=$(sed -n '1p' orders-1m.jsonl)
line2=$(sed -n '2p' orders-1m.jsonl)
line3=$(sed -n '3p' orders-1m.jsonl)
mkfifo in.fifo
java -jar target/delivery-engine.jar load/data < in.fifo > out.txt &
engine_pid=$!
exec 3> in.fifo
printf '%s\n' "$line1" >&3; sleep 3; wc -l < out.txt                 # case A
printf '%s\n%s' "$line2" "${line3:0:40}" >&3; sleep 3; wc -l < out.txt  # case B
printf '%s\n' "${line3:40}" >&3; sleep 1; wc -l < out.txt
exec 3>&-                                                            # close stdin
wait "$engine_pid"

# Timing, run in the order base, per-line, ready, three rounds after one warmup.
java -jar <variant>.jar load/data < orders-1m.jsonl | cat > out-<variant>.txt
```

## Result

Stdout lines visible after each write (observed):

| Policy | Case A: one whole line | Case B: line 2 plus half of line 3 | Case B: rest of line 3 sent |
| --- | ---: | ---: | ---: |
| `flush-at-eof` (three whole lines, one at a time) | 0 bytes after each of 3 orders | not run | 715 bytes, 3 lines, only after stdin closed |
| `flush-per-line` | 1 line | 2 lines | 3 lines |
| `flush-when-ready-false` | 1 line | 1 line (quote 2 hidden) | 3 lines |

Wall clock for 1,000,000 orders, three interleaved rounds (observed):

| Policy | Runs (s) | Median |
| --- | --- | ---: |
| `flush-at-eof` | 7.80, 8.02, 8.26 | 8.02 s |
| `flush-per-line` | 9.83, 9.81, 10.44 | 9.83 s |
| `flush-when-ready-false` | 7.94, 7.98, 8.03 | 7.98 s |

The final output file from each variant had SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` (observed). Earlier rounds' files were overwritten and were not hashed.

## What limits the number

Flushing after every quote likely adds system calls (inferred; no profile was taken). The readiness-based variant can batch writes when input is already buffered. A fast file read therefore costs about the same as end-of-input flushing.

The case B stall needs a sender that pauses in the middle of a line. A sender that writes whole lines, as in case A, never triggers it. The experiment does not show how likely a mid-line pause is for the judges' harness.

## Decision informed

Informs [ADR 0006](../decisions/0006-one-writer-and-ordered-output.md), which proposes flushing after each quote, and [ADR 0001](../decisions/0001-language-runtime-and-delivery.md), which cites the delivered prototype's 1,000,000-order time.

## Reproduce

- No folder under `dev/spikes/` holds the pipe scripts. The command block gives the interactive probe and timing invocation. Each variant changes one line in the fast loop of `src/delivery/shell/stream.clj` in a temporary prototype copy.
- Build each variant with `./run.sh --setup-only` in a copy of the prototype, then run the commands above.
