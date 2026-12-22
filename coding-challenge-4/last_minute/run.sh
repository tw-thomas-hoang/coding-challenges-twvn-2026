#!/usr/bin/env bash
set -euo pipefail

CALLER_PWD="$(pwd)"
TEAM_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
JAR_FILE="$TEAM_DIR/target/last-minute-engine.jar"

usage() {
  cat >&2 <<'EOF'
Usage: ./run.sh [data-dir] [--trace <stderr|path>] < orders.jsonl
       ./run.sh --setup-only

Arguments:
  data-dir               Folder with the 7 challenge data files (default: ./data)

Options:
  --trace <stderr|path>  Opt-in explain-a-quote JSONL trace; stdout stays byte-identical
  --setup-only           Install pinned mise tools and build uberjar, then exit
  -h, --help             Print this usage message to stderr and exit
EOF
}

resolve_path() {
  local p="$1"
  if [[ "$p" = /* ]]; then
    printf '%s' "$p"
  else
    printf '%s/%s' "$CALLER_PWD" "$p"
  fi
}

SETUP_ONLY=0
DATA_DIR=""
TRACE_TARGET=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    -h|--help)
      usage
      exit 0
      ;;
    --setup-only)
      SETUP_ONLY=1
      shift
      ;;
    --trace)
      if [[ $# -lt 2 || -z "$2" ]]; then
        echo "ERROR: --trace requires 'stderr' or a file path." >&2
        exit 2
      fi
      TRACE_TARGET="$2"
      shift 2
      ;;
    --trace=*)
      TRACE_TARGET="${1#--trace=}"
      if [[ -z "$TRACE_TARGET" ]]; then
        echo "ERROR: --trace= requires 'stderr' or a file path." >&2
        exit 2
      fi
      shift
      ;;
    -*)
      echo "ERROR: unknown option '$1'." >&2
      usage
      exit 2
      ;;
    *)
      DATA_DIR="$1"
      shift
      ;;
  esac
done

jar_needs_rebuild() {
  [[ ! -f "$JAR_FILE" ]] && return 0
  [[ "$TEAM_DIR/deps.edn" -nt "$JAR_FILE" ]] && return 0
  [[ "$TEAM_DIR/build.clj" -nt "$JAR_FILE" ]] && return 0
  local newer
  newer="$(find "$TEAM_DIR/src" -type f -newer "$JAR_FILE" -print -quit 2>/dev/null || true)"
  [[ -n "$newer" ]] && return 0
  return 1
}

if ! command -v mise >/dev/null 2>&1; then
  echo "ERROR: mise is required to bootstrap pinned OpenJDK 25.0.2 and Clojure." >&2
  exit 2
fi

if [[ "$SETUP_ONLY" -eq 1 ]]; then
  (cd "$TEAM_DIR" && mise install < /dev/null >&2)
fi

if jar_needs_rebuild; then
  echo "[run.sh] Building $JAR_FILE (logs on stderr)..." >&2
  (cd "$TEAM_DIR" && mise exec -- clojure -T:build uber :if-stale true < /dev/null >&2)
fi

JAVA_BIN="$(cd "$TEAM_DIR" && mise which java < /dev/null)"

if [[ "$SETUP_ONLY" -eq 1 ]]; then
  echo "[run.sh] Setup complete: $JAVA_BIN and $JAR_FILE are ready." >&2
  exit 0
fi

if [[ -z "$DATA_DIR" ]]; then
  DATA_DIR="$(resolve_path "./data")"
else
  DATA_DIR="$(resolve_path "$DATA_DIR")"
fi

ENGINE_ARGS=("$DATA_DIR")
if [[ -n "$TRACE_TARGET" ]]; then
  if [[ "$TRACE_TARGET" = "stderr" ]]; then
    ENGINE_ARGS+=("--trace" "stderr")
  else
    ENGINE_ARGS+=("--trace" "$(resolve_path "$TRACE_TARGET")")
  fi
fi

exec "$JAVA_BIN" -jar "$JAR_FILE" "${ENGINE_ARGS[@]}"
