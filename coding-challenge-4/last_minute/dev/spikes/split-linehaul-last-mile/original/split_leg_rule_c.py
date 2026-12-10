import gzip, json, csv, math, heapq, hashlib
from collections import defaultdict
from datetime import date

DATA_DIR = "coding-challenges-twvn-2026/coding-challenge-4/load/data"
ORDERS_GZ = "coding-challenges-twvn-2026/coding-challenge-4/load/orders-1m.jsonl.gz"

with open(f"{DATA_DIR}/fees.json") as f: fees = json.load(f)
with open(f"{DATA_DIR}/roads.json") as f: roads_cfg = json.load(f)
with open(f"{DATA_DIR}/capacity.json") as f: cap_boards = json.load(f)
with open(f"{DATA_DIR}/regions.json") as f: regions = json.load(f)

import unicodedata, re
PREFIXES = ["tỉnh", "thành phố", "tp", "quận", "q", "huyện", "h", "thị xã", "tx", "phường", "p", "xã", "x", "thị trấn", "tt"]
def norm(s):
    s = unicodedata.normalize("NFC", s).strip()
    s = re.sub(r"\s+", " ", s).lower()
    for p in PREFIXES:
        m = re.match(rf"^{re.escape(p)}(?:\.|\s)+(.+)$", s)
        if m: return m.group(1).strip()
    return s

old_map, new_map = {}, {}
with open(f"{DATA_DIR}/mapping.csv") as f:
    for row in csv.DictReader(f):
        old_map[(norm(row["old_province"]), norm(row["old_district"]), norm(row["old_ward"]))] = (row["new_province"], row["new_ward"], row["old_province"])
        new_map[(norm(row["new_province"]), norm(row["new_ward"]))] = (row["new_province"], row["new_ward"], row["old_province"])

adj = defaultdict(list)
for r in roads_cfg["roads"]:
    adj[r["from"]].append((r["to"], r["km"]))
    adj[r["to"]].append((r["from"], r["km"]))

dist_cache = {}
def shortest_km(a, b):
    if a == b: return 0
    key = (a, b) if a < b else (b, a)
    if key in dist_cache: return dist_cache[key]
    pq, seen = [(0, a)], {}
    while pq:
        d, u = heapq.heappop(pq)
        if u in seen: continue
        seen[u] = d
        if u == b:
            dist_cache[key] = d
            return d
        for v, w in adj[u]:
            if v not in seen: heapq.heappush(pq, (d + w, v))
    dist_cache[key] = None
    return None

def resolve_addr(a):
    p, d, w = norm(a["province"]), a.get("district"), a.get("ward")
    return old_map.get((p, norm(d), norm(w or ""))) if d else new_map.get((p, norm(w or "")))

cap_post = cap_boards[-1]
moto_cap_g = {k: v * 1000 for k, v in cap_post["motorbike_kg_per_day"].items()}
truck_cap_g = {k: v * 1000 for k, v in cap_post["truck_kg_per_day"].items()}
ALLEY_RATE = {"Hồ Chí Minh": 0.530, "Hà Nội": 0.322}

def det_u(oid, salt):
    return int.from_bytes(hashlib.blake2b(f"{salt}:{oid}".encode(), digest_size=4).digest(), "big") / (2**32)

def alloc_day(used, key, start_d, w, cap):
    d = start_d
    while used[(key, d)] + w > cap:
        d += 1
    used[(key, d)] += w
    return d

seen_ids = set()
origin_used = defaultdict(int)
dest_shared_C = defaultdict(int)
dest_ded_C = defaultdict(int)
# Also test a right-sized dedicated destination pool: 7-day drain cap (total dest truck kg / 7)
# From previous run: HN 307907.5/7=44000, HCMC 495591.1/7=71000, DN 444722.0/7=64000, DNai 333115.5/7=48000
rightsized_cap_g = {"Hà Nội": 44000000, "Hồ Chí Minh": 71000000, "Đà Nẵng": 64000000, "Đồng Nai": 48000000}
dest_rightsized_A = defaultdict(int)

