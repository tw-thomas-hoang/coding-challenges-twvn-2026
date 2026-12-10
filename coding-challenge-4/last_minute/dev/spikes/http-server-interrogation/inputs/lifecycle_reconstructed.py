#!/usr/bin/env python3
"""Reconstructed probes, not original evidence. Only targets IPv4 loopback.

P=<port> python3 lifecycle_reconstructed.py <scenario>
No OOM payload or long stall is available. Every socket closes on exit.
"""
import argparse
import json
import os
import socket
import time
import urllib.parse

PORT = int(os.environ.get("P", "18080"))
STATE = ("/hub-state?vehicle=motorbike&hub=Qu%E1%BA%A3ng%20Nam"
         "&day=2025-06-30&now_epoch_s=1751241602")


def request(path, body=b"", content_type="application/json", method="POST"):
    return (f"{method} {path} HTTP/1.1\r\nHost: 127.0.0.1\r\n"
            f"Content-Type: {content_type}\r\nContent-Length: {len(body)}\r\n"
            "Connection: close\r\n\r\n").encode("ascii") + body


def exchange(payload, timeout=2):
    start = time.monotonic()
    received = bytearray()
    with socket.create_connection(("127.0.0.1", PORT), timeout=2) as conn:
        conn.settimeout(timeout)
        conn.sendall(payload)
        while True:
            try:
                chunk = conn.recv(65536)
            except socket.timeout:
                print(f"timeout after {time.monotonic() - start:.2f}s; bytes={len(received)}")
                break
            except OSError as error:
                print(f"read error: {error}; bytes={len(received)}")
                break
            if not chunk:
                print(f"EOF after {time.monotonic() - start:.2f}s; bytes={len(received)}")
                break
            received.extend(chunk)
    print(received[:4096].decode("utf-8", errors="replace"))


def hold(hold_id, hub="Quảng Nam", day="2025-06-30"):
    return dict(hold_id=hold_id, account_id=hold_id, vehicle="motorbike", hub=hub,
                day=day, weight_g=1000, now_epoch_s=1751241600)


def encoded(value):
    return json.dumps(value, ensure_ascii=False).encode("utf-8")


def run(scenario):
    if scenario == "error":
        exchange(request("/quote-preview", b'{"created_at":"2025-06-30"}'))
    elif scenario == "body-limit":
        # Bounded substitute for the original 200 MB/500 MB cases.
        body = b" " * (2 * 1024 * 1024) + encoded(hold("recon-body"))
        exchange(request("/holds", body), timeout=5)
    elif scenario == "exceptions":
        exchange(request("/holds", b'{"vehicle":"motorbike",'))
        exchange(request("/hub-state?vehicle=motorbike&hub=Atlantis&day=2025-06-30", method="GET"))
    elif scenario == "pipeline":
        following = request(STATE, method="GET")
        exchange(request("/quote-preview", b'{"created_at":"2025-06-30"}').replace(
            b"Connection: close", b"Connection: keep-alive") + following)
        exchange(request("/holds", b'{"vehicle":"motorbike",').replace(
            b"Connection: close", b"Connection: keep-alive") + following)
        exchange(request("/holds", b'{"vehicle":"bicycle"}').replace(
            b"Connection: close", b"Connection: keep-alive") + following)
    elif scenario == "charset":
        exchange(request("/holds", encoded(hold("recon-text")), "text/plain"))
        # U+0300 is the combining grave used by windows-1258 for Hồ.
        value = hold("recon-1258", hub="Hô\u0300 Chí Minh", day="2025-06-30")
        body = json.dumps(value, ensure_ascii=False).encode("cp1258")
        exchange(request("/holds", body, "application/json; charset=windows-1258"))
        query = urllib.parse.urlencode(dict(vehicle="motorbike", hub="Hồ Chí Minh",
                                           day="2025-06-30", now_epoch_s=1751241602))
        exchange(request("/hub-state?" + query, method="GET"))
        exchange(request("/holds", json.dumps(hold("recon-utf16"), ensure_ascii=False).encode("utf-16"),
                         "application/json; charset=utf-16"))
        exchange(request("/holds", b"\xef\xbb\xbf" + encoded(hold("recon-bom"))))
    elif scenario == "paths":
        exchange(request("/", method="GET"))
        exchange(request(STATE.replace("/hub-state?", "/hub-state-anything/x?"), method="GET"))
    elif scenario == "slow":
        exchange(b"POST /holds HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Length: 100\r\n\r\n{", timeout=2)
    elif scenario == "wildcard-listener":
        # Opt-in OS-specific setup. Run with no historical server on P yet.
        with socket.socket(socket.AF_INET6) as listener:
            listener.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            listener.setsockopt(socket.IPPROTO_IPV6, socket.IPV6_V6ONLY, 0)
            listener.bind(("::", PORT))
            listener.listen(8)
            listener.settimeout(1)
            print(f"Dual-stack wildcard listener on {PORT}. Start historical serve {PORT} now.", flush=True)
            print("Try 127.0.0.1 and [::1]; Ctrl-C stops this listener.", flush=True)
            try:
                while True:
                    try:
                        conn, _ = listener.accept()
                    except socket.timeout:
                        continue
                    with conn:
                        conn.settimeout(1)
                        try:
                            conn.recv(4096)
                            conn.sendall(b"HTTP/1.1 200 OK\r\nContent-Length: 8\r\nConnection: close\r\n\r\nIMPOSTER")
                        except OSError as error:
                            print(f"wildcard connection error: {error}", flush=True)
            except KeyboardInterrupt:
                print("Stopped wildcard listener.", flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("scenario", choices=["error", "body-limit", "exceptions", "pipeline",
                                             "charset", "paths", "slow", "wildcard-listener"])
    run(parser.parse_args().scenario)
