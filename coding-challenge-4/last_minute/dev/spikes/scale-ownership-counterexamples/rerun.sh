#!/usr/bin/env bash
set -euo pipefail
spike=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root=$(CDPATH= cd -- "$spike/../../.." && pwd)
cd "$root"
for ns in scale-ownership.c1 scale-ownership.c2 scale-ownership.c3 scale-ownership.c4; do
  echo "=== $ns ==="
  mise exec -- clojure -Sdeps '{:paths ["src" "dev/spikes/scale-ownership-counterexamples/src"]}' -M:ext-http -m "$ns"
done
