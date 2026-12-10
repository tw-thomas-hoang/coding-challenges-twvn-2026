#!/usr/bin/env python3
"""Summarize CPU and allocation shares from `jfr print --json` output."""
import json, subprocess, sys
from collections import defaultdict

BUCKETS = [
    ("Runtime :pre/:post assertions", ["AssertionError", "assert_fn"]),
    ("Malli (startup guard)", ["malli."]),
    ("clojure.java-time / dates", ["java_time.", "java/time/LocalDate"]),
    ("Unit records and HubKey.seq", ["WeightGrams", "MoneyVnd", "DistanceKm", "HubKey", "mapEquals"]),
    ("Store protocols", ["CapacityStore", "DedupStore", "stores$"]),
    ("Multimethods", ["MultiFn"]),
    ("JSON I/O (jsonista / Jackson)", ["jsonista", "fasterxml/jackson"]),
    ("Normalize and parse-order", ["normalize", "parse_order"]),
    ("Pricing math", ["pricing$"]),
    ("Dispatch loop", ["dispatch$"]),
    ("Railway stages and evaluation maps", ["railway_pipe", "evaluate_order"]),
]

def bucket(frames):
    names = [f.get("method", {}).get("type", {}).get("name", "") + "." + f.get("method", {}).get("name", "") for f in frames]
    joined = "\n".join(names)
    for label, pats in BUCKETS:
        if any(p in joined for p in pats):
            return label
    return "Other / JVM"

def main():
    jfr_path = sys.argv[1]
    raw = subprocess.check_output(
        ["jfr", "print", "--json", "--stack-depth", "64",
         "--events", "jdk.ExecutionSample,jdk.ObjectAllocationSample", jfr_path],
        text=True,
    )
    events = json.loads(raw)["recording"]["events"]
    cpu, alloc = defaultdict(int), defaultdict(int)
    for ev in events:
        t = ev["type"]
        frames = (ev["values"].get("stackTrace") or {}).get("frames", [])
        b = bucket(frames)
        if t == "jdk.ExecutionSample":
            cpu[b] += 1
        elif t == "jdk.ObjectAllocationSample":
            alloc[b] += int(ev["values"].get("weight", 0))
    tot_cpu = max(sum(cpu.values()), 1)
    tot_alloc = max(sum(alloc.values()), 1)
    print(f"CPU samples: {tot_cpu} | Weighted alloc: {tot_alloc/1e6:.1f} MB")
    for label, _ in BUCKETS + [("Other / JVM", [])]:
        print(f"  {label:38s} CPU {100*cpu[label]/tot_cpu:5.1f}%  Alloc {100*alloc[label]/tot_alloc:5.1f}% ({alloc[label]/1e6:7.1f} MB)")

if __name__ == "__main__":
    main()
