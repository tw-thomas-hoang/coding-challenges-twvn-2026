# Recreate the Hà Nội and Hồ Chí Minh City map slices

The routing tests and demo read two small OpenStreetMap (OSM) extracts from `.map-cache/`. This folder recreates both from the pinned Vietnam extract and checks them byte for byte against the SHA-256 values pinned in `bb.edn`. The [experiment record](../../../docs/experiments/osm-city-extraction.md) explains the provenance.

## Commands, from `coding-challenge-4/last_minute/`

```bash
mise install
mise exec -- bb ext:fetch-osm
out=$(mktemp -d "${TMPDIR:-/tmp}/cc4-slices.XXXXXX")/slices
bash dev/spikes/osm-city-extraction/rerun.sh "$out"
cp "$out/hanoi-center.osm.pbf" "$out/hcmc-center.osm.pbf" .map-cache/
mise exec -- bb ext:fetch-osm
```

`ext:fetch-osm` downloads `vietnam-261209.osm.pbf` (about 320 MB) from Geofabrik and checks SHA-256 `e950bfff…3ddf`. Geofabrik may later remove that dated file. If it is unavailable, obtain the same bytes elsewhere and pass `--source <file>`; any other extract fails the check.

`rerun.sh` refuses an existing output directory and refuses an input with the wrong SHA-256. It runs [`slice_city.py`](slice_city.py) under the mise-pinned Python `3.14.7` with pyosmium `osmium==4.3.2`, installed by uv on first use (network). It then prints `MATCH` or `MISMATCH` for each city and exits non-zero on any mismatch. Copy the files into `.map-cache/` only after two `MATCH` lines. The second `ext:fetch-osm` prints `SHA-256 verified` for all three files.

Expected output on 2026-12-10, one run on Apple Silicon:

```text
Sliced hanoi -> hanoi-center.osm.pbf: 51,965 nodes, 14,922 ways, 0.79 MB in 22.2s
Sliced hcmc -> hcmc-center.osm.pbf: 44,119 nodes, 12,730 ways, 0.71 MB in 22.1s
MATCH hanoi-center 9611cf25f380f6040c5311f64f476f8a2e5a9a3ffa9b4e7953187f6b1bd58b93
MATCH hcmc-center 7966fa94a8b4ba43f2ccc479875223cf4f7c3c2bff984fb84325a76f1da2fdea
```

The extraction took `47.85 s` wall time in total. The full log is [osm-city-slices.log](../../journals/reproduction-verification/osm-city-slices.log).

## What each file is

| File | Origin |
| --- | --- |
| [`original/slice_hanoi.py`](original/slice_hanoi.py) | Recovered unchanged from the research agent's temporary folder. It still names that folder; the code is evidence, not the entry point. |
| [`evidence/route3-session-recall.txt`](evidence/route3-session-recall.txt) | The later routing agent's recall of its own session, which quotes the Hồ Chí Minh command, box, and output hashes. It is a recall turn, not an original log file. Local path prefixes are redacted. |
| [`slice_city.py`](slice_city.py) | New. The same algorithm as both recovered commands, with the city box and paths as parameters. |
| [`rerun.sh`](rerun.sh) | New. Input check, pinned pyosmium, fresh output, and hash comparison. |

The algorithm keeps every `highway` way with at least one node inside the box, all nodes of those ways, and every `type=restriction` relation that references a kept way. Boxes as `min_lat, min_lon, max_lat, max_lon`: Hà Nội `21.000, 105.815, 21.045, 105.865`; Hồ Chí Minh `10.755, 106.670, 10.805, 106.715`.

## Limits

Byte equality proves that this recipe produces the pinned files today. It does not prove which pyosmium version ran historically; the agents never recorded it. Version `4.3.2` is the one cached on the author's machine, and the resulting files match. A different pyosmium or libosmium release may write different bytes from the same data. The research extract was named `vietnam-latest.osm.pbf` but has the same SHA-256 as `vietnam-261209.osm.pbf`.
