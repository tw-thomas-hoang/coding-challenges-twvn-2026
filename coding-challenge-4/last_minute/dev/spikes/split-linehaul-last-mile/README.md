# Reproduce the split-leg simulation on 1,000 input lines

The two recovered Python scripts support the [split-linehaul experiment](../../../docs/experiments/split-linehaul-last-mile.md). The portable runner executes those scripts unchanged on the first 1,000 lines of the same load fixture. A small run checks the simulation mechanics. A small run does not reproduce the historical million-order congestion result.

## Run from last_minute

Use Python `3.14.7`, pinned in the root `mise.toml`, and the Python standard library. No pip packages, Clojure, Java, routing service, or network access are needed after installing Python. The wrapper requires filesystem symlink support.

The inputs must exist at `../load/orders-1m.jsonl.gz` and `../load/data/`. The data directory supplies `fees.json`, `roads.json`, `capacity.json`, `regions.json`, `provinces.json`, and `mapping.csv`. Restore the challenge load fixtures if either input is missing. Do not substitute `last_minute/data/`.

```bash
mise exec python@3.14.7 -- python dev/spikes/split-linehaul-last-mile/rerun.py \
  --orders ../load/orders-1m.jsonl.gz \
  --data ../load/data \
  --output "$(mktemp -d "${TMPDIR:-/tmp}/split-leg.XXXXXX")/run"
```

The command was executed on 2026-12-10 into [`evidence/scaled-1000/`](evidence/scaled-1000/manifest.json). Use a new output directory for your own run. The console header is:

```text
NEW scaled run: first 1000 input lines; original full-load capacities unchanged
```

A successful command then prints `exit=0` for each recovered script. The saved run reports `Total lines: 1000, Unique valid: 992, Dups: 0, Rejected: 8`, Rule A `634`, Rule B `236`, Rule C `301`, and zero slip in every summary. The same fixture should reproduce identical counts and stdout digests; compare with the saved manifest.

The output directory contains two `*.stdout.txt` files, two scrubbed `*.stderr.txt` files, and `manifest.json`. Success requires `status: complete`, two zero exit codes, and empty stderr files. A failed command leaves `status: failed`; a partial capture is not successful evidence. Choose a new `--output` directory after correcting a failure. The runner refuses to replace an existing directory.

The saved run took `0.16 s` end to end, about `0.05 s` per child including Python startup (one run, Apple Silicon). Each child process has a 30-second safety timeout. No full-million-order command is supplied.

## What the runner changes

The runner selects 1,000 decompressed lines before deduplication and rejection. The runner stages a gzip prefix under the original workspace-relative path in a temporary directory, and symlinks the unchanged load data into that isolated layout. Each original runs in a separate Python process, so no simulation state is shared. The temporary layout is removed on exit.

No order weights, board capacities, destination capacities, salts, or business rules are adapted. In particular, the fixed right-sized destination caps remain `44,000`, `71,000`, `64,000`, and `48,000 kg/day` for Hà Nội, Hồ Chí Minh, Đà Nẵng, and Đồng Nai. Lower load with full-load capacities normally produces no congestion [INFERENCE]. That outcome cannot validate the historical overload claim.

```mermaid
flowchart LR
    prefix[First 1000 load lines] -->|stage gzip prefix| layout[Isolated historical path layout]
    boards[Unchanged load data] -->|read through symlink| layout
    layout -->|run separately| originals[Two original scripts]
    originals -->|capture new output| evidence[Stdout files and manifest]
```

Not shown: the judged application, which the runner never loads.

## Original source and historical evidence

- [`original/split_leg_experiment.py`](original/split_leg_experiment.py) preserves all `311` lines.
- [`original/split_leg_rule_c.py`](original/split_leg_rule_c.py) preserves all `144` lines.
- [`original/SHA256SUMS`](original/SHA256SUMS) records digests measured on the recovered source bytes.
- [`historical-results.json`](historical-results.json) transcribes reported outcomes from section 5 of the [business analysis](../../../docs/extensions/split-linehaul-last-mile.md). The JSON is not a recovered execution log.
- [`rerun.py`](rerun.py) is a new path-layout and prefix-selection wrapper. The wrapper is not historical source.

Both complete scripts were recovered from the original temporary directory. Their source paths were already workspace-relative, so no private path replacement was needed inside the originals. A `split_leg*` filename search in that directory found only the scripts. Historical raw stdout was not recovered. No historical interpreter version, historical input checksum, or contemporaneous source checksum is available. The recovered-source digests establish what is saved now, not which bytes ran historically.

The new manifest hashes each consumed data file, each recovered script, the wrapper, and the decompressed 1,000-line prefix. The manifest deliberately leaves the full-gzip checksum null because the bounded run does not scan the full load. Paths in the manifest are relative to `last_minute/`. The manifest is generated only when someone executes the command.

## Data-shape limits and deterministic flags

Both originals assume the load schema, integer positive weights and complete integer dimensions when any dimension exists. Volumetric grams are `ceil(length_cm * width_cm * height_cm / 5)`. Address resolution uses the load mapping, shortest paths use the old-province road graph, and lane selection uses post-merger provinces plus old-province regions. The last capacity board is selected directly rather than by effective date. Use the `2025-11-11` fixture, not an arbitrary order history or a public input validator.

Duplicate IDs are consumed before validation. Malformed JSON, missing required keys, and unknown capacity keys can abort a script. An oversized destination parcel can make the unbounded original allocator loop forever; the new child timeout bounds that failure without changing the originals. The primary script caps its saved weight sample at the first `200,000` valid orders.

The primary script checks bike fit at `<= 20,000 g` chargeable and sorted dimensions `<= 40 × 50 × 50 cm`. The second script does not repeat that bike-fit gate before Rule C or the right-sized Rule A allocation. The historical analysis reports no overweight or over-dimension parcels in this load. Do not apply the second script to a heavy-parcel dataset as though eligibility were enforced.

Alley and ban flags are synthetic, not geocoded observations. Both scripts use BLAKE2b with `digest_size=4` on UTF-8 `f"{salt}:{order_id}"`, interpret the digest as a big-endian integer, and divide by `2**32`. The exact salts are `alley` and `ban`. There is no pseudorandom generator seed. Alley thresholds are `0.530` for Hồ Chí Minh, `0.322` for Hà Nội, and `0.300` elsewhere. Ban probability is `0.356` only in Hà Nội and Hồ Chí Minh. No salt or probability was changed during recovery.

Allocation follows input order. The shared-pool simulation allocates local motorbike work when each line is encountered; the simulation does not reserve all outbound work ahead of all inbound work. Dedicated pools start empty. A/B/C destination slip excludes a transfer day; the right-sized Rule A case starts at arrival plus one day. Percentiles use sorted index `int(q*n)`, and means print two decimal places.
