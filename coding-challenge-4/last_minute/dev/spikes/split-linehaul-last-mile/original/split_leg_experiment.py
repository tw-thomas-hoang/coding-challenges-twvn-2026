import gzip, json, csv, math, heapq, hashlib, os
from collections import Counter, defaultdict
from datetime import date, timedelta

DATA_DIR = "coding-challenges-twvn-2026/coding-challenge-4/load/data"
ORDERS_GZ = "coding-challenges-twvn-2026/coding-challenge-4/load/orders-1m.jsonl.gz"

with open(f"{DATA_DIR}/fees.json") as f:
    fees = json.load(f)
with open(f"{DATA_DIR}/roads.json") as f:
    roads_cfg = json.load(f)
with open(f"{DATA_DIR}/capacity.json") as f:
    cap_boards = json.load(f)
with open(f"{DATA_DIR}/regions.json") as f:
    regions = json.load(f)
with open(f"{DATA_DIR}/provinces.json") as f:
    provinces = set(json.load(f))

import unicodedata, re
PREFIXES = ["tỉnh", "thành phố", "tp", "quận", "q", "huyện", "h", "thị xã", "tx", "phường", "p", "xã", "x", "thị trấn", "tt"]
def norm(s):
    s = unicodedata.normalize("NFC", s).strip()
    s = re.sub(r"\s+", " ", s).lower()
    for p in PREFIXES:
        m = re.match(rf"^{re.escape(p)}(?:\.|\s)+(.+)$", s)
        if m:
            return m.group(1).strip()
    return s

old_map = {}
new_map = {}
with open(f"{DATA_DIR}/mapping.csv") as f:
    for row in csv.DictReader(f):
        op, od, ow = norm(row["old_province"]), norm(row["old_district"]), norm(row["old_ward"])
        np_, nw = norm(row["new_province"]), norm(row["new_ward"])
        old_map[(op, od, ow)] = (row["new_province"], row["new_ward"], row["old_province"])
        new_map[(np_, nw)] = (row["new_province"], row["new_ward"], row["old_province"])

# Shortest path on roads.json
adj = defaultdict(list)
for r in roads_cfg["roads"]:
    adj[r["from"]].append((r["to"], r["km"]))
    adj[r["to"]].append((r["from"], r["km"]))

dist_cache = {}
def shortest_km(a, b):
    if a == b:
        return 0
    key = (a, b) if a < b else (b, a)
    if key in dist_cache:
        return dist_cache[key]
    pq = [(0, a)]
    seen = {}
    while pq:
        d, u = heapq.heappop(pq)
        if u in seen:
            continue
        seen[u] = d
        if u == b:
            dist_cache[key] = d
            return d
        for v, w in adj[u]:
            if v not in seen:
                heapq.heappush(pq, (d + w, v))
    dist_cache[key] = None
    return None

def resolve_addr(a):
    p = norm(a["province"])
    d = a.get("district")
    w = a.get("ward")
    if d:
        res = old_map.get((p, norm(d), norm(w or "")))
    else:
        res = new_map.get((p, norm(w or "")))
    return res  # (new_prov, new_ward, old_prov)

# Post-merger capacity board (2025-07-01)
cap_post = cap_boards[-1]
moto_cap_g = {k: v * 1000 for k, v in cap_post["motorbike_kg_per_day"].items()}
truck_cap_g = {k: v * 1000 for k, v in cap_post["truck_kg_per_day"].items()}

# Alley probabilities from geography.md (Exp 1) and vehicle-fit.md (Exp 6)
ALLEY_RATE = {
    "Hồ Chí Minh": 0.530,
    "Hà Nội": 0.322,
}
DEFAULT_ALLEY_RATE = 0.300

def deterministic_u(order_id, salt):
    h = hashlib.blake2b(f"{salt}:{order_id}".encode(), digest_size=4).digest()
    return int.from_bytes(h, "big") / (2**32)

seen_ids = set()
total_lines = 0
dups = 0
rejected = 0
valid = 0

dates = Counter()
lanes = Counter()
vehicles = Counter()
orig_hubs = Counter()
dest_provs_truck = Counter()
dest_kg_truck = Counter()
orig_kg_moto = Counter()
weights_g = []
over_20kg = 0
over_30kg = 0
over_50kg = 0
over_dims = 0
has_dims = 0

# Rule candidate counts (for valid unique orders)
truck_orders = 0
split_A_all_truck = 0
split_B_alley = 0
split_C_alley_or_ban = 0
heavy_in_alley_20 = 0

# Origin dispatch simulation (baseline)
origin_used = defaultdict(int)  # (slot, hub, day_idx) -> grams
origin_next_day = defaultdict(int)  # (slot, hub) -> min day_idx with room (approx)

