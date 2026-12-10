---
aliases: [osm-city-extraction]
category: reproduction
---

# The city map slices can be recreated byte for byte

The routing extension depends on two OpenStreetMap slices that are not committed. Their SHA-256 values are pinned in `bb.edn`, but until this record no repository file explained how to create them. The [spike folder](../../dev/spikes/osm-city-extraction/README.md) now recreates both and checks the hashes.

## Pre-registration

Registered after the original extraction and after one recreation run on 2026-12-10.

- Question: Can a corrector recreate `hanoi-center.osm.pbf` and `hcmc-center.osm.pbf` from the pinned Vietnam extract, with the bytes pinned in `bb.edn`?
- Hypothesis: The recovered Hà Nội script and the recalled Hồ Chí Minh command share one algorithm. Running that algorithm with a current pyosmium on the same input reproduces both pinned hashes.
- Metric: SHA-256 of each output, compared with `9611cf25…8b93` and `7966fa94…fdea`; node and way counts; wall time.
- Decision rule: Treat the recipe as reproducible only if both hashes match. On a mismatch, keep the pins and report the gap; do not repin to new bytes.
- What would falsify it: Any hash mismatch on the pinned input with the pinned tool versions.
- Verdict: Supported on 2026-12-10. Both outputs matched the pinned hashes on Apple Silicon with Python `3.14.7` and pyosmium `4.3.2`. The historical pyosmium version is unknown, so equality shows the recipe works today, not that it is the exact historical tool.

## Inputs and command

Input: `.map-cache/vietnam-261209.osm.pbf` from `https://download.geofabrik.de/asia/vietnam/vietnam-261209.osm.pbf`, SHA-256 `e950bfff45f3f4c2083d8b66be3e16b5fa3f6a2faa5c4d1c097bd8f9b9273ddf`. No random seed is involved. From `coding-challenge-4/last_minute/`:

```bash
mise exec -- bb ext:fetch-osm
out=$(mktemp -d "${TMPDIR:-/tmp}/cc4-slices.XXXXXX")/slices
bash dev/spikes/osm-city-extraction/rerun.sh "$out"
```

Expected output: `51,965` nodes and `14,922` ways for Hà Nội, `44,119` nodes and `12,730` ways for Hồ Chí Minh, then two `MATCH` lines and exit `0`. The run took `47.85 s` after uv had cached pyosmium. The download of the parent extract is extra and depends on the network.

## Provenance

The Hà Nội script was recovered unchanged. Its output in the research folder has the pinned hash. The Hồ Chí Minh command comes from the routing agent's recall of its own saved session, made read-only on 2026-12-10. The first research attempt for Hồ Chí Minh produced a 76-byte empty file, so it is not the source of the pin. Both city file headers name `libosmium/2.23.1`; neither carries a bounding box. The parent header names `osmium/1.16.0`.

Recovery attempts that found nothing: the repository and the routing journal hold no extraction command; the original agents `cc4-route2` and `cc4-route3` were no longer running; the shell history and omp transcripts before 18:00 contain no extraction; the `osmium` command-line tool is not installed.

## Decision informed

No ADR. The record supports the routing extension pages and the [reproduction guide](../reproduce.md). The routing owner may link it from the extension docs.
