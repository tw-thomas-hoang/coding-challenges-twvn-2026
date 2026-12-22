#!/usr/bin/env python3
"""Exercise setup retries, cache publication and benchmark cleanup in disposable directories."""
import gzip
import importlib.util
import io
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from contextlib import redirect_stdout
from unittest.mock import patch

TEAM = Path(__file__).resolve().parents[1]
BB = shutil.which("bb")
PIN = "e950bfff45f3f4c2083d8b66be3e16b5fa3f6a2faa5c4d1c097bd8f9b9273ddf"


def executable(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(text)
    path.chmod(0o755)


class OperationalSafety(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory(prefix="cc4 safety's ")
        self.addCleanup(self.tmp.cleanup)
        self.root = Path(self.tmp.name)
        self.bin = self.root / "bin"
        self.bin.mkdir()
        self.env = dict(os.environ, PATH=f"{self.bin}:{os.environ['PATH']}",
                        PINNED_PY=str(self.bin / "python-pinned"),
                        INSTALL_LOG=str(self.root / "installs"),
                        TMPDIR=str(self.root))
        shutil.copy(TEAM / "bb.edn", self.root / "bb.edn")
        executable(self.bin / "python-pinned", "#!/bin/sh\necho 3.14.7\n")
        executable(self.bin / "mise", '#!/bin/sh\nprintf "%s\\n" "$PINNED_PY"\n')
        executable(self.bin / "uv", '''#!/bin/sh
set -eu
if [ "$1" = venv ]; then
  mkdir -p "$2/bin"
  printf 'home = pinned\n' > "$2/pyvenv.cfg"
  ln -sf "$PINNED_PY" "$2/bin/python"
else
  printf 'install\n' >> "$INSTALL_LOG"
  [ "${FAIL_INSTALL:-0}" != 1 ]
fi
''')
        executable(self.bin / "curl", '''#!/bin/sh
set -eu
[ "$1" = -fsSL ] && [ "$2" = -o ]
if [ "${FAIL_DOWNLOAD:-0}" = 1 ]; then printf partial > "$3"; exit 7; fi
printf verified > "$3"
''')
        executable(self.bin / "shasum", f'''#!/bin/sh
if [ "$(cat "$3")" = verified ]; then echo '{PIN}  file'; else echo 'bad  file'; fi
''')

    def task(self, name, *args, **extra):
        return subprocess.run([BB, "-f", "bb.edn", name, *map(str, args)],
                              cwd=self.root, env=dict(self.env, **extra),
                              text=True, capture_output=True, timeout=15)

    def make_venv(self, name="env", version="3.14.7"):
        path = self.root / name
        path.mkdir()
        (path / "pyvenv.cfg").write_text("home = pinned\n")
        executable(path / "bin/python", f"#!/bin/sh\necho {version}\n")
        return path

    def test_unrelated_directory_and_symlink_survive_force(self):
        unrelated = self.root / "orders"
        unrelated.mkdir()
        sentinel = unrelated / "keep"
        sentinel.write_text("orders")
        for force in ([], ["--force"]):
            result = self.task("ext:setup-address-nlp", "--venv", unrelated, *force)
            self.assertNotEqual(0, result.returncode)
            self.assertIn("unrecognized venv", result.stderr)
            self.assertEqual("orders", sentinel.read_text())
        venv = self.make_venv()
        link = self.root / "linked-env"
        link.symlink_to(venv, target_is_directory=True)
        result = self.task("ext:setup-address-nlp", "--venv", link, "--force")
        self.assertNotEqual(0, result.returncode)
        self.assertTrue((venv / "pyvenv.cfg").is_file())

    def test_failed_install_retries_existing_environment(self):
        venv = self.root / "new-env"
        first = self.task("ext:setup-address-nlp", "--venv", venv, FAIL_INSTALL="1")
        self.assertNotEqual(0, first.returncode)
        self.assertTrue((venv / "bin/python").is_file())
        retry = self.task("ext:setup-address-nlp", "--venv", venv)
        self.assertEqual(0, retry.returncode, retry.stderr)
        self.assertEqual(["install", "install"], (self.root / "installs").read_text().splitlines())

    def test_wrong_interpreter_rejected_then_force_rebuilds(self):
        venv = self.make_venv(version="3.13.0")
        result = self.task("ext:setup-address-nlp", "--venv", venv)
        self.assertNotEqual(0, result.returncode)
        self.assertIn("version mismatch", result.stderr)
        rebuilt = self.task("ext:setup-address-nlp", "--venv", venv, "--force")
        self.assertEqual(0, rebuilt.returncode, rebuilt.stderr)

    def test_partial_download_never_published_and_retry_succeeds(self):
        result = self.task("ext:fetch-osm", FAIL_DOWNLOAD="1")
        self.assertNotEqual(0, result.returncode)
        cache = self.root / ".map-cache"
        self.assertEqual([], list(cache.iterdir()))
        retry = self.task("ext:fetch-osm")
        self.assertEqual(0, retry.returncode, retry.stderr)
        self.assertEqual("verified", (cache / "vietnam-261209.osm.pbf").read_text())

    def test_corrupt_old_cache_can_retry_with_local_source(self):
        cache = self.root / ".map-cache"
        cache.mkdir()
        final = cache / "vietnam-261209.osm.pbf"
        final.write_text("partial")
        source = self.root / "source's map.pbf"
        source.write_text("bad")
        failed = self.task("ext:fetch-osm", "--source", source)
        self.assertNotEqual(0, failed.returncode)
        self.assertEqual("partial", final.read_text())
        self.assertEqual([final], list(cache.iterdir()))
        source.write_text("verified")
        retry = self.task("ext:fetch-osm", "--source", source)
        self.assertEqual(0, retry.returncode, retry.stderr)
        self.assertEqual("verified", final.read_text())

    def benchmark_fixture(self, command):
        load = self.root / "load's data"
        load.mkdir()
        (load / "data").mkdir()
        with gzip.open(load / "orders-1m.jsonl.gz", "wt") as stream:
            stream.write('{"order_id":"one"}\n')
        executable(self.root / "run.sh", '#!/bin/sh\n[ "$1" = --setup-only ] && exit 0\n' + command)
        return load

    def run_bench(self, load, oracle=False):
        form = ('(require \'[last-minute.coding-challenge-4.checks.load-bench :as load]) '
                + ('(with-redefs-fn {#\'load/count-lines (constantly 1000000)} '
                   '#(load/main ' if oracle else '(load/main ')
                + '[' + json.dumps(str(load)) + (' "--with-oracle"' if oracle else '') + ']'
                + ('))' if oracle else ')'))
        return subprocess.run([BB, "--classpath", str(TEAM / "scripts"), "-e", form],
                              cwd=self.root, env=self.env, text=True,
                              capture_output=True, timeout=15)

    def assert_no_benchmark_outputs(self):
        self.assertEqual([], list(self.root.glob("cc4-load-bench.*")))

    def test_failed_command_and_count_cleanup_with_apostrophe_paths(self):
        load = self.benchmark_fixture("cat >/dev/null\necho output\nexit 7\n")
        failed = self.run_bench(load)
        self.assertNotEqual(0, failed.returncode)
        self.assertIn("Command failed with exit 7", failed.stderr)
        self.assert_no_benchmark_outputs()
        executable(self.root / "run.sh", '#!/bin/sh\n[ "$1" = --setup-only ] && exit 0\ncat\n')
        wrong_count = self.run_bench(load)
        self.assertNotEqual(0, wrong_count.returncode)
        self.assertIn("Expected 1000000 lines, got 1", wrong_count.stderr)
        self.assert_no_benchmark_outputs()

    def test_failed_oracle_cleanup_and_literal_path_arguments(self):
        load = self.benchmark_fixture("cat\n")
        oracle = self.root / "dev/spikes/independent-oracle-agrees/oracle-work/oracle.py"
        oracle.parent.mkdir(parents=True)
        oracle.write_text("import sys\nsys.stdout.write(sys.stdin.read())\nsys.exit(7)\n")
        failed = self.run_bench(load, oracle=True)
        self.assertNotEqual(0, failed.returncode)
        self.assertIn("Command failed with exit 7", failed.stderr)
        self.assert_no_benchmark_outputs()

    def test_empty_and_allocation_only_jfr_report_zero_cpu(self):
        path = TEAM / "dev/spikes/refactor-gap-jfr-attribution/jfr_summary.py"
        spec = importlib.util.spec_from_file_location("jfr_summary", path)
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        for events, allocation in (([], "0.0"), ([{"type": "jdk.ObjectAllocationSample",
                "values": {"weight": 2000000}}], "2.0")):
            output = io.StringIO()
            with patch.object(module.subprocess, "check_output", return_value=json.dumps(
                    {"recording": {"events": events}})), patch.object(module.sys, "argv", ["summary", "unused.jfr"]), redirect_stdout(output):
                module.main()
            self.assertIn(f"CPU samples: 0 | Weighted alloc: {allocation} MB", output.getvalue())


if __name__ == "__main__":
    unittest.main()
