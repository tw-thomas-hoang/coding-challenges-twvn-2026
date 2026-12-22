#!/usr/bin/env bash
# Generator comparison: k6 with enough VUs, k6 starved of VUs, and Gatling's open model,
# each at RATE arrivals/s for DURATION_S seconds against GET /hub-state, with and without
# one 200 ms SIGSTOP pause of the server. Five rounds, arm order rotated every round.
# Run from last_minute/:  bash dev/spikes/http-load-and-replicas/generators/run.sh
set -euo pipefail
HERE=$(cd "$(dirname "$0")" && pwd)
SPIKE=$(dirname "$HERE")
ROOT=$(cd "$SPIKE/../../.." && pwd)
WORK=${BENCH_WORK:-$(mktemp -d "${TMPDIR:-/tmp}/http-generators.XXXXXX")}
PORT=${PORT:-19191}
source "$SPIKE/process.sh"
require_free_port "$PORT"
export RATE=${RATE:-100} DURATION_S=${DURATION_S:-2}
export TARGET="http://127.0.0.1:$PORT/hub-state?vehicle=motorbike&hub=H%E1%BB%93%20Ch%C3%AD%20Minh&day=2025-11-11"
mkdir -p "$WORK/raw" "$WORK/java-tmp"
K6=$(mise -C "$SPIKE" which k6)
MVN=$(mise -C "$SPIKE" which mvn)
JAVA=$(mise -C "$ROOT" which java)
"$MVN" -q -B -f "$HERE/pom.xml" "-Dmaven.repo.local=$WORK/m2" "-Dbench.work=$WORK" \
  compile dependency:build-classpath "-Dmdep.outputFile=$WORK/classpath.txt" > "$WORK/raw/prepare.log" 2>&1
CP="$WORK/build/classes:$(cat "$WORK/classpath.txt")"
{ "$K6" version; "$MVN" -v 2>/dev/null | head -1; "$JAVA" -version 2>&1 | head -1; } > "$WORK/raw/versions.txt"

(cd "$ROOT" && exec mise exec -- clojure -M:ext-http -m last-minute.coding-challenge-4.ext.http-ring \
  serve "$PORT" ../data --metrics) > "$WORK/raw/server.log" 2>&1 &
SERVER_PID=$!
pauser=
cleanup() {
  if [[ -n $pauser ]]; then stop_owned_tree "$pauser"; wait "$pauser" 2>/dev/null || true; fi
  stop_owned_tree "$SERVER_PID"
  wait "$SERVER_PID" 2>/dev/null || true
}
trap cleanup EXIT
JVM_PID=
for _ in $(seq 1 600); do
  kill -0 "$SERVER_PID" 2>/dev/null || { echo "server launch failed" >&2; exit 1; }
  if JVM_PID=$(owned_listener "$PORT" "$SERVER_PID") && curl -fs "http://127.0.0.1:$PORT/health" >/dev/null; then break; fi
  sleep 0.1
done
[[ -n $JVM_PID ]] || { echo "server never bound port $PORT" >&2; exit 1; }
curl -fs "http://127.0.0.1:$PORT/health" >/dev/null
[[ $(ps -o comm= -p "$JVM_PID") == *java ]] || { echo "port $PORT is not held by java" >&2; exit 1; }
# Warm the JIT outside every measured interval.
RATE=500 DURATION=4s MAX_VUS=100 SUMMARY="$WORK/raw/warmup.json" "$K6" run --quiet "$HERE/load.js" > /dev/null 2>&1

run_arm() { # arm stem
  case $1 in
    k6-ample)   MAX_VUS=100 DURATION="${DURATION_S}s" SUMMARY="$2-summary.json" "$K6" run --quiet "$HERE/load.js" ;;
    k6-starved) MAX_VUS=2   DURATION="${DURATION_S}s" SUMMARY="$2-summary.json" "$K6" run --quiet "$HERE/load.js" ;;
    # Gatling's own Maven plugin passes this --add-opens; the stats writer needs it on JDK 25.
    gatling)    "$JAVA" --add-opens java.base/java.lang=ALL-UNNAMED -Djava.io.tmpdir="$WORK/java-tmp" \
                  -cp "$CP" io.gatling.app.Gatling -s bench.Bakeoff -nr \
                  -rf "$2-results" ;;
  esac
}

arms=(k6-ample k6-starved gatling)
for run in 1 2 3 4 5; do
  shift_by=$(( (run - 1) % 3 ))
  order=("${arms[@]:$shift_by}" "${arms[@]:0:$shift_by}")
  for condition in baseline stall; do
    for arm in "${order[@]}"; do
      stem="$WORK/raw/$arm-$condition-$run"
      curl -fs -X DELETE "http://127.0.0.1:$PORT/metrics" > /dev/null
      : > "$stem.log"
      pauser=
      if [[ $condition == stall ]]; then
        ( for _ in $(seq 1 2000); do grep -q BENCH_INJECTION_START "$stem.log" && break; sleep 0.01; done
          sleep 0.5; signal_owned STOP "$JVM_PID" "$SERVER_PID"; sleep 0.2
          signal_owned CONT "$JVM_PID" "$SERVER_PID" ) &
        pauser=$!
      fi
      run_arm "$arm" "$stem" > "$stem.log" 2>&1
      if [[ -n $pauser ]]; then wait "$pauser"; pauser=; fi
      curl -fs "http://127.0.0.1:$PORT/metrics" > "$stem-metrics.json"
    done
  done
done
mise -C "$ROOT" exec -- bb "$HERE/summarize.clj" "$WORK/raw" | tee "$WORK/summary.tsv"
printf 'Raw evidence: %s\n' "$WORK"
