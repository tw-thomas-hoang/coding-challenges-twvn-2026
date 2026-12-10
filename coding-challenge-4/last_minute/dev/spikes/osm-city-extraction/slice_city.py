"""Slice a city road network from the pinned Vietnam extract.

The algorithm is the one in original/slice_hanoi.py and the recalled HCMC command:
keep highway ways with any node inside the box, all nodes of those ways, and
turn-restriction relations that reference a kept way. Only paths and the box are
parameters. Usage: python slice_city.py <hanoi|hcmc> <input.pbf> <new-output.pbf>
"""
import sys
import time
from pathlib import Path

import osmium
from osmium.osm import NODE, RELATION, WAY

BOXES = {  # min_lat, min_lon, max_lat, max_lon
    "hanoi": (21.000, 105.815, 21.045, 105.865),  # original/slice_hanoi.py
    "hcmc": (10.755, 106.670, 10.805, 106.715),   # evidence/route3-session-recall.txt, Command E
}

city, pbf_in, pbf_out = sys.argv[1], Path(sys.argv[2]), Path(sys.argv[3])
if pbf_out.exists():
    sys.exit(f"refusing to overwrite {pbf_out}; choose a new output path")
min_lat, min_lon, max_lat, max_lon = BOXES[city]

t0 = time.perf_counter()
needed_ways, needed_nodes = set(), set()
for w in (osmium.FileProcessor(str(pbf_in))
          .with_locations("flex_mem")
          .with_filter(osmium.filter.EntityFilter(WAY))
          .with_filter(osmium.filter.KeyFilter("highway"))):
    for nd in w.nodes:
        if nd.location.valid() and min_lat <= nd.location.lat <= max_lat and min_lon <= nd.location.lon <= max_lon:
            needed_ways.add(w.id)
            for nd2 in w.nodes:
                needed_nodes.add(nd2.ref)
            break

writer = osmium.SimpleWriter(str(pbf_out))
for obj in osmium.FileProcessor(str(pbf_in)).with_filter(osmium.filter.EntityFilter(NODE)).with_filter(osmium.filter.IdFilter(needed_nodes)):
    writer.add_node(obj)
for obj in osmium.FileProcessor(str(pbf_in)).with_filter(osmium.filter.EntityFilter(WAY)).with_filter(osmium.filter.IdFilter(needed_ways)):
    writer.add_way(obj)
for rel in osmium.FileProcessor(str(pbf_in)).with_filter(osmium.filter.EntityFilter(RELATION)).with_filter(osmium.filter.KeyFilter("type")):
    if rel.tags.get("type") == "restriction":
        if any(m.type == "w" and m.ref in needed_ways for m in rel.members):
            writer.add_relation(rel)
writer.close()
print(f"Sliced {city} -> {pbf_out.name}: {len(needed_nodes):,} nodes, {len(needed_ways):,} ways, "
      f"{pbf_out.stat().st_size/1024/1024:.2f} MB in {time.perf_counter()-t0:.1f}s")
