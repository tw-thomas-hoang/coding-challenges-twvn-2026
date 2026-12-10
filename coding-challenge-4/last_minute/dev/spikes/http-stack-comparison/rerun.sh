#!/usr/bin/env bash
# Reconstruct the historical engine without changing the current checkout.
set -euo pipefail
spike=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
if [ "${CC4_HTTP_STACK_PINNED:-0}" != 1 ]; then
  exec mise -C "$spike" exec java@openjdk-25.0.2 clojure@1.12.7.1681 -- \
    env CC4_HTTP_STACK_PINNED=1 bash "$spike/rerun.sh" "$@"
fi
repo=$(git -C "$spike" rev-parse --show-toplevel)
mode=${1:-contract}
[ $# -eq 0 ] || shift
work=$(mktemp -d "${TMPDIR:-/tmp}/http-stack-comparison.XXXXXX")
cleanup() {
  status=$?
  trap - EXIT
  if [ "${KEEP_WORKDIR:-0}" = 1 ]; then
    printf 'Retained archive: %s/coding-challenge-4/last_minute\n' "$work" >&2
  else
    rm -rf "$work"
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
git -C "$repo" archive 46cb165 \
  coding-challenge-4/data \
  coding-challenge-4/last_minute/src \
  coding-challenge-4/last_minute/mise.toml | tar -x -C "$work"
archived="$work/coding-challenge-4/last_minute"
cp -R "$spike/ext-http" "$spike/test-ext-http" "$archived/"
cp "$spike/deps.edn" "$spike/build_http.clj" "$archived/"
cd "$archived"
# Resolve tools before entering the archive; never change mise trust permissions.
version=$(java -version 2>&1 | awk -F '"' '/^(openjdk|java) version "/ {print $2}')
if [ "$version" != "25.0.2" ]; then
  echo "error: Java 25.0.2 required, found $version; install the mise.toml tools with mise install." >&2
  exit 2
fi
case "$mode" in
  contract)
    [ $# -gt 0 ] || set -- jdk jetty httpkit
    clojure -M:ext-http-ring:ext-http-jetty:ext-http-httpkit:ext-http-contract \
      -m last-minute.coding-challenge-4.http-contract "$@"
    ;;
  smoke)
    COLD_RUNS=0 BENCH_MODE=smoke bash test-ext-http/compare.sh "$@"
    ;;
  bench)
    bash test-ext-http/compare.sh "$@"
    ;;
  cold)
    BENCH_MODE=cold bash test-ext-http/compare.sh "$@"
    ;;
  jars)
    clojure -T:build build-http/uber :aliases '[]' :out '"target/sizes/jdk.jar"'
    clojure -T:build build-http/uber :aliases '[:ext-http-ring :ext-http-jetty]' :out '"target/sizes/jetty.jar"'
    clojure -T:build build-http/uber :aliases '[:ext-http-ring :ext-http-httpkit]' :out '"target/sizes/httpkit.jar"'
    ;;
  hold-scale)
    clojure -M test-ext-http/results/hold_scale.clj
    ;;
  exec)
    "$@"
    ;;
  *)
    echo "error: unknown mode $mode; use contract, smoke, bench, cold, jars, hold-scale or exec." >&2
    exit 2
    ;;
esac
