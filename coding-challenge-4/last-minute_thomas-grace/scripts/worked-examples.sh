#!/usr/bin/env bash
set -euo pipefail

TEAM_DIR="$(cd "$(dirname "$0")/.." && pwd)"
DATA_DIR="${1:-$TEAM_DIR/../data}"
EXAMPLES_FILE="${2:-$TEAM_DIR/../examples/worked-examples.json}"

"$TEAM_DIR/run.sh" --setup-only >&2

export MISE_DATA_DIR="$TEAM_DIR/.mise/data"
export MISE_CACHE_DIR="$TEAM_DIR/.mise/cache"
export MISE_CONFIG_DIR="$TEAM_DIR/.mise/config"
export MISE_STATE_DIR="$TEAM_DIR/.mise/state"
export MISE_CEILING_PATHS="$(dirname "$TEAM_DIR")"
export MISE_GLOBAL_CONFIG_FILE="$MISE_CONFIG_DIR/empty.toml"
export MISE_SYSTEM_CONFIG_FILE="$MISE_CONFIG_DIR/empty.toml"
export DELIVERY_M2="$TEAM_DIR/.mise/m2"
export CLJ_CONFIG="$TEAM_DIR/.mise/clj-config"
export CLJ_CACHE="$TEAM_DIR/.mise/clj-cache"
export GITLIBS="$TEAM_DIR/.mise/gitlibs"
export XDG_CACHE_HOME="$TEAM_DIR/.mise/xdg-cache"

MISE_BIN="$TEAM_DIR/.mise/bin/mise"
JAVA_BIN="$(cat "$TEAM_DIR/.mise/java-bin")"
CLJ_BIN="$("$MISE_BIN" which clojure < /dev/null)"

cd "$TEAM_DIR"
PATH="$(dirname "$JAVA_BIN"):$(dirname "$CLJ_BIN"):$PATH" \
  "$CLJ_BIN" -Sdeps "{:mvn/local-repo \"$DELIVERY_M2\"}" -M:test -m delivery.worked-examples-runner \
  "$TEAM_DIR/run.sh" "$DATA_DIR" "$EXAMPLES_FILE"
