import gzip
import importlib.util
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().with_name("bench_asof.py")
spec = importlib.util.spec_from_file_location("bench_asof", SCRIPT)
bench = importlib.util.module_from_spec(spec)
spec.loader.exec_module(bench)


class AuditInputTest(unittest.TestCase):
    def test_generated_slice_is_bounded_and_removed(self):
        with tempfile.TemporaryDirectory() as root:
            source = Path(root) / "source's orders.gz"
            with gzip.open(source, "wb") as out:
                out.write(b"one\ntwo\nthree\nfour\n")
            with bench.order_slice(source=source, rows=3) as path:
                generated = path
                self.assertEqual(path.read_bytes(), b"one\ntwo\nthree\n")
            self.assertFalse(generated.exists())

    def test_explicit_apostrophe_paths_preserve_asof_and_duplicate_counts(self):
        with tempfile.TemporaryDirectory() as root:
            data = Path(root) / "audit's data"
            data.mkdir()
            for name in ("fuel-prices.json", "mapping.csv"):
                shutil.copyfile(bench.REPO_DATA / name, data / name)
            path = Path(root) / "orders' slice.jsonl"
            rows = [
                {"order_id": oid, "created_at": date, "weight_g": 500,
                 "from": {"province": "Hà Nội"}, "to": {"province": "Hà Nội"}}
                for oid, date in [("a", "2050-01-01"), ("a", "2050-01-01"), ("b", "1900-01-01")]
            ]
            path.write_text("".join(json.dumps(row) + "\n" for row in rows), encoding="utf-8")
            with bench.order_slice(path, source=Path(root) / "absent.gz") as selected:
                self.assertEqual(bench.run_bench("fixture", selected, data), (3, 1, 2))
            self.assertTrue(path.exists())

    def test_cold_default_source_without_tmpdir(self):
        env = os.environ.copy()
        env.pop("TMPDIR", None)
        with tempfile.TemporaryDirectory() as root:
            result = subprocess.run(
                [sys.executable, str(SCRIPT), "--rows", "8", "--runs", "1"],
                cwd=root, env=env, text=True, capture_output=True, timeout=20,
            )
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("rows=(8,", result.stdout)
        self.assertNotIn("full-jsonl.gz", result.stdout)


if __name__ == "__main__":
    unittest.main()
