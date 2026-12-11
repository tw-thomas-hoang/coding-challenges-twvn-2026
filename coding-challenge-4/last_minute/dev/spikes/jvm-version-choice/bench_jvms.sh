#!/usr/bin/env bash
set -euo pipefail

# Reproduces the jvm-version-choice experiment (OpenJDK 21.0.2 vs 25.0.2 vs 27.0.1.1)
# in an isolated $TMPDIR folder without touching the repository.
# Usage: ./bench_jvms.sh [path/to/coding-challenge-4]

RAW_ROOT="${1:-$(dirname "${BASH_SOURCE[0]}")/../../../..}"
CC4_ROOT="$(cd "$RAW_ROOT" && pwd)"
WORK="${TMPDIR:-/tmp}/cc4-jvm-version-choice"
VERS=("openjdk-21.0.2" "openjdk-25.0.2" "openjdk-27.0.1.1")
EXPECTED_SHA="9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012"

rm -rf "$WORK"
mkdir -p "$WORK/app/src/spike"
SPIKE_ENGINE="$(cd "$(dirname "${BASH_SOURCE[0]}")/../parallel-pricing-gain" && pwd)"
cp "$SPIKE_ENGINE/deps.edn" "$SPIKE_ENGINE/build.clj" "$WORK/app/"
cp "$SPIKE_ENGINE/src/spike/engine.clj" "$WORK/app/src/spike/"

gzcat "$CC4_ROOT/load/orders-1m.jsonl.gz" > "$WORK/orders-1m.jsonl"

for VER in "${VERS[@]}"; do
  MDIR="$WORK/mise-$VER"
  mkdir -p "$MDIR/data" "$MDIR/cache" "$MDIR/config" "$MDIR/state"
  : > "$MDIR/config/empty.toml"
  T0=$(python3 -c 'import time; print(time.perf_counter())')
  MISE_DATA_DIR="$MDIR/data" \
  MISE_CACHE_DIR="$MDIR/cache" \
  MISE_CONFIG_DIR="$MDIR/config" \
  MISE_STATE_DIR="$MDIR/state" \
  MISE_GLOBAL_CONFIG_FILE="$MDIR/config/empty.toml" \
  MISE_CEILING_PATHS="$MDIR" \
  MISE_YES=1 \
  mise install "java@$VER" < /dev/null
  T1=$(python3 -c 'import time; print(time.perf_counter())')
  echo "INSTALL $VER elapsed_s=$(python3 -c "print(f'{$T1-$T0:.2f}')") unpacked_mb=$(du -sm "$MDIR/data/installs/java/$VER" | awk '{print $1}')"
done

cd "$WORK/app"
for VER in "${VERS[@]}"; do
  JHOME="$WORK/mise-$VER/data/installs/java/$VER/Contents/Home"
  rm -rf target
  T0=$(python3 -c 'import time; print(time.perf_counter())')
  JAVA_HOME="$JHOME" PATH="$JHOME/bin:$PATH" clojure -T:build uber
  T1=$(python3 -c 'import time; print(time.perf_counter())')
  cp target/engine.jar "$WORK/engine-$VER.jar"
  echo "BUILD $VER build_s=$(python3 -c "print(f'{$T1-$T0:.2f}')")"
done

for ROUND in warm r1 r2 r3; do
  for VER in "${VERS[@]}"; do
    JAVA_BIN="$WORK/mise-$VER/data/installs/java/$VER/Contents/Home/bin/java"
    OUT="$WORK/out-$VER-$ROUND.jsonl"
    T0=$(python3 -c 'import time; print(time.perf_counter())')
    "$JAVA_BIN" -jar "$WORK/engine-$VER.jar" "$CC4_ROOT/load/data" jsonista < "$WORK/orders-1m.jsonl" > "$OUT"
    T1=$(python3 -c 'import time; print(time.perf_counter())')
    SHA=$(shasum -a 256 "$OUT" | awk '{print $1}')
    if [[ "$SHA" != "$EXPECTED_SHA" ]]; then
      echo "SHA MISMATCH on $VER $ROUND: $SHA" >&2
      exit 1
    fi
    echo "RUN $ROUND $VER wall_s=$(python3 -c "print(f'{$T1-$T0:.3f}')") sha=$SHA"
  done
done
