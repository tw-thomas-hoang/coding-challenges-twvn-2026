#!/usr/bin/env python3
"""Executable boundary and supply-chain gate for Coding Challenge 4.

Verifies three concrete invariants instead of relying on prose playbooks:
1. Closed-pipe EPIPE propagation on the real uberjar (PrintStream trap).
2. Fresh-checkout / isolated-TMPDIR execution of a spike smoke command.
3. Resolved-JAR vulnerability scanning via `trivy rootfs` (fail-closed if
   `trivy` is missing or scans 0 targets — catches the silent `trivy fs` trap).

Exits 0 only when all enabled gates pass; exits 1 on any violation.
"""
from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parent.parent


def gate_closed_pipe(jar_path: Path, data_dir: Path) -> tuple[bool, str]:
    """Prove the uberjar exits non-zero when stdout closes early (EPIPE)."""
    if not jar_path.is_file():
        return False, f"uberjar missing: {jar_path}"
    # Build a large stream of valid JSONL orders so the JVM writes past pipe buffer
    # and hits EPIPE when the reader closes stdout immediately.
    sample = json.dumps({
        "order_id": "epipe-test-0001",
        "created_at": "2026-07-05",
        "from_province": "Ho Chi Minh",
        "to_province": "Ha Noi",
        "weight_g": 1500,
    })
    big_input = ("\n".join(sample.replace("0001", f"{i:05d}") for i in range(5000)) + "\n").encode("utf-8")

    proc = subprocess.Popen(
        ["mise", "exec", "--", "java", "-jar", str(jar_path), str(data_dir)],
        cwd=str(REPO_ROOT),
        stdin=subprocess.PIPE,
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
    )
    assert proc.stdin is not None and proc.stdout is not None and proc.stderr is not None
    # Close stdout immediately, then feed 5,000 valid orders so the JVM writes past pipe
    # buffer and hits EPIPE (no readline deadlock before stdin is written).
    proc.stdout.close()
    try:
        proc.stdin.write(big_input)
        proc.stdin.flush()
        proc.stdin.close()
    except BrokenPipeError:
        pass
    stderr = proc.stderr.read().decode("utf-8", "replace")
    rc = proc.wait(timeout=30)
    if rc == 0:
        return False, "FAIL: uberjar exited 0 despite closed stdout pipe"
    lowered = stderr.lower()
    if not any(tok in lowered for tok in ("pipe", "output", "write", "flush", "ioexception", "stream")):
        return False, f"FAIL: uberjar exited {rc} on unexpected error (not EPIPE): {stderr.strip()[:160]!r}"
    return True, f"PASS: uberjar exited non-zero ({rc}) on closed stdout pipe (stderr={stderr.strip()[:120]!r})"


def gate_isolated_tmpdir_smoke() -> tuple[bool, str]:
    """Prove spike fixture smoke runs with TMPDIR unset from a clean temp CWD."""
    env = dict(os.environ)
    env.pop("TMPDIR", None)
    with tempfile.TemporaryDirectory(prefix="cc4-gate-cwd-") as clean_cwd:
        test_dir = REPO_ROOT / "dev" / "spikes" / "independent-oracle-agrees"
        res = subprocess.run(
            [sys.executable, "-m", "unittest", "discover", "-s", str(test_dir), "-p", "test_e6_diff.py"],
            cwd=clean_cwd,
            env=env,
            capture_output=True,
            text=True,
            timeout=60,
        )
        if res.returncode != 0:
            return False, f"FAIL: isolated TMPDIR smoke failed (rc={res.returncode}): {res.stderr.strip()[:200]}"
        return True, "PASS: test_e6_diff.py passed from clean CWD with TMPDIR unset"


def gate_trivy_resolved_jars(trivy_bin: str, aliases: str, fail_severities: set[str]) -> tuple[bool, str]:
    """Resolve real classpath JARs via `clojure -Spath` and scan with `trivy rootfs`."""
    if not shutil.which(trivy_bin) and not Path(trivy_bin).is_file():
        return False, f"FAIL (fail-closed): trivy binary not found: {trivy_bin}"

    cmd = ["mise", "exec", "--", "clojure"]
    if aliases:
        cmd.append(f"-A{aliases}")
    cmd.append("-Spath")
    cp = subprocess.run(cmd, cwd=str(REPO_ROOT), capture_output=True, text=True, timeout=60)
    if cp.returncode != 0:
        return False, f"FAIL: clojure -Spath failed: {cp.stderr.strip()[:200]}"

    jars = [Path(p) for p in cp.stdout.strip().split(":") if p.endswith(".jar") and Path(p).is_file()]
    if not jars:
        return False, "FAIL: clojure -Spath returned 0 JARs"

    with tempfile.TemporaryDirectory(prefix="cc4-trivy-jars-") as jar_dir:
        for j in jars:
            shutil.copy2(j, Path(jar_dir) / j.name)
        scan = subprocess.run(
            [trivy_bin, "rootfs", "--scanners", "vuln", "--format", "json", "--quiet", jar_dir],
            capture_output=True,
            text=True,
            timeout=120,
        )
        if scan.returncode != 0:
            return False, f"FAIL: trivy rootfs exited {scan.returncode}: {scan.stderr.strip()[:200]}"
        data = json.loads(scan.stdout)
        results = data.get("Results", [])
        if not results:
            return False, f"FAIL (silent-zero guard): trivy scanned 0 targets across {len(jars)} JARs"

        hits = []
        for r in results:
            for v in r.get("Vulnerabilities") or []:
                sev = v.get("Severity", "UNKNOWN").upper()
                if sev in fail_severities:
                    hits.append(f"{v.get('VulnerabilityID')} ({sev}) in {v.get('PkgName')} {v.get('InstalledVersion')}")
        if hits:
            return False, f"FAIL: {len(hits)} blocking CVEs across {len(jars)} JARs: " + "; ".join(hits[:5])
        return True, f"PASS: 0 blocking CVEs ({','.join(sorted(fail_severities))}) across {len(jars)} resolved JARs ({len(results)} scanned)"


def main() -> int:
    parser = argparse.ArgumentParser(description="CC4 executable boundary and supply-chain gate")
    parser.add_argument("--trivy", default="trivy", help="Path to trivy binary")
    parser.add_argument("--aliases", default="", help="Clojure aliases to include in -Spath (e.g. :ext-http:ext-routing)")
    parser.add_argument("--fail-on", default="HIGH,CRITICAL", help="Comma-separated severities that fail the gate")
    parser.add_argument("--skip-trivy", action="store_true", help="Skip Trivy JAR scan")
    args = parser.parse_args()

    fail_sevs = {s.strip().upper() for s in args.fail_on.split(",") if s.strip()}
    checks: list[tuple[str, bool, str]] = []

    ok, msg = gate_closed_pipe(
        REPO_ROOT / "target" / "last-minute-engine.jar",
        REPO_ROOT.parent / "load" / "data",
    )
    checks.append(("closed-pipe-epipe", ok, msg))

    ok, msg = gate_isolated_tmpdir_smoke()
    checks.append(("isolated-tmpdir-smoke", ok, msg))

    if not args.skip_trivy:
        ok, msg = gate_trivy_resolved_jars(args.trivy, args.aliases, fail_sevs)
        checks.append(("trivy-resolved-jars", ok, msg))

    all_ok = True
    for name, ok, msg in checks:
        print(f"[{'OK' if ok else 'FAIL'}] {name}: {msg}")
        if not ok:
            all_ok = False
    return 0 if all_ok else 1


if __name__ == "__main__":
    raise SystemExit(main())
