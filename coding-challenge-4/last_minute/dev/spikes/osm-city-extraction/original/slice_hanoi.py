import os, time
from pathlib import Path
import osmium
from osmium.osm import WAY, NODE, RELATION

BASE = Path(os.environ.get("TMPDIR", "/tmp")) / "cc4-geo-fit"
PBF_IN = BASE / "osm" / "vietnam-latest.osm.pbf"
HN_OUT = BASE / "osm" / "hanoi_center.osm.pbf"
HN_BBOX = (21.000, 105.815, 21.045, 105.865)

t0 = time.perf_counter()
needed_ways = set()
needed_nodes = set()
min_lat, min_lon, max_lat, max_lon = HN_BBOX

for w in (osmium.FileProcessor(str(PBF_IN))
          .with_locations("flex_mem")
          .with_filter(osmium.filter.EntityFilter(WAY))
          .with_filter(osmium.filter.KeyFilter("highway"))):
    for nd in w.nodes:
        if nd.location.valid() and min_lat <= nd.location.lat <= max_lat and min_lon <= nd.location.lon <= max_lon:
            needed_ways.add(w.id)
            for nd2 in w.nodes:
                needed_nodes.add(nd2.ref)
            break

if HN_OUT.exists():
    HN_OUT.unlink()
writer = osmium.SimpleWriter(str(HN_OUT))
for obj in osmium.FileProcessor(str(PBF_IN)).with_filter(osmium.filter.EntityFilter(NODE)).with_filter(osmium.filter.IdFilter(needed_nodes)):
    writer.add_node(obj)
for obj in osmium.FileProcessor(str(PBF_IN)).with_filter(osmium.filter.EntityFilter(WAY)).with_filter(osmium.filter.IdFilter(needed_ways)):
    writer.add_way(obj)
for rel in osmium.FileProcessor(str(PBF_IN)).with_filter(osmium.filter.EntityFilter(RELATION)).with_filter(osmium.filter.KeyFilter("type")):
    if rel.tags.get("type") == "restriction":
        if any(m.type == "w" and m.ref in needed_ways for m in rel.members):
            writer.add_relation(rel)
writer.close()
print(f"Sliced Hanoi -> {HN_OUT.name}: {len(needed_nodes):,} nodes, {len(needed_ways):,} ways, {HN_OUT.stat().st_size/1024/1024:.2f} MB in {time.perf_counter()-t0:.1f}s")
