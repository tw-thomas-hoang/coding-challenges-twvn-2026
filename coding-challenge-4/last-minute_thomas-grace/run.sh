#!/usr/bin/env bash
set -euo pipefail

CALLER_PWD="$(pwd)"
TEAM_DIR="$(cd "$(dirname "$0")" && pwd)"
MISE_DIR="$TEAM_DIR/.mise"
MISE_BIN="$MISE_DIR/bin/mise"
JAVA_BIN_CACHE="$MISE_DIR/java-bin"
JAR_FILE="$TEAM_DIR/target/delivery-engine.jar"

export MISE_DATA_DIR="$MISE_DIR/data"
export MISE_CACHE_DIR="$MISE_DIR/cache"
export MISE_CONFIG_DIR="$MISE_DIR/config"
export MISE_STATE_DIR="$MISE_DIR/state"
export MISE_CEILING_PATHS="$(dirname "$TEAM_DIR")"
export MISE_GLOBAL_CONFIG_FILE="$MISE_CONFIG_DIR/empty.toml"
export MISE_SYSTEM_CONFIG_FILE="$MISE_CONFIG_DIR/empty.toml"
export MISE_YES=1
export MISE_VERSION="${DELIVERY_MISE_VERSION:-v2026.11.14}"
export MISE_INSTALL_PATH="$MISE_BIN"

export DELIVERY_M2="$MISE_DIR/m2"
export CLJ_CONFIG="$MISE_DIR/clj-config"
export CLJ_CACHE="$MISE_DIR/clj-cache"
export GITLIBS="$MISE_DIR/gitlibs"
export XDG_CACHE_HOME="$MISE_DIR/xdg-cache"

usage() {
  cat >&2 <<'EOF'
Usage: ./run.sh [data-dir] [--trace <stderr|path>] < orders.jsonl
       ./run.sh --setup-only

Arguments:
  data-dir               Folder with the 7 challenge data files (default: ./data)

Options:
  --trace <stderr|path>  Opt-in explain-a-quote JSONL trace; stdout stays byte-identical
  --setup-only           Install isolated mise/Java/Clojure/clj-kondo and build uberjar, then exit
  -h, --help             Print this usage message to stderr and exit

Environment:
  DELIVERY_MISE_VERSION  Override pinned mise version (default: v2026.11.14)
  DELIVERY_MISE_SHA256   Optional SHA-256 checksum to verify .mise/bin/mise after install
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
        echo "Error: --trace requires 'stderr' or a file path." >&2
        exit 2
      fi
      TRACE_TARGET="$2"
      shift 2
      ;;
    --trace=*)
      TRACE_TARGET="${1#--trace=}"
      if [[ -z "$TRACE_TARGET" ]]; then
        echo "Error: --trace= requires 'stderr' or a file path." >&2
        exit 2
      fi
      shift
      ;;
    -*)
      echo "Error: unknown option '$1'." >&2
      usage
      exit 2
      ;;
    *)
      DATA_DIR="$1"
      shift
      ;;
  esac
done

ensure_mise_and_tools() {
  mkdir -p "$MISE_DIR/bin" "$MISE_DATA_DIR" "$MISE_CACHE_DIR" "$MISE_CONFIG_DIR" "$MISE_STATE_DIR" \
           "$DELIVERY_M2" "$CLJ_CONFIG" "$CLJ_CACHE" "$GITLIBS" "$XDG_CACHE_HOME"
  : > "$MISE_GLOBAL_CONFIG_FILE"

  if [[ ! -x "$MISE_BIN" ]]; then
    echo "[run.sh] Installing pinned mise ($MISE_VERSION) into $MISE_BIN..." >&2
    local installer_tmp
    installer_tmp="$(mktemp "${TMPDIR:-/tmp}/mise-install.XXXXXX")"
    curl -fsSL https://mise.run -o "$installer_tmp" < /dev/null >&2
    sh "$installer_tmp" < /dev/null >&2
    rm -f "$installer_tmp"
    if [[ -n "${DELIVERY_MISE_SHA256:-}" ]]; then
      local actual_sha=""
      if command -v shasum >/dev/null 2>&1; then
        actual_sha="$(shasum -a 256 "$MISE_BIN" | awk '{print $1}')"
      elif command -v sha256sum >/dev/null 2>&1; then
        actual_sha="$(sha256sum "$MISE_BIN" | awk '{print $1}')"
      fi
      if [[ "$actual_sha" != "$DELIVERY_MISE_SHA256" ]]; then
        echo "[run.sh] Checksum mismatch for $MISE_BIN: expected $DELIVERY_MISE_SHA256, got $actual_sha" >&2
        rm -f "$MISE_BIN"
        exit 1
      fi
    fi
  fi

  (
    cd "$TEAM_DIR"
    "$MISE_BIN" install < /dev/null >&2
    "$MISE_BIN" which java < /dev/null > "$JAVA_BIN_CACHE"
  )
}

jar_needs_rebuild() {
  [[ ! -f "$JAR_FILE" ]] && return 0
  [[ "$TEAM_DIR/deps.edn" -nt "$JAR_FILE" ]] && return 0
  [[ "$TEAM_DIR/build.clj" -nt "$JAR_FILE" ]] && return 0
  local newer
  newer="$(find "$TEAM_DIR/src" -type f -newer "$JAR_FILE" -print -quit 2>/dev/null || true)"
  [[ -n "$newer" ]] && return 0
  return 1
}

build_uberjar() {
  echo "[run.sh] Building $JAR_FILE (logs on stderr)..." >&2
  (
    cd "$TEAM_DIR"
    local clj_bin java_bin java_dir
    clj_bin="$("$MISE_BIN" which clojure < /dev/null)"
    java_bin="$(cat "$JAVA_BIN_CACHE")"
    java_dir="$(dirname "$java_bin")"
    PATH="$java_dir:$(dirname "$clj_bin"):$PATH" \
      "$clj_bin" -Sdeps "{:mvn/local-repo \"$DELIVERY_M2\"}" -T:build uber < /dev/null >&2
  )
}

JAVA_BIN=""
if [[ "$SETUP_ONLY" -eq 1 || ! -f "$JAVA_BIN_CACHE" ]]; then
  ensure_mise_and_tools
fi

JAVA_BIN="$(cat "$JAVA_BIN_CACHE")"
if [[ ! -x "$JAVA_BIN" ]]; then
  ensure_mise_and_tools
  JAVA_BIN="$(cat "$JAVA_BIN_CACHE")"
fi

if jar_needs_rebuild; then
  if [[ ! -x "$MISE_BIN" ]]; then
    ensure_mise_and_tools
    JAVA_BIN="$(cat "$JAVA_BIN_CACHE")"
  fi
  build_uberjar
fi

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
