#!/usr/bin/env bash
set -euo pipefail

TEAM_DIR="$(cd "$(dirname "$0")/.." && pwd)"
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
KONDO_BIN="$("$MISE_BIN" which clj-kondo < /dev/null)"

cd "$TEAM_DIR"
export PATH="$(dirname "$JAVA_BIN"):$(dirname "$CLJ_BIN"):$(dirname "$KONDO_BIN"):$PATH"

echo "=== 1. Core purity & lint check (clj-kondo + clock hook) ==="
"$KONDO_BIN" --lint src test

echo "=== 2. Unit, boundary, property & demo tests (with reflection guard) ==="
TEST_LOG="$(mktemp "${TMPDIR:-/tmp}/delivery-test.XXXXXX")"
trap 'rm -f "$TEST_LOG"' EXIT
"$CLJ_BIN" -Sdeps "{:mvn/local-repo \"$DELIVERY_M2\"}" -M:test -m delivery.test-runner 2>&1 | tee "$TEST_LOG"
if grep -q "Reflection warning" "$TEST_LOG"; then
  echo "FAIL: Reflection warnings detected!" >&2
  exit 1
fi

echo "=== 3. End-to-end worked-examples.json check via ./run.sh ==="
"$TEAM_DIR/scripts/worked-examples.sh"

echo "=== 4. Two-run determinism + trace stdout byte-identity check ==="
DET_DIR="$(mktemp -d "${TMPDIR:-/tmp}/delivery-det.XXXXXX")"
trap 'rm -rf "$TEST_LOG" "$DET_DIR"' EXIT
cat <<'EOF' > "$DET_DIR/sample.jsonl"
{"order_id":"det-1","created_at":"2025-06-30","weight_g":15000,"from":{"ward":"Phú Cường","district":"Thủ Dầu Một","province":"Bình Dương"},"to":{"ward":"Lái Thiêu","district":"Thuận An","province":"Bình Dương"}}
{"order_id":"det-2","created_at":"2025-06-30","weight_g":15000,"from":{"ward":"Phú Cường","district":"Thủ Dầu Một","province":"Bình Dương"},"to":{"ward":"Lái Thiêu","district":"Thuận An","province":"Bình Dương"}}
{"order_id":"det-2","created_at":"2025-06-30","weight_g":99999,"from":{"ward":"Bến Nghé","district":"Quận 1","province":"Hồ Chí Minh"},"to":{"ward":"Hoàn Kiếm","district":"Hoàn Kiếm","province":"Hà Nội"}}
{"order_id":"det-3","created_at":"2025-09-08","weight_g":1000,"from":{"ward":"Bình Phước","province":"Đồng Nai"},"to":{"ward":"Trấn Biên","province":"Đồng Nai"}}
{"order_id":"det-4","created_at":"2025-09-08","weight_g":1000,"from":{"ward":"Phú Quốc","province":"An Giang"},"to":{"ward":"Sài Gòn","province":"Hồ Chí Minh"}}
EOF
"$TEAM_DIR/run.sh" "$TEAM_DIR/../data" < "$DET_DIR/sample.jsonl" > "$DET_DIR/out1.jsonl"
"$TEAM_DIR/run.sh" "$TEAM_DIR/../data" < "$DET_DIR/sample.jsonl" > "$DET_DIR/out2.jsonl"
"$TEAM_DIR/run.sh" "$TEAM_DIR/../data" --trace "$DET_DIR/trace.jsonl" < "$DET_DIR/sample.jsonl" > "$DET_DIR/out3.jsonl"
"$TEAM_DIR/run.sh" "$TEAM_DIR/../data" --trace stderr < "$DET_DIR/sample.jsonl" > "$DET_DIR/out4.jsonl" 2> "$DET_DIR/trace-err.jsonl"
diff -q "$DET_DIR/out1.jsonl" "$DET_DIR/out2.jsonl"
diff -q "$DET_DIR/out1.jsonl" "$DET_DIR/out3.jsonl"
diff -q "$DET_DIR/out1.jsonl" "$DET_DIR/out4.jsonl"
diff -q "$DET_DIR/trace.jsonl" "$DET_DIR/trace-err.jsonl"
echo "Determinism & trace stdout byte-identity: PASS (5 lines, 4 runs identical)"
