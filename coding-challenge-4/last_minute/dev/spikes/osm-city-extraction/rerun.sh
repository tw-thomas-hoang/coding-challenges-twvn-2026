#!/usr/bin/env bash
# New wrapper. Writes slices to a NEW directory and compares them with the bb.edn pins.
# Usage from last_minute/: bash dev/spikes/osm-city-extraction/rerun.sh <new-output-dir> [input.pbf]
set -euo pipefail
spike=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
out=${1:?usage: rerun.sh <new-output-dir> [input.pbf]}
in=${2:-.map-cache/vietnam-261209.osm.pbf}
[ ! -e "$out" ] || { echo "error: $out exists; choose a new directory" >&2; exit 2; }
want_in=e950bfff45f3f4c2083d8b66be3e16b5fa3f6a2faa5c4d1c097bd8f9b9273ddf
got_in=$(shasum -a 256 "$in" | awk '{print $1}')
[ "$got_in" = "$want_in" ] || { echo "error: input SHA-256 $got_in, expected $want_in; run mise exec -- bb ext:fetch-osm" >&2; exit 2; }
mkdir -p "$out"
run() { mise exec -- uv run --no-project --python "$(mise which python)" --with osmium==4.3.2 python "$spike/slice_city.py" "$@"; }
run hanoi "$in" "$out/hanoi-center.osm.pbf"
run hcmc "$in" "$out/hcmc-center.osm.pbf"
status=0
for pair in hanoi-center:9611cf25f380f6040c5311f64f476f8a2e5a9a3ffa9b4e7953187f6b1bd58b93 hcmc-center:7966fa94a8b4ba43f2ccc479875223cf4f7c3c2bff984fb84325a76f1da2fdea; do
  name=${pair%%:*}; want=${pair#*:}
  got=$(shasum -a 256 "$out/$name.osm.pbf" | awk '{print $1}')
  if [ "$got" = "$want" ]; then echo "MATCH $name $got"; else echo "MISMATCH $name got $got expected $want"; status=1; fi
done
exit "$status"
