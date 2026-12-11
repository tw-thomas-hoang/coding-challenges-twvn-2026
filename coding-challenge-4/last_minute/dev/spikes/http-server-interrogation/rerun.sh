#!/usr/bin/env bash
# Reconstructed replay wrapper. Historical probes and application code stay unchanged.
set -euo pipefail
spike=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
if [ "${CC4_INTERROGATION_PINNED:-0}" != 1 ]; then
  exec mise -C "$spike" exec java@openjdk-25.0.2 clojure@1.12.7.1681 -- \
    env CC4_INTERROGATION_PINNED=1 bash "$spike/rerun.sh" "$@"
fi
version=$(java -version 2>&1 | awk -F '"' '/^(openjdk|java) version "/ {print $2}')
if [ "$version" != 25.0.2 ]; then
  echo "error: Java 25.0.2 required, found $version" >&2
  exit 2
fi
repo=$(git -C "$spike" rev-parse --show-toplevel)
mode=${1:-expiry-seq}
[ $# -eq 0 ] || shift
work=$(mktemp -d "${TMPDIR:-/tmp}/http-interrogation.XXXXXX")
pid=
cleanup() {
  status=$?
  trap - EXIT
  if [ -n "$pid" ]; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
  fi
  if [ "${KEEP_WORKDIR:-0}" = 1 ]; then
    printf 'Retained archive: %s\n' "$work" >&2
  else
    rm -rf "$work"
  fi
  exit "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
git -C "$repo" archive 46cb165 coding-challenge-4/data \
  coding-challenge-4/last_minute/src coding-challenge-4/last_minute/deps.edn | tar -x -C "$work"
cd "$work/coding-challenge-4/last_minute"
export P=${HTTP_PORT:-${P:-18080}}
case "$mode" in
  inprocess)
    clojure -M "$spike/harness/lifecycle_reconstructed.clj" "$@" ../data
    exit "$?"
    ;;
  life)
    if [ "${1:-}" = wildcard-listener ]; then
      python3 "$spike/inputs/lifecycle_reconstructed.py" "$@"
      exit "$?"
    fi
    ;;
  client-eval)
    expression=${1:?client-eval requires a Clojure expression}
    shift
    clojure "$@" -J-Dac.port="$P" \
      -Sdeps "{:aliases {:h {:extra-paths [\"$spike/harness\"]}}}" \
      -M:h -i "$spike/harness/ac_harness.clj" -e "$expression"
    exit "$?"
    ;;
  expiry-seq|eval|inputs|input|serve) ;;
  *) echo "error: use expiry-seq, eval, client-eval, inputs, input, life, inprocess or serve" >&2; exit 2 ;;
esac
clojure -M -m last-minute.coding-challenge-4.ext.http-server serve "$P" ../data >"$work/server.log" 2>&1 &
pid=$!
deadline=$((SECONDS + 30))
until grep -q 'Capacity-hold HTTP server listening' "$work/server.log" && \
  curl --noproxy '*' --max-time 1 -fsS "http://127.0.0.1:$P/hub-state?vehicle=motorbike&hub=probe&day=2025-07-01&now_epoch_s=1751241600" >/dev/null 2>&1; do
  if ! kill -0 "$pid" 2>/dev/null || [ "$SECONDS" -ge "$deadline" ]; then
    cat "$work/server.log" >&2
    echo "error: historical server did not start; choose an unused HTTP_PORT" >&2
    exit 1
  fi
  sleep 0.05
done
case "$mode" in
  expiry-seq|eval)
    if [ "$mode" = expiry-seq ]; then
      expression='(ac-harness/-main "expiry-seq")'
    else
      expression=${1:?eval requires a Clojure expression}
      shift
    fi
    clojure "$@" -J-Dac.port="$P" \
      -Sdeps "{:aliases {:h {:extra-paths [\"$spike/harness\"]}}}" \
      -M:h -i "$spike/harness/ac_harness.clj" -e "$expression"
    ;;
  inputs) bash "$spike/inputs/repro.sh" "$@" ;;
  input) bash "$spike/inputs/reconstructed.sh" "$@" ;;
  life) python3 "$spike/inputs/lifecycle_reconstructed.py" "$@" ;;
  serve)
    printf 'Historical server ready on port %s; Ctrl-C stops it.\n' "$P"
    wait "$pid"
    ;;
esac