slips_C_shared, slips_C_ded, slips_A_right = [], [], []
max_C_shared, max_C_ded, max_A_right = defaultdict(int), defaultdict(int), defaultdict(int)
base_date = date(2025, 11, 11)

with gzip.open(ORDERS_GZ, "rt") as f:
    for line in f:
        o = json.loads(line)
        oid = o["order_id"]
        if oid in seen_ids: continue
        seen_ids.add(oid)
        w = o.get("weight_g")
        if not isinstance(w, int) or isinstance(w, bool) or w <= 0: continue
        dims = [o.get("length_cm"), o.get("width_cm"), o.get("height_cm")]
        vol_g = 0
        if any(x is not None for x in dims):
            if not all(isinstance(x, int) and not isinstance(x, bool) and x > 0 for x in dims): continue
            vol_g = math.ceil((dims[0]*dims[1]*dims[2])/5)
        cg = max(w, vol_g)
        rf, rt = resolve_addr(o["from"]), resolve_addr(o["to"])
        if rf is None or rt is None: continue
        fn_prov, fn_ward, fo_prov = rf
        tn_prov, tn_ward, to_prov = rt
        km = shortest_km(fo_prov, to_prov)
        if km is None: continue
        if fn_prov == tn_prov: lane = "LOCAL" if fn_ward == tn_ward else "SAME_PROVINCE"
        elif regions[fo_prov] == regions[to_prov]: lane = "SAME_REGION"
        else: lane = "CROSS_REGION"
        veh = "motorbike" if km <= roads_cfg["motorbike_max_km"] else "truck"
        hub = fn_prov if veh == "motorbike" else regions[fo_prov]
        cap_g = moto_cap_g[hub] if veh == "motorbike" else truck_cap_g[hub]
        if cg > cap_g: continue
        start_d = (date.fromisoformat(o["created_at"]) - base_date).days
        p_day = alloc_day(origin_used, (veh, hub), start_d, cg, cap_g)
        if veh == "motorbike":
            alloc_day(dest_shared_C, fn_prov, start_d, cg, moto_cap_g[fn_prov])
        else:
            linehaul_days = fees["lanes"][lane]["transit_days"] + (km // roads_cfg["extra_day_km"])
            arr_day = p_day + linehaul_days
            # Right-sized Rule A (+1 day transfer added to arr_day doesn't change relative slip, so test at arr_day + 1)
            d_r = alloc_day(dest_rightsized_A, tn_prov, arr_day + 1, cg, rightsized_cap_g[tn_prov])
            sl_r = d_r - (arr_day + 1)
            slips_A_right.append(sl_r)
            if sl_r > max_A_right[tn_prov]: max_A_right[tn_prov] = sl_r

            in_alley = det_u(oid, "alley") < ALLEY_RATE.get(tn_prov, 0.300)
            in_ban = (tn_prov in ("Hà Nội", "Hồ Chí Minh")) and (det_u(oid, "ban") < 0.356)
            if in_alley or in_ban:
                d_s = alloc_day(dest_shared_C, tn_prov, arr_day, cg, moto_cap_g[tn_prov])
                sl = d_s - arr_day
                slips_C_shared.append(sl)
                if sl > max_C_shared[tn_prov]: max_C_shared[tn_prov] = sl

                d_d = alloc_day(dest_ded_C, tn_prov, arr_day, cg, moto_cap_g[tn_prov])
                sl2 = d_d - arr_day
                slips_C_ded.append(sl2)
                if sl2 > max_C_ded[tn_prov]: max_C_ded[tn_prov] = sl2

def pcts(arr):
    s = sorted(arr)
    n = len(s)
    return f"n={n}, mean={sum(s)/n:.2f}, p50={s[int(0.5*n)]}, p90={s[int(0.9*n)]}, p99={s[int(0.99*n)]}, max={s[-1]}"

print("Rule C dest slip (shared moto):    ", pcts(slips_C_shared), "| max:", dict(max_C_shared))
print("Rule C dest slip (dedicated cap):  ", pcts(slips_C_ded), "| max:", dict(max_C_ded))
print("Rule A dest slip (right-sized 7d): ", pcts(slips_A_right), "| max:", dict(max_A_right))
