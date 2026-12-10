---
aliases: [split-linehaul-last-mile]
category: decision-driving
---

# Split linehaul needs a separate destination capacity board

The historical million-order simulation reports severe destination queues when truck arrivals reuse origin motorbike capacity. Both original Python scripts are now preserved in the [spike folder](../../dev/spikes/split-linehaul-last-mile/). A bounded wrapper prepares a new 1,000-line run against the same load fixture. The wrapper does not rerun the historical million-order experiment.

## Pre-registration

Registered after the historical run. The six fields reconstruct the question behind an existing result; they are not a claim of prospective registration. The new 1,000-line run was executed on 2026-12-10 after registration, and its output is linked below.

- Question: Should an inter-hub parcel that fits a motorbike split into truck linehaul and motorbike delivery, and can destination delivery reuse the origin pickup capacity board?
- Hypothesis: Inter-hub truck parcels form a substantial bike-eligible inbound load. Reusing origin motorbike caps creates destination queues. A dedicated board sized to the reported seven-day inbound rate removes most destination slip.
- Metric: Unique valid orders, A/B/C split counts and shares, destination inbound kilograms, and destination slip in days at mean, p50, p90, p99, and maximum. The primary script also reports origin pickup slip and weight statistics for at most the first 200,000 valid orders.
- Decision rule: Keep the judged pickup-only model unchanged. Recommend a separate destination board if the same-capacity shared or dedicated pools queue while the seven-day right-sized board reaches p99 slip of zero days with no more than one day's maximum slip. A 1,000-line smoke run cannot satisfy or reject that full-load rule.
- What would falsify it: At the historical workload, unchanged origin caps drain destination arrivals without material queues, or the fixed right-sized destination board still has p99 slip above zero days or maximum slip above one day. A heavy-parcel fixture would also invalidate the second script's unstated all-bike-fit assumption.
- Verdict: Historically reported support, not independently reproduced at full scale. The business analysis reports `606,878` splits, `54` days of worst destination slip with the shared board, and p99 `0` days with maximum `1` day on the right-sized board. The new 1,000-line run executes both recovered scripts cleanly and shows zero slip under every policy, as expected for a light prefix with full-load capacities. That run neither confirms nor rejects the full-load recommendation.

## Setup and source provenance

The [business analysis](../extensions/split-linehaul-last-mile.md), section 5, is the source of the historical results. The [saved historical summary](../../dev/spikes/split-linehaul-last-mile/historical-results.json) transcribes those figures and labels every outcome reported. The summary is not raw execution output.

Both complete originals were recovered from the original temporary directory. [`split_leg_experiment.py`](../../dev/spikes/split-linehaul-last-mile/original/split_leg_experiment.py) has `311` lines. [`split_leg_rule_c.py`](../../dev/spikes/split-linehaul-last-mile/original/split_leg_rule_c.py) has `144` lines. Their paths were already workspace-relative, so the originals needed no path replacement. The new [`rerun.py`](../../dev/spikes/split-linehaul-last-mile/rerun.py) supplies a temporary layout rather than editing the simulation.

Recovered-source SHA-256 digests were measured during recovery:

| Recovered file | SHA-256 |
| --- | --- |
| `split_leg_experiment.py` | `a8c9d503b3be74acaa521ce8d6c351bc3ea48b8224d4dcf28d2a99786ac91096` |
| `split_leg_rule_c.py` | `6c3cf4b48038a7f2ef1f6bc075d1cf133b35ec5b50c2a2d6c906218f8f07cfab` |

The same digests are saved in [`original/SHA256SUMS`](../../dev/spikes/split-linehaul-last-mile/original/SHA256SUMS). The digests identify the recovered bytes. No contemporaneous checksum proves which source or input bytes ran historically. Historical Python version and raw stdout were not recovered. A `split_leg*` filename search in the original temporary directory found only the two scripts. No full-million-order recovery rerun was attempted.

The new runner requires standard-library Python `3.14.7`, pinned in the root `mise.toml`, and a filesystem with symlink support. The new run uses `../load/orders-1m.jsonl.gz` and `../load/data/`, resolved from `last_minute/`. No pip dependency or application runtime participates.

## Command for the new scaled run

Run from `coding-challenge-4/last_minute/`. Choose a new output directory; the runner refuses to overwrite earlier evidence:

```bash
mise exec python@3.14.7 -- python dev/spikes/split-linehaul-last-mile/rerun.py \
  --orders ../load/orders-1m.jsonl.gz \
  --data ../load/data \
  --output "$(mktemp -d "${TMPDIR:-/tmp}/split-leg.XXXXXX")/run"
```

The wrapper reads exactly the first `1,000` decompressed lines before deduplication or rejection. The wrapper does not scan the remaining gzip input. Both original simulations then run in separate processes against the same prefix and unchanged load boards. The temporary layout is removed on exit.

Expected output, observed in the [saved 2026-12-10 run](../../dev/spikes/split-linehaul-last-mile/evidence/scaled-1000/manifest.json):

