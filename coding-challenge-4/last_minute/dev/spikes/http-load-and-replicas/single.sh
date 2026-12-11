#!/usr/bin/env bash
# Single-server step loads: for each read mix R, a fresh server JVM, a 15 s warmup on its
# own day, then 20 s steps of rising HTTP request rates, each step on a new day so every
# step starts with empty capacity. One JSON line per step goes to $OUT/results.jsonl.
# Usage (from last_minute/): INPUTS=<prepare.clj out-dir> OUT=<dir> bash dev/spikes/http-load-and-replicas/single.sh
set -euo pipefail
source dev/spikes/http-load-and-replicas/lib.sh
: "${INPUTS:?prepare.clj output directory}" "${OUT:?output directory}"
MIXES=${MIXES:-"1 10 100"}
STEPS=${STEPS:-"1000 4000 8000 16000 24000 32000 48000 64000"}
PORT=19301
BASE="http://127.0.0.1:$PORT"
mkdir -p "$OUT"
trap stop_servers EXIT
for r in $MIXES; do
  start_server "$PORT" "$OUT/server-r$r.log"
  wait_health "$BASE"
  DURATION=15s step '{"phase":"warmup"}' "$BASE" 200 "$r" 2025-10-01 "$OUT/warmup-r$r.json" /dev/null "$BASE"
  i=0
  for rps in $STEPS; do
    i=$((i + 1))
    orders=$(( rps / (r + 2) )); (( orders > 0 )) || orders=1
    day=$(date -j -v+"${i}"d -f %Y-%m-%d 2025-11-10 +%Y-%m-%d 2>/dev/null || date -d "2025-11-10 + $i day" +%Y-%m-%d)
    label=$(printf '{"phase":"single","gc":"%s","reads_per_hold":%d,"target_rps":%d,"orders":%d,"day":"%s"}' \
      "${GC_LABEL:-G1}" "$r" "$rps" "$orders" "$day")
    pid=$(port_pid "$PORT")
    step "$label" "$BASE" "$orders" "$r" "$day" "$OUT/r$r-$rps.json" "$OUT/results.jsonl" "$BASE"
  done
  stop_servers
done
