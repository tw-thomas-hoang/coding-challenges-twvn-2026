#!/usr/bin/env python3
"""Build a tiny disposable CLI concurrently, then fail a rebuild without replacing its JAR."""
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

TEAM = Path(__file__).resolve().parents[1]


class BuildSafety(unittest.TestCase):
    def test_concurrent_cold_builds_and_failed_publication(self):
        with tempfile.TemporaryDirectory(prefix="cc4-build-safety.") as directory:
            root = Path(directory)
            shutil.copy(TEAM / "build.clj", root / "build.clj")
            shutil.copy(TEAM / "deps.edn", root / "deps.edn")
            source = root / "src/last_minute/coding_challenge_4/shell/cli.clj"
            source.parent.mkdir(parents=True)
            source.write_text('(ns last-minute.coding-challenge-4.shell.cli (:gen-class))\n'
                              '(defn -main [& _] (println "complete"))\n')
            target = root / "target"
            target.mkdir()
            sentinel = target / "unrelated-result"
            sentinel.write_text("keep")
            command = [shutil.which("clojure"), "-T:build", "uber", ":if-stale", "true"]
            builds = [subprocess.Popen(command, cwd=root, stdin=subprocess.DEVNULL,
                                       stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                                       text=True, env=os.environ) for _ in range(2)]
            try:
                for build in builds:
                    stdout, stderr = build.communicate(timeout=60)
                    self.assertEqual(0, build.returncode, stdout + stderr)
            finally:
                for build in builds:
                    if build.poll() is None:
                        build.kill()
                        build.wait()
            jar = target / "last-minute-engine.jar"
            complete = jar.read_bytes()
            run = subprocess.run([shutil.which("java"), "-jar", str(jar)],
                                 capture_output=True, text=True, timeout=10)
            self.assertEqual(0, run.returncode, run.stderr)
            self.assertEqual("complete\n", run.stdout)
            self.assertEqual("keep", sentinel.read_text())
            source.write_text("(ns broken\n")
            failed = subprocess.run(command[:-2], cwd=root, stdin=subprocess.DEVNULL,
                                    capture_output=True, text=True, timeout=30)
            self.assertNotEqual(0, failed.returncode)
            self.assertEqual(complete, jar.read_bytes())
            self.assertEqual("keep", sentinel.read_text())
            self.assertEqual([], list(target.glob(".build-*")))


if __name__ == "__main__":
    unittest.main()