- Console starts with `NEW scaled run: first 1000 input lines; original full-load capacities unchanged`.
- Each original reports `exit=0`; the primary capture starts with `Total lines: 1000, Unique valid: ...`.
- `split_leg_experiment.stdout.txt` contains order counts, split counts, capacity comparisons, and A/B destination-slip summaries.
- `split_leg_rule_c.stdout.txt` contains C shared, C dedicated, and A right-sized destination-slip summaries.
- `manifest.json` records `status: complete`, both exit codes, source and data SHA-256 digests, the raw decompressed prefix digest, Python version, platform, and child wall time including startup. Both stderr captures are empty for a successful run.

The saved run printed `Total lines: 1000, Unique valid: 992, Dups: 0, Rejected: 8`; Rule A `634`, Rule B `236`, and Rule C `301` splits; and every slip summary at `mean=0.00, p50=0, p90=0, p99=0, max=0`. Both stderr files are empty, and the manifest records `status: complete`. The input prefix SHA-256 is `d983b211b72c3941ef8bd87892d3c8b4c53c2c6d86d39275b071cda52c1c77f1`. Expect identical counts and stdout digests on the same fixture; wall time varies.

Observed wall time was `0.16 s` for the whole command, with about `0.05 s` per child including Python startup (one run, Apple Silicon). Each child has a 30-second timeout.

## Historical outcomes, reported rather than rerun

The business analysis reports `1,000,000` input lines, `940,437` unique valid orders, `49,884` duplicates, and `9,679` rejected orders dated `2025-11-11`. Reported split counts are `606,878` for all truck inter-hub orders, `227,876` for alley-only, and `288,599` for alley-or-ban. The reported fixture has no orders over `20 kg` or outside the bike dimension bounds.

| Rule and destination pool | Splits | Mean slip | p50 | p90 | p99 | Worst maximum |
| --- | ---: | ---: | ---: | ---: | ---: | --- |
| All truck, shared origin pool | 606,878 | 10.61 d | 4 d | 32 d | 49 d | 54 d, Đà Nẵng |
| All truck, dedicated same cap | 606,878 | 9.41 d | 3 d | 30 d | 45 d | 49 d, Đà Nẵng |
| Alley or ban, shared origin pool | 288,599 | 2.48 d | 0 d | 9 d | 15 d | 18 d, Hà Nội |
| Alley or ban, dedicated same cap | 288,599 | 2.23 d | 0 d | 8 d | 13 d | 16 d, Hà Nội |
| Alley only, shared origin pool | 227,876 | 1.59 d | 0 d | 6 d | 12 d | 15 d, Đà Nẵng |
| Alley only, dedicated same cap | 227,876 | 1.36 d | 0 d | 5 d | 9 d | 12 d, Đà Nẵng |
| All truck, right-sized dedicated | 606,878 | 0.00 d | 0 d | 0 d | 0 d | 1 d |

The right-sized pool fixes daily destination caps at `44,000 kg` for Hà Nội, `71,000 kg` for Hồ Chí Minh, `64,000 kg` for Đà Nẵng, and `48,000 kg` for Đồng Nai. The right-sized case adds one transfer day before measuring destination slip. Other scenarios measure slip from arrival without a transfer day. A mean printed `0.00 d` is rounded to two decimals, not proof that every parcel has zero slip.

## What the numbers do not prove

The prefix run retains full-load capacities. A lightly loaded prefix can show zero slip under every policy, so no prefix result establishes the seven-day capacity recommendation. The fixed right-sized values came from the historical inbound totals; the small runner does not refit those values to its sample.

The primary weight quantiles cover only the first `200,000` valid orders. The reported `7,200 g` maximum must not silently become a proven full-population maximum. The loop does count over-20-kg and over-dimension cases across its input.

Both scripts select the last capacity board directly, use input-order allocation, and assume the challenge load schema. Duplicate IDs are consumed before validation. The primary script enforces `<= 20,000 g` chargeable weight and sorted dimensions `<= 40 × 50 × 50 cm` for a split. The second script does not reapply bike eligibility before its C and right-sized A allocations. The second script therefore supports this reported all-bike-fit fixture, not a general heavy-parcel simulation.

The load has ward-level addresses, not street coordinates. BLAKE2b flags synthesize alley and ban membership using the exact salts `alley` and `ban`, `digest_size=4`, big-endian decoding, and division by `2**32`. Alley thresholds remain `0.530`, `0.322`, and default `0.300`; the Hà Nội and Hồ Chí Minh ban threshold remains `0.356`. No pseudorandom generator or numeric random seed participates. The flags are deterministic scenario assumptions, not observed parcel destinations.

## Decision informed

The recommendation remains a post-submission business decision in the [split-linehaul business analysis](../extensions/split-linehaul-last-mile.md). The judged engine stays pickup-only. ADR 0006, One writer and ordered output, and ADR 0007, From 1M to 20M orders, provide architectural context only. This experiment does not add one-way Markdown links into those ADRs.

The [spike README](../../dev/spikes/split-linehaul-last-mile/README.md) documents exact input shapes, allocation semantics, source files, recovery gaps, and the portable runner's generated evidence.
