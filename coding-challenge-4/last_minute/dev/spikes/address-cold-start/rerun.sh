#!/usr/bin/env bash
# New reproduction wrapper, not a recovered historical command.
set -euo pipefail
spike=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
root=$(CDPATH= cd -- "$spike/../../.." && pwd)
work=$(mktemp -d "${TMPDIR:-/tmp}/cc4-address-cold.XXXXXX")
trap 'rm -rf "$work"' EXIT
cd "$root"
mise exec -- uv --version
mise exec -- bb ext:setup-address-nlp --venv "$work/venv"
export CC4_PYTHON_EXE="$work/venv/bin/python"
"$CC4_PYTHON_EXE" --version
mise exec -- bb test:address
mise exec -- bb ext:address-eval
