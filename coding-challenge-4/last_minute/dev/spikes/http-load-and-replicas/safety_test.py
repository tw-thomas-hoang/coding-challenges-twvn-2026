#!/usr/bin/env python3
"""Focused safety checks. Run from any directory with python3 safety_test.py."""
import contextlib
import http.server
import json
import os
from pathlib import Path
import subprocess
import tempfile
import threading
import unittest

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
SPIKE = 'dev/spikes/http-load-and-replicas'


def shell(code, **kwargs):
    return subprocess.run(['/bin/bash', '-eu', '-o', 'pipefail', '-c', code],
                          cwd=ROOT, text=True, capture_output=True, timeout=10, **kwargs)


@contextlib.contextmanager
def replica(status=200, body=None):
    class Handler(http.server.BaseHTTPRequestHandler):
        def do_GET(self):
            metrics = {'routes': {}, 'hubs': {}, 'interval_ms': 1000}
            payload = metrics if self.path == '/metrics' else body
            self.send_response(200 if self.path == '/metrics' else status)
            self.end_headers()
            self.wfile.write(json.dumps(payload).encode())
        def log_message(self, *args):
            pass
    server = http.server.ThreadingHTTPServer(('127.0.0.1', 0), Handler)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    try:
        yield f'http://127.0.0.1:{server.server_port}'
    finally:
        server.shutdown()
        server.server_close()
        thread.join()


