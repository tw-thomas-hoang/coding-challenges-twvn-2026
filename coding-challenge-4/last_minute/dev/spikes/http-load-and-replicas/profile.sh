#!/usr/bin/env bash
# Three single-server probes at one fixed offered load (RPS, default near the knee):
#   1. Little's law control: closed-model k6 at 1, 8 and 64 VUs.
#   2. Profiles, not timed for the report: JFR (pinning, GC, CPU) and async-profiler CPU.
#   3. GC choice: G1 against ZGC, 5 alternating fresh-JVM trials, same heap.
# Usage (from last_minute/): INPUTS=<dir> OUT=<dir> RPS=<n> R=<reads/hold> bash dev/spikes/http-load-and-replicas/profile.sh
set -euo pipefail
source dev/spikes/http-load-and-replicas/lib.sh
: "${INPUTS:?}" "${OUT:?}" "${RPS:?}"
R=${R:-10}
ASPROF=$(mise -C "$SPIKE" which asprof)
PORT=19301
BASE="http://127.0.0.1:$PORT"
orders=$(( RPS / (R + 2) ))
mkdir -p "$OUT"
trap stop_servers EXIT

# 1. Little's law control.
start_server "$PORT" "$OUT/server-little.log"
wait_health "$BASE"
DURATION=15s step '{"phase":"warmup"}' "$BASE" 200 "$R" 2025-10-01 "$OUT/warm-little.json" /dev/null "$BASE"
for vus in 1 8 64; do
  BASE=$BASE VUS=$vus SUMMARY="$OUT/closed-$vus.json" "$K6" run --quiet "$SPIKE/closed.js" > /dev/null 2>&1
  jq -c --arg v "$vus" '{vus: ($v|tonumber), rps: .metrics.http_reqs.values.rate,
      avg_ms: .metrics.http_req_duration.values.avg,
      little_L: (.metrics.http_reqs.values.rate * .metrics.http_req_duration.values.avg / 1000)}' \
    "$OUT/closed-$vus.json" >> "$OUT/little.jsonl"
done
stop_servers

# 2. Profiles at the fixed load (one run each, not used for latency numbers).
JVM_OPTS="-J-Xms2g -J-Xmx2g -J-XX:+UseG1GC -J-Djdk.tracePinnedThreads=short \
  -J-XX:StartFlightRecording=filename=$OUT/load.jfr,settings=profile,duration=40s" \
  start_server "$PORT" "$OUT/server-jfr.log"
wait_health "$BASE"
DURATION=15s step '{"phase":"warmup"}' "$BASE" 200 "$R" 2025-10-01 "$OUT/warm-jfr.json" /dev/null "$BASE"
pid=$(port_pid "$PORT")
"$ASPROF" -d 20 -e cpu -o collapsed -f "$OUT/cpu.collapsed" "$pid" > "$OUT/asprof.log" 2>&1 &
prof=$!
step "$(printf '{"phase":"profiled","reads_per_hold":%d,"target_rps":%d,"orders":%d}' "$R" "$RPS" "$orders")" \
  "$BASE" "$orders" "$R" 2025-11-20 "$OUT/profiled.json" "$OUT/results.jsonl" "$BASE"
wait "$prof" || true
sleep 6 # let the 40 s recording close
stop_servers
JFR=$(mise which jfr)
for ev in jdk.VirtualThreadPinned jdk.GarbageCollection jdk.JavaMonitorEnter; do
  printf '%s\t%s\n' "$ev" "$("$JFR" print --events "$ev" "$OUT/load.jfr" | grep -c "^$ev" || true)"
done > "$OUT/jfr-counts.tsv"
"$JFR" summary "$OUT/load.jfr" > "$OUT/jfr-summary.txt"
"$JFR" print --events jdk.GarbageCollection "$OUT/load.jfr" | grep -E 'sumOfPauses|longestPause' > "$OUT/jfr-gc.txt" || true

# 3. GC comparison: alternate G1 and ZGC, five fresh JVMs each.
for trial in 1 2 3 4 5; do
  for gc in G1 Z; do
    JVM_OPTS="-J-Xms2g -J-Xmx2g -J-XX:+Use${gc}GC" start_server "$PORT" "$OUT/server-gc-$gc-$trial.log"
    wait_health "$BASE"
    DURATION=15s step '{"phase":"warmup"}' "$BASE" 200 "$R" 2025-10-01 "$OUT/warm-$gc-$trial.json" /dev/null "$BASE"
    step "$(printf '{"phase":"gc","gc":"%s","trial":%d,"reads_per_hold":%d,"target_rps":%d,"orders":%d}' \
        "$gc" "$trial" "$R" "$RPS" "$orders")" \
      "$BASE" "$orders" "$R" 2025-11-2"$trial" "$OUT/gc-$gc-$trial.json" "$OUT/results.jsonl" "$BASE"
    stop_servers
  done
done
