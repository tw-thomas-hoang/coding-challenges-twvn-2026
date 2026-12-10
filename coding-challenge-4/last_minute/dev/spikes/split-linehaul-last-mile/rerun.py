"""Run the recovered simulations on the first 1,000 load lines, never the full load.

Inputs are gzip JSONL orders and the sibling load/data board directory. Originals
retain their workspace-relative paths; a disposable layout supplies those paths.
Captured stdout is new scaled evidence, not a historical million-order rerun.
"""

import argparse
import gzip
import hashlib
import itertools
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tempfile
import time


SPIKE = Path(__file__).resolve().parent
ROOT = SPIKE.parents[2]
ORDER_COUNT = 1000
SOURCES = ("split_leg_experiment.py", "split_leg_rule_c.py")
DATA_FILES = (
    "fees.json", "roads.json", "capacity.json", "regions.json",
    "provinces.json", "mapping.csv",
)


def sha256(content):
    return hashlib.sha256(content).hexdigest()


def public_path(path):
    return Path(os.path.relpath(path, ROOT)).as_posix()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--orders", type=Path, default=ROOT.parent / "load/orders-1m.jsonl.gz")
    parser.add_argument("--data", type=Path, default=ROOT.parent / "load/data")
    parser.add_argument("--output", type=Path, required=True,
                        help="new evidence directory; refuses to overwrite an existing run")
    args = parser.parse_args()
    if sys.version_info[:3] != (3, 14, 7):
        parser.error("Python 3.14.7 is required; run mise exec python@3.14.7 -- python dev/spikes/split-linehaul-last-mile/rerun.py --output <new-directory>")

    orders = args.orders.resolve()
    data = args.data.resolve()
    output = args.output.resolve()
    if output.exists():
        parser.error("output already exists; choose a new --output directory to preserve prior evidence")
    missing = [public_path(data / name) for name in DATA_FILES if not (data / name).is_file()]
    if not orders.is_file() or missing:
        parser.error("required load fixture is missing; restore ../load/orders-1m.jsonl.gz and ../load/data before retrying")

    # Hash only the selected raw lines, not the entire million-order gzip file.
    with gzip.open(orders, "rb") as stream:
        lines = list(itertools.islice(stream, ORDER_COUNT))
    if len(lines) != ORDER_COUNT:
        parser.error("orders must contain at least 1,000 lines; use ../load/orders-1m.jsonl.gz")
    prefix = b"".join(lines)
    manifest = {
        "evidence_kind": "NEW scaled run; not historical 1M evidence",
        "input_selection": "first 1000 decompressed lines in original order, before deduplication or rejection",
        "input_lines": ORDER_COUNT,
        "orders": public_path(orders),
        "orders_prefix_sha256": sha256(prefix),
        "orders_full_gzip_sha256": None,
        "data": public_path(data),
        "data_sha256": {name: sha256((data / name).read_bytes()) for name in DATA_FILES},
        "source_sha256": {name: sha256((SPIKE / "original" / name).read_bytes()) for name in SOURCES},
        "runner_sha256": sha256(Path(__file__).read_bytes()),
        "python": platform.python_version(),
        "os": platform.system(),
        "architecture": platform.machine(),
        "overlay_hash": "blake2b(f'{salt}:{order_id}'.encode(), digest_size=4), big-endian integer / 2**32",
        "overlay_salts": ["alley", "ban"],
        "prng_seed": None,
        "capacity_policy": "unchanged full-load boards and fixed historical right-sized destination caps; no rescaling",
        "runs": {},
    }
    output.mkdir(parents=True)
    print("NEW scaled run: first 1000 input lines; original full-load capacities unchanged", flush=True)
    try:
        with tempfile.TemporaryDirectory(prefix="split-leg-scaled-") as work:
            work = Path(work)
            load = work / "coding-challenges-twvn-2026/coding-challenge-4/load"
            load.mkdir(parents=True)
            (load / "data").symlink_to(data, target_is_directory=True)
            (load / "orders-1m.jsonl.gz").write_bytes(gzip.compress(prefix, mtime=0))
            for name in SOURCES:
                started = time.perf_counter()
                result = subprocess.run(
                    [sys.executable, "-I", "-X", "utf8", str(SPIKE / "original" / name)],
                    cwd=work, capture_output=True, timeout=30,
                )
                elapsed = time.perf_counter() - started
                stdout_name = name.removesuffix(".py") + ".stdout.txt"
                stderr_name = name.removesuffix(".py") + ".stderr.txt"
                (output / stdout_name).write_bytes(result.stdout)
                # Tracebacks can contain private paths. Keep numeric diagnostics,
                # but publish source paths relative to last_minute and hide temp roots.
                stderr = result.stderr.decode("utf-8", errors="replace")
                for old, new in ((str(SPIKE), public_path(SPIKE)),
                                 (str(work), "<isolated-layout>"),
                                 (str(ROOT), "."),
                                 (str(Path.home()), "<home>")):
                    stderr = stderr.replace(old, new)
                (output / stderr_name).write_text(stderr, encoding="utf-8")
                manifest["runs"][name] = {
                    "exit_code": result.returncode,
                    "wall_seconds_including_child_startup": elapsed,
                    "stdout": stdout_name,
                    "stdout_sha256": sha256(result.stdout),
                    "stderr": stderr_name,
                }
                print(f"{name}: exit={result.returncode}; stdout={public_path(output / stdout_name)}", flush=True)
                if result.returncode:
                    raise RuntimeError(f"{name} exited {result.returncode}; inspect its captured stderr and restore the documented load fixture before retrying into a new directory")
        manifest["status"] = "complete"
    except Exception as error:
        manifest["status"] = "failed"
        # Do not turn a partial or timed-out run into apparent successful evidence.
        manifest["failure_type"] = type(error).__name__
        raise
    finally:
        (output / "manifest.json").write_text(
            json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )


if __name__ == "__main__":
    main()
