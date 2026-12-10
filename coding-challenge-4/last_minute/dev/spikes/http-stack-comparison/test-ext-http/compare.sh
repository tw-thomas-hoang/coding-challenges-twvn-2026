#!/usr/bin/env bash
# Run from the archived last_minute prepared by ../rerun.sh.
set -euo pipefail
version=$(java -version 2>&1 | awk -F '"' '/^(openjdk|java) version "/ {print $2}')
if [ "$version" != "25.0.2" ]; then
  echo "error: Java 25.0.2 required, found $version; run through rerun.sh with mise." >&2
  exit 2
fi
adapters=("$@")
[ $# -eq 0 ] && adapters=(jdk jetty httpkit)
ns=last-minute.coding-challenge-4.http-bench
mode=${BENCH_MODE:-suite}
port=${HTTP_PORT:-18181}
pid=
server_log=$(mktemp "${TMPDIR:-/tmp}/http-stack-server.XXXXXX")
stop_server() {
  if [ -n "$pid" ]; then
    kill "$pid" 2>/dev/null || true
    sleep 0.1
    kill -KILL "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
    pid=
  fi
}
cleanup() {
  stop_server
  rm -f "$server_log"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
now_ms() { perl -MTime::HiRes=time -e 'printf "%.0f\n", time*1000'; }
cp_for() {
  case "$1" in
    jdk) clojure -Spath -M:ext-http-contract ;;
    jetty) clojure -Spath -M:ext-http-ring:ext-http-jetty:ext-http-contract ;;
    httpkit) clojure -Spath -M:ext-http-ring:ext-http-httpkit:ext-http-contract ;;
    *) echo "error: unknown adapter $1; use jdk, jetty or httpkit." >&2; return 2 ;;
  esac
}
probe='/hub-state?vehicle=motorbike&hub=x&day=2025-07-01&now_epoch_s=1751241600'
start_server() {
  local deadline=$((SECONDS + 30))
  # SERVER_OPTS applies only to measured burst servers, not the cold launches.
  java ${server_opts:-} -cp "$cp" clojure.main -m "$ns" serve "$a" "$port" >"$server_log" 2>&1 &
  pid=$!
  until grep -q '^READY ' "$server_log" &&
    [ "$(curl --max-time 1 -s -o /dev/null -w '%{http_code}' "http://127.0.0.1:$port$probe" || true)" = 200 ]; do
    if ! kill -0 "$pid" 2>/dev/null || [ "$SECONDS" -ge "$deadline" ]; then
      echo "error: $a did not become ready on port $port within 30 seconds; choose an unused HTTP_PORT." >&2
      cat "$server_log" >&2
      return 1
    fi
    sleep 0.01
  done
}
case "$mode" in
  suite|smoke|cold) ;;
  *) echo "error: unknown BENCH_MODE $mode; use suite, smoke or cold." >&2; exit 2 ;;
esac
for a in "${adapters[@]}"; do
  cp=$(cp_for "$a")
  starts=
  server_opts=
  for ((i = 0; i < ${COLD_RUNS:-5}; i++)); do
    t0=$(now_ms)
    start_server
    starts="${starts:+$starts }$(( $(now_ms) - t0 ))"
    stop_server
  done
  if [ -n "$starts" ]; then
    echo "COLD $a ms: $starts"
  fi
  [ "$mode" = cold ] && continue
  # Deliberate shell word splitting matches the prototype's JVM-option interface.
  server_opts=${SERVER_OPTS:-}
  start_server
  if [ "$mode" = smoke ]; then
    for kind in preview holds; do
      java -cp "$(cp_for jdk)" clojure.main -m "$ns" burst "http://127.0.0.1:$port" "$kind" "${BURST_N:-500}" "${BURST_CONC:-16}" |
        sed "s/^/SMOKE $a $kind /"
    done
  else
    java -cp "$(cp_for jdk)" clojure.main -m "$ns" suite "http://127.0.0.1:$port" "${BURST_N:-5000}" "${BURST_CONC:-256}" |
      sed "s/^/BURST $a /"
  fi
  stop_server
done
