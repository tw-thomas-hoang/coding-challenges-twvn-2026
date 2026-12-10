# Team `last-minute_thomas-grace` agent guide

Read the challenge brief at [`../README.md`](../README.md) and the decision records under [`docs/decisions/`](docs/decisions/) before editing code.

## Running and timing the engine

`run.sh` needs no Java, Clojure or Docker on the machine. It downloads a pinned toolchain into `.mise/` inside this folder and changes nothing outside it.

1. `./run.sh --setup-only` is a one-time step. It downloads a pinned Java, the Clojure tools and the libraries (about 200 MB) into `.mise/`, then builds the jar. Measured: 81.6 s on a clean Mac at about 3 MB/s; 0.16 s once done.
2. The brief's load run, from this folder: `gunzip -k ../load/orders-1m.jsonl.gz`, then `./run.sh ../load/data < ../load/orders-1m.jsonl`. After step 1 it took about 8 s.

A first call without step 1 performs the setup itself, so its time includes the downloads. `./scripts/load-bench.sh` runs step 1 and then times step 2.

## Namespace boundaries (hard rules)

- `src/delivery/core/*` holds pure domain logic only: normalization, effective-dated board lookups, shortest-path routing, pricing, dispatch rules, and trace verification. Never import `clojure.java.io`, never write to stdout, and never read the system clock (`LocalDate/now`, `Instant/now`, `System/currentTimeMillis`, `System/nanoTime`). The `.clj-kondo` hook enforces this on every check run.
- `src/delivery/shell/*` owns startup data loading (`metosin/malli` schemas on all 7 data files), streaming JSONL I/O (`metosin/jsonista` with `:bigdecimals true`), and CLI flag parsing.
- Never hardcode any fee, block size, province, region, capacity, road distance, merger date, or roads effective date. Every value comes from the data folder passed to `./run.sh`.

## Money, numbers, and stdout contract

- Keep every JSON input number exact with `:bigdecimals true` so `1500.0000000000000001` fails `BAD_WEIGHT` instead of rounding through IEEE-754 `Double`.
- Keep all money and weight math in exact `long` integers. Apply the three roundings only at their own steps: volumetric weight up to grams, fuel surcharge down to dong, total half-up to 1,000 VND.
- Stdout is strictly one JSON quote line per input order. Every bootstrap log, warning, or `--trace stderr` line goes to stderr.

## Verification workflow (TDD first)

Write or update a failing test under `test/delivery/` before changing `src/delivery/`. Then run the checks in order:

```bash
./scripts/check.sh            # clj-kondo purity + reflection guard + unit/property/demo tests + worked examples + determinism
./scripts/worked-examples.sh  # end-to-end examples/worked-examples.json through ./run.sh
./scripts/load-bench.sh       # 1,000,000 orders < 60 s
```

Keep `.mise/`, `.cpcache/`, and `target/` untracked (see `.gitignore`).
