#!/usr/bin/env bash
set -euo pipefail

TEAM_DIR="$(cd "$(dirname "$0")/.." && pwd)"
LOAD_DIR="${1:-$TEAM_DIR/../load}"
ORDERS_GZ="$LOAD_DIR/orders-1m.jsonl.gz"
DATA_DIR="$LOAD_DIR/data"

if [[ ! -f "$ORDERS_GZ" ]]; then
  echo "Error: $ORDERS_GZ not found." >&2
  exit 1
fi

"$TEAM_DIR/run.sh" --setup-only >&2

OUT_FILE="$(mktemp "${TMPDIR:-/tmp}/delivery-1m-out.XXXXXX")"
trap 'rm -f "$OUT_FILE"' EXIT

echo "[load-bench] Running 1,000,000 orders through ./run.sh $DATA_DIR..." >&2
START_NS="$(python3 -c 'import time; print(time.perf_counter_ns())')"
gzip -dc "$ORDERS_GZ" | "$TEAM_DIR/run.sh" "$DATA_DIR" > "$OUT_FILE"
END_NS="$(python3 -c 'import time; print(time.perf_counter_ns())')"

LINES="$(wc -l < "$OUT_FILE" | tr -d ' ')"
ELAPSED_S="$(python3 -c "print(f'{($END_NS - $START_NS)/1e9:.2f}')")"
echo "[load-bench] Completed $LINES lines in ${ELAPSED_S}s (budget: 60.00s)"

if [[ "$LINES" -ne 1000000 ]]; then
  echo "FAIL: expected 1000000 output lines, got $LINES" >&2
  exit 1
fi
python3 -c "import sys; sys.exit(0 if float('$ELAPSED_S') < 60.0 else 1)"
echo "[load-bench] PASS"
