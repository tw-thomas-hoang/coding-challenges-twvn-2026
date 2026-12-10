#!/usr/bin/env python3
"""Count jdk.VirtualThreadPinned JFR events and report total/max pinned duration."""
import json
import subprocess
import sys


def main():
    jfr_bin = sys.argv[1]
    jfr_file = sys.argv[2]
    raw = subprocess.check_output(
        [jfr_bin, "print", "--json", "--events", "jdk.VirtualThreadPinned", jfr_file],
        text=True,
    )
    events = json.loads(raw)["recording"]["events"]
    durations_ms = []
    for ev in events:
        d = ev.get("values", {}).get("duration", "PT0S")
        # JFR JSON prints ISO-8601 duration like PT0.0021S or numeric seconds
        if isinstance(d, (int, float)):
            durations_ms.append(float(d) * 1000.0)
        elif isinstance(d, str) and d.startswith("PT") and d.endswith("S"):
            durations_ms.append(float(d[2:-1]) * 1000.0)
    n = len(events)
    tot_ms = sum(durations_ms)
    max_ms = max(durations_ms) if durations_ms else 0.0
    print(f"pinned_events={n} total_pinned_ms={tot_ms:.2f} max_pinned_ms={max_ms:.2f}")


if __name__ == "__main__":
    main()