# Destination motorbike hub simulation (for Rule A and Rule B)
# Two modes: shared with origin motorbike pool, vs dedicated dest pool (same cap as origin moto hub)
dest_used_shared_A = defaultdict(int)
dest_used_shared_B = defaultdict(int)
dest_used_ded_A = defaultdict(int)
dest_used_ded_B = defaultdict(int)

base_date = date(2025, 11, 11)
def alloc_day(used_map, key_prefix, start_day, w_g, cap_g):
    d = start_day
    while used_map[(key_prefix, d)] + w_g > cap_g:
        d += 1
    used_map[(key_prefix, d)] += w_g
    return d

baseline_pickup_slips = []
dest_slip_shared_A = []
dest_slip_shared_B = []
dest_slip_ded_A = []
dest_slip_ded_B = []

# Track per-hub max days slipped
hub_max_slip_shared_A = defaultdict(int)
hub_max_slip_shared_B = defaultdict(int)
hub_max_slip_ded_A = defaultdict(int)
hub_max_slip_ded_B = defaultdict(int)

# Keep track of first 100k or full 1M? Full 1M is fast in Python (~6-8s)!
with gzip.open(ORDERS_GZ, "rt") as f:
    for line in f:
        total_lines += 1
        o = json.loads(line)
        oid = o["order_id"]
        if oid in seen_ids:
            dups += 1
            continue
        seen_ids.add(oid)

        w = o.get("weight_g")
        if not isinstance(w, int) or isinstance(w, bool) or w <= 0:
            rejected += 1
            continue
        dims = [o.get("length_cm"), o.get("width_cm"), o.get("height_cm")]
        vol_g = 0
        dims_ok = True
        if any(x is not None for x in dims):
            if not all(isinstance(x, int) and not isinstance(x, bool) and x > 0 for x in dims):
                rejected += 1
                continue
            has_dims += 1
            vol_g = math.ceil((dims[0] * dims[1] * dims[2]) / 5)
            sdims = sorted(dims)
            if sdims[0] > 40 or sdims[1] > 50 or sdims[2] > 50:
                over_dims += 1
                dims_ok = False
        cg = max(w, vol_g)

        rf = resolve_addr(o["from"])
        rt = resolve_addr(o["to"])
        if rf is None or rt is None:
            rejected += 1
            continue
        fn_prov, fn_ward, fo_prov = rf
        tn_prov, tn_ward, to_prov = rt
        km = shortest_km(fo_prov, to_prov)
        if km is None:
            rejected += 1
            continue

        # Lane
        if fn_prov == tn_prov:
            lane = "LOCAL" if fn_ward == tn_ward else "SAME_PROVINCE"
        elif regions[fo_prov] == regions[to_prov]:
            lane = "SAME_REGION"
        else:
            lane = "CROSS_REGION"

        veh = "motorbike" if km <= roads_cfg["motorbike_max_km"] else "truck"
        hub = fn_prov if veh == "motorbike" else regions[fo_prov]
        cap_g = moto_cap_g[hub] if veh == "motorbike" else truck_cap_g[hub]
        if cg > cap_g:
            rejected += 1
            continue

        valid += 1
        dates[o["created_at"]] += 1
        lanes[lane] += 1
        vehicles[veh] += 1
        orig_hubs[(veh, hub)] += 1
        if valid <= 200000:
            weights_g.append(cg)
        if cg > 20000:
            over_20kg += 1
        if cg > 30000:
            over_30kg += 1
        if cg > 50000:
            over_50kg += 1

        # Origin pickup allocation
        o_date = date.fromisoformat(o["created_at"])
        start_d = (o_date - base_date).days
        p_day = alloc_day(origin_used, (veh, hub), start_d, cg, cap_g)
        baseline_pickup_slips.append(p_day - start_d)

        # If motorbike order, it also uses origin province's motorbike hub in shared pools
        if veh == "motorbike":
            orig_kg_moto[fn_prov] += cg / 1000.0
            alloc_day(dest_used_shared_A, fn_prov, start_d, cg, moto_cap_g[fn_prov])
            alloc_day(dest_used_shared_B, fn_prov, start_d, cg, moto_cap_g[fn_prov])
        else:
            truck_orders += 1
            dest_provs_truck[tn_prov] += 1
            dest_kg_truck[tn_prov] += cg / 1000.0

            bike_fit = (cg <= 20000) and dims_ok
            in_alley = deterministic_u(oid, "alley") < ALLEY_RATE.get(tn_prov, DEFAULT_ALLEY_RATE)
            # Peak ban hours: 6.5h out of 12h daytime delivery window (~54% of daytime) x 66% inner-ring ban hit (~35.6% for HN/HCMC)
            in_ban = (tn_prov in ("Hà Nội", "Hồ Chí Minh")) and (deterministic_u(oid, "ban") < 0.356)

            if not bike_fit and in_alley:
                heavy_in_alley_20 += 1

            linehaul_days = fees["lanes"][lane]["transit_days"] + (km // roads_cfg["extra_day_km"])
            # Arrival at destination hub = p_day + linehaul_days (assuming +0d or +1d transfer; we track extra slip beyond arrival_day)
            arr_day = p_day + linehaul_days

            if bike_fit:
                split_A_all_truck += 1
                d_cap = moto_cap_g.get(tn_prov)
                if d_cap:
                    d_sA = alloc_day(dest_used_shared_A, tn_prov, arr_day, cg, d_cap)
                    sl = d_sA - arr_day
                    dest_slip_shared_A.append(sl)
                    if sl > hub_max_slip_shared_A[tn_prov]:
                        hub_max_slip_shared_A[tn_prov] = sl

                    d_dA = alloc_day(dest_used_ded_A, tn_prov, arr_day, cg, d_cap)
                    sl2 = d_dA - arr_day
                    dest_slip_ded_A.append(sl2)
                    if sl2 > hub_max_slip_ded_A[tn_prov]:
                        hub_max_slip_ded_A[tn_prov] = sl2

                if in_alley:
                    split_B_alley += 1
                    if d_cap:
                        d_sB = alloc_day(dest_used_shared_B, tn_prov, arr_day, cg, d_cap)
                        sl = d_sB - arr_day
                        dest_slip_shared_B.append(sl)
                        if sl > hub_max_slip_shared_B[tn_prov]:
                            hub_max_slip_shared_B[tn_prov] = sl

                        d_dB = alloc_day(dest_used_ded_B, tn_prov, arr_day, cg, d_cap)
                        sl2 = d_dB - arr_day
                        dest_slip_ded_B.append(sl2)
                        if sl2 > hub_max_slip_ded_B[tn_prov]:
                            hub_max_slip_ded_B[tn_prov] = sl2

                if in_alley or in_ban:
                    split_C_alley_or_ban += 1

def pcts(arr):
    if not arr:
        return "empty"
    s = sorted(arr)
    n = len(s)
    return f"n={n}, mean={sum(s)/n:.2f}, p50={s[int(0.5*n)]}, p90={s[int(0.9*n)]}, p99={s[int(0.99*n)]}, max={s[-1]}"

print(f"Total lines: {total_lines}, Unique valid: {valid}, Dups: {dups}, Rejected: {rejected}")
print(f"Dates: {dict(dates)}")
print(f"Lanes: {dict(lanes)}")
print(f"Vehicles: {dict(vehicles)}")
print(f"Weights (first 200k): {pcts(weights_g)}")
print(f"Over 20kg: {over_20kg}, Over 30kg: {over_30kg}, Over 50kg: {over_50kg}, Has dims: {has_dims}, Over 50x40x50cm: {over_dims}")
print(f"Truck orders: {truck_orders} ({100*truck_orders/valid:.2f}% of valid)")
print(f"Rule A (all truck + bike-fit): {split_A_all_truck} ({100*split_A_all_truck/valid:.2f}% of valid)")
print(f"Rule B (truck + bike-fit + seeded alley): {split_B_alley} ({100*split_B_alley/valid:.2f}% of valid)")
print(f"Rule C (truck + bike-fit + alley or peak ban): {split_C_alley_or_ban} ({100*split_C_alley_or_ban/valid:.2f}% of valid)")
print(f"Heavy (>20kg or over-dims) in alley: {heavy_in_alley_20}")
print("\nOrigin motorbike kg vs Dest inbound truck kg per province:")
for p in sorted(moto_cap_g.keys()):
    print(f"  {p:15s}: daily_cap={moto_cap_g[p]/1000:8.0f} kg | orig_moto={orig_kg_moto[p]:10.1f} kg | dest_truck={dest_kg_truck[p]:10.1f} kg (orders={dest_provs_truck[p]})")
print("\nSlips (days):")
print(f"  Baseline origin pickup slip:       {pcts(baseline_pickup_slips)}")
print(f"  Rule A dest slip (shared moto):    {pcts(dest_slip_shared_A)} | max per hub: {dict(hub_max_slip_shared_A)}")
print(f"  Rule A dest slip (dedicated cap):  {pcts(dest_slip_ded_A)} | max per hub: {dict(hub_max_slip_ded_A)}")
print(f"  Rule B dest slip (shared moto):    {pcts(dest_slip_shared_B)} | max per hub: {dict(hub_max_slip_shared_B)}")
print(f"  Rule B dest slip (dedicated cap):  {pcts(dest_slip_ded_B)} | max per hub: {dict(hub_max_slip_ded_B)}")
