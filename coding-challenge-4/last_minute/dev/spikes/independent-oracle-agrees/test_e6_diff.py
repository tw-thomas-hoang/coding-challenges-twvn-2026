import os
from pathlib import Path
import shlex
import subprocess
import sys
import tempfile
import unittest


SCRIPT = Path(__file__).resolve().with_name("e6_diff.py")
TEAM = SCRIPT.parents[3]


class OracleInputTest(unittest.TestCase):
    def run_diff(self, *args, cwd):
        env = os.environ.copy()
        env.pop("TMPDIR", None)
        return subprocess.run(
            [sys.executable, str(SCRIPT), "--orders", "8", *map(str, args)],
            cwd=cwd, env=env, text=True, capture_output=True, timeout=60,
        )

    def test_default_launcher_from_unrelated_directory_without_tmpdir(self):
        with tempfile.TemporaryDirectory(prefix="oracle-cold-") as root:
            result = self.run_diff(cwd=root)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("24 ORDERS / 3 DATA FOLDERS: 0", result.stdout)

    def test_explicit_launcher_with_apostrophe_and_spaces(self):
        with tempfile.TemporaryDirectory(prefix="oracle-launcher-") as root:
            launcher = Path(root) / "engine's launcher"
            launcher.write_text(
                "#!/bin/sh\nexec " + shlex.quote(str(TEAM / "run.sh")) + ' "$@"\n',
                encoding="utf-8",
            )
            launcher.chmod(0o700)
            result = self.run_diff("--launcher", launcher, cwd=root)
        self.assertEqual(result.returncode, 0, result.stdout + result.stderr)
        self.assertIn("24 ORDERS / 3 DATA FOLDERS: 0", result.stdout)

    def test_java_requires_jar(self):
        with tempfile.TemporaryDirectory() as root:
            result = self.run_diff("--java", "/unused/java", cwd=root)
        self.assertEqual(result.returncode, 2)


if __name__ == "__main__":
    unittest.main()