class Safety(unittest.TestCase):
    def test_occupied_listener_survives_both_launchers_and_cleanup(self):
        with replica() as url, tempfile.TemporaryDirectory() as tmp:
            port = url.rsplit(':', 1)[1]
            result = shell(f'''mise() {{ printf /bin/false; }}
source {SPIKE}/lib.sh
if start_server {port} {tmp}/server.log; then exit 9; fi
stop_servers
curl -fs {url}/metrics''')
            self.assertEqual(result.returncode, 0, result.stderr)
            result = shell(f'PORT={port} BENCH_WORK={tmp} /bin/bash {SPIKE}/generators/run.sh')
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('already occupied', result.stderr)
            self.assertEqual(shell(f'curl -fs {url}/metrics').returncode, 0)

    def test_owned_descendants_stopped_unrelated_signal_refused(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = shell(f'''source {SPIKE}/process.sh
sleep 30 & unrelated=$!
trap 'kill "$unrelated" 2>/dev/null || true' EXIT
if signal_owned 0 "$PPID" "$PPID"; then exit 7; fi
if signal_owned 0 "$$" "$$"; then exit 7; fi
/bin/bash -c 'sleep 30 & echo $! > "{tmp}/child"; wait' & root=$!
while [[ ! -f {tmp}/child ]]; do :; done
child=$(cat {tmp}/child)
if signal_owned STOP "$unrelated" "$root"; then exit 8; fi
stop_owned_tree "$root"
wait "$root" 2>/dev/null || true
kill -0 "$unrelated"
if ps -o stat= -p "$child" | grep -qv Z; then exit 9; fi''')
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_failed_launch_fails_readiness(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = shell(f'''mise() {{ if [[ $1 == -C ]]; then printf /bin/false; else return 17; fi; }}
source {SPIKE}/lib.sh
trap stop_servers EXIT
start_server 0 {tmp}/server.log
wait_health http://127.0.0.1:0''')
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('launch failed', result.stderr)

    def test_failed_k6_removes_stale_summary_without_appending(self):
        with tempfile.TemporaryDirectory() as tmp:
            result = shell(f'''mise() {{ printf /bin/false; }}
source {SPIKE}/lib.sh
port_pid() {{ echo $$; }}
cpu_s() {{ echo 0; }}
curl() {{ return 0; }}
INPUTS={tmp}
echo stale > {tmp}/summary.json
echo prior > {tmp}/results
if step '{{}}' http://unused 1 0 day {tmp}/summary.json {tmp}/results http://unused:1; then exit 8; fi
[[ ! -e {tmp}/summary.json ]]
[[ $(cat {tmp}/results) == prior ]]''')
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_generator_failed_launch(self):
        with tempfile.TemporaryDirectory() as tmp:
            tools = Path(tmp) / 'bin'
            tools.mkdir()
            scripts = {
                'mise': '#!/bin/bash\nif [[ $1 == exec ]]; then exit 17; fi\nfor arg; do :; done\nprintf "%s/%s\\n" "$(dirname "$0")" "$arg"\n',
                'k6': '#!/bin/bash\necho k6\n',
                'java': '#!/bin/bash\necho java >&2\n',
                'mvn': '#!/bin/bash\nfor arg; do case $arg in -Dmdep.outputFile=*) touch "${arg#*=}";; esac; done\necho Maven\n',
            }
            for name, text in scripts.items():
                path = tools / name
                path.write_text(text)
                path.chmod(0o755)
            result = shell(f'/bin/bash {SPIKE}/generators/run.sh',
                           env={**os.environ, 'PATH': f'{tools}:{os.environ["PATH"]}',
                                'PORT': '0', 'BENCH_WORK': tmp})
            self.assertNotEqual(result.returncode, 0)
            self.assertIn('server launch failed', result.stderr)

    def test_generated_balancers_bind_loopback(self):
        with tempfile.TemporaryDirectory() as tmp:
            model = Path(tmp) / 'model.json'
            capacity = Path(tmp) / 'capacity.json'
            model.write_text('{"hubs":[],"quote_samples":[]}')
            capacity.write_text('[{"truck_kg_per_day":{"h":100}}]')
            result = subprocess.run(['mise', 'exec', '--', 'bb', str(HERE / 'prepare.clj'),
                                     str(model), str(capacity), tmp],
                                    cwd=ROOT, text=True, capture_output=True, timeout=20)
            self.assertEqual(result.returncode, 0, result.stderr)
            for policy in ['hub', 'random']:
                config = (Path(tmp) / f'Caddyfile-1-{policy}').read_text()
                self.assertIn('http://127.0.0.1:19290 {', config)
                self.assertIn('bind 127.0.0.1', config)

    def test_bash32_random_launch_empty_flags(self):
        with tempfile.TemporaryDirectory() as tmp:
            target = Path(tmp) / SPIKE
            target.mkdir(parents=True)
            (target / 'lib.sh').write_text('start_server() { [[ $# == 2 ]] || exit 9; echo launched; }\nwait_health() { return 7; }\nstop_servers() { :; }\n')
            result = subprocess.run(['/bin/bash', str(HERE / 'replicas.sh')], cwd=tmp,
                                    env={**os.environ, 'NS': '1', 'POLICIES': 'random', 'INPUTS': tmp, 'OUT': tmp},
                                    text=True, capture_output=True, timeout=10)
            self.assertEqual(result.returncode, 7, result.stderr)
            self.assertIn('launched', result.stdout)

    def test_report_baselines_and_arrival_denominator(self):
        for rows in [
            [{'n': 2, 'iterations': 1000, 'dropped': 0}],
            [{'n': 1, 'iterations': 0, 'dropped': 1000}],
            [{'n': 1, 'iterations': 980, 'dropped': 20, 'http_reqs': 1960}],
            [{'n': 1, 'iterations': 1000, 'dropped': 0, 'http_rps': 0}],
        ]:
            with self.subTest(rows=rows), tempfile.TemporaryDirectory() as tmp:
                path = Path(tmp) / 'results.jsonl'
                path.write_text('\n'.join(json.dumps({'phase': 'ladder', 'policy': 'random', 'http_rps': 100,
                                                       'invariant': {'ok': True}, **row}) for row in rows))
                result = subprocess.run(['mise', 'exec', '--', 'bb', str(HERE / 'report.clj'), str(path)],
                                        cwd=ROOT, text=True, capture_output=True, timeout=20)
                self.assertEqual(result.returncode, 0, result.stderr)
                self.assertIn('## ladder', result.stdout)
                self.assertIn('no positive usable N=1 baseline', result.stdout)

    def test_replica_response_matrix(self):
        success = {'effective_capacity_g': 100, 'confirmed_g': 40}
        other = {'error': 'hub_not_owned'}
        cases = [
            ('random', [(200, success), (200, success)], 2, True),
            ('random', [(200, success), (200, {'effective_capacity_g': 100, 'confirmed_g': 80})], 2, False),
            ('random', [(200, success), (500, {})], 2, False),
            ('random', [(200, success), (421, other)], 2, False),
            ('random', [(200, success)], 2, False),
            ('hub', [(200, success), (421, other)], 2, True),
            ('hub', [(200, success), (200, success)], 2, False),
            ('hub', [(421, other), (421, other)], 2, False),
            ('hub', [(200, success), (500, {})], 2, False),
            ('hub', [(200, success), (421, {'error': 'different'})], 2, False),
            ('random', [(500, {}), (500, {})], 2, False),
            ('random', [(200, success), (200, {'effective_capacity_g': 100})], 2, False),
        ]
        for policy, responses, n, expected in cases:
            with self.subTest(policy=policy, responses=responses), tempfile.TemporaryDirectory() as tmp, contextlib.ExitStack() as stack:
                urls = [stack.enter_context(replica(status, body)) for status, body in responses]
                summary = Path(tmp) / 'summary.json'
                hubs = Path(tmp) / 'hubs.json'
                summary.write_text(json.dumps({'metrics': {'iterations': {'values': {'count': 980}}}}))
                hubs.write_text(json.dumps({'hubs': [{'vehicle': 'truck', 'hub': 'h', 'route_key': 'truck-h', 'capacity_g': 100}]}))
                result = subprocess.run(['mise', 'exec', '--', 'bb', str(HERE / 'check.clj'),
                                         json.dumps({'policy': policy, 'n': n}), str(summary), str(hubs), '2025-01-01', *urls],
                                        cwd=ROOT, text=True, capture_output=True, timeout=20)
                self.assertEqual(result.returncode, 0, result.stderr)
                row = json.loads(result.stdout)
                self.assertEqual(row['invariant']['ok'], expected)
                self.assertEqual(row['iterations'], 980)


if __name__ == '__main__':
    unittest.main()
