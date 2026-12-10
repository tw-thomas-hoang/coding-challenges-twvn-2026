import json, os, random, shutil, subprocess

SPIKE = os.path.join(os.environ["TMPDIR"], "cc4-spikes")
REPO_DATA = "../../../../data"
ORACLE = os.path.join(SPIKE, "oracle-work", "oracle.py")
E6_DIR = os.path.join(SPIKE, "e6-data")
os.makedirs(E6_DIR, exist_ok=True)

def prep_dataset(dst, merger_date, roads_date, drop_road_node=None, odd_fees=False):
    if os.path.exists(dst): shutil.rmtree(dst)
    shutil.copytree(REPO_DATA, dst)
    with open(os.path.join(dst, "mapping.csv"), encoding="utf-8") as f:
        mtxt = f.read().replace("2025-07-01", merger_date)
    with open(os.path.join(dst, "mapping.csv"), "w", encoding="utf-8") as f:
        f.write(mtxt)
    with open(os.path.join(dst, "capacity.json"), encoding="utf-8") as f:
        caps = json.load(f)
    caps[1]["effective_from"] = merger_date
    # Add motorbike hubs for all provinces in mapping.csv so generated orders satisfy README data promise
    for b in caps:
        b["motorbike_kg_per_day"].setdefault("Bình Phước", 30)
        b["motorbike_kg_per_day"].setdefault("Kiên Giang", 30)
        b["motorbike_kg_per_day"].setdefault("An Giang", 40)
    with open(os.path.join(dst, "capacity.json"), "w", encoding="utf-8") as f:
        json.dump(caps, f, ensure_ascii=False, indent=2)
    with open(os.path.join(dst, "roads.json"), encoding="utf-8") as f:
        rds = json.load(f)
    rds["effective_from"] = roads_date
    if drop_road_node:
        rds["roads"] = [r for r in rds["roads"] if r["from"] != drop_road_node and r["to"] != drop_road_node]
    with open(os.path.join(dst, "roads.json"), "w", encoding="utf-8") as f:
        json.dump(rds, f, ensure_ascii=False, indent=2)
    if odd_fees:
        with open(os.path.join(dst, "fees.json"), encoding="utf-8") as f:
            fees = json.load(f)
        fees["lanes"]["LOCAL"]["first_block"] = 15111
        fees["lanes"]["SAME_PROVINCE"]["first_block"] = 22333
        fees["surcharge_percent_per_step"] = 4
        fees["cap_percent"] = 12
        with open(os.path.join(dst, "fees.json"), "w", encoding="utf-8") as f:
            json.dump(fees, f, ensure_ascii=False, indent=2)

d0 = os.path.join(E6_DIR, "ds0")
d1 = os.path.join(E6_DIR, "ds1")
d2 = os.path.join(E6_DIR, "ds2")
prep_dataset(d0, "2025-07-01", "2025-09-01")
prep_dataset(d1, "2025-08-01", "2025-10-01", drop_road_node="Đà Nẵng")
prep_dataset(d2, "2025-07-15", "2025-07-20", drop_road_node="Hồ Chí Minh", odd_fees=True)

def gen_orders(seed, dates):
    rng = random.Random(seed)
    old_addrs = [
        {"ward": "Phú Cường", "district": "Thủ Dầu Một", "province": "Bình Dương"},
        {"ward": "P. Bến Nghé", "district": "Q. 1", "province": "TP Hồ Chí Minh"},
        {"ward": "Bến Thành", "district": "q 1", "province": "Hồ Chí Minh"},
        {"ward": "Tân Phong", "district": "Quận 7", "province": "Hồ Chí Minh"},
        {"ward": "Quang Vinh", "district": "Biên Hòa", "province": "Tỉnh Đồng Nai"},
        {"ward": "Hàng Bạc", "district": "Hoàn Kiếm", "province": "TP. Hà Nội"},
        {"ward": "Thạch Thang", "district": "Hải Châu", "province": "Đà Nẵng"},
        {"ward": "Minh An", "district": "Hội An", "province": "Quảng Nam"},
        {"ward": "Tân Phú", "district": "Đồng Xoài", "province": "Bình Phước"},
        {"ward": "Dương Đông", "district": "Phú Quốc", "province": "Kiên Giang"},
    ]
    new_addrs = [
        {"ward": "Thủ Dầu Một", "province": "Hồ Chí Minh"},
        {"ward": "Sài Gòn", "province": "TP Hồ Chí Minh"},
        {"ward": "Bến Thành", "province": "Hồ Chí Minh"},
        {"ward": "Tân Hưng", "province": "Hồ Chí Minh"},
        {"ward": "Trấn Biên", "province": "Đồng Nai"},
        {"ward": "Hoàn Kiếm", "province": "Hà Nội"},
        {"ward": "Hải Châu", "province": "Đà Nẵng"},
        {"ward": "Hội An", "province": "Đà Nẵng"},
        {"ward": "Phú Quốc", "province": "An Giang"},
    ]
    bad_addrs = [
        {"ward": "Fake", "district": "Q1", "province": "Atlantis"},
        {"ward": "Fake", "province": "Hồ Chí Minh"},
        {"ward": "Fake", "district": "Quận 1", "province": "Hồ Chí Minh"},
    ]
    pool = old_addrs + new_addrs + bad_addrs
    orders, seen_ids = [], []
    for i in range(300):
        if seen_ids and rng.random() < 0.15:
            oid = rng.choice(seen_ids)
        else:
            oid = f"diff-{seed}-{i:04d}"
            seen_ids.append(oid)
        d = rng.choice(dates)
        fr, to = rng.choice(pool), rng.choice(pool)
        w = rng.choice([500, 1000, 1500.0, 2200, 15000, 25000, 95000, 1.5, "1500", True, None, 0, -10])
        o = {"order_id": oid, "created_at": d, "weight_g": w, "from": fr, "to": to}
        r = rng.random()
        if r < 0.25:
            o["length_cm"] = rng.choice([11, 20.0, 30, 1.5, None])
            o["width_cm"] = rng.choice([11, 20, "10", 0])
            o["height_cm"] = rng.choice([11, 20, True])
        elif r < 0.35:
            o["length_cm"] = 10; o["width_cm"] = None
        orders.append(o)
    return "\n".join(json.dumps(o, ensure_ascii=False) for o in orders) + "\n"

def run_both(label, data_dir, payload):
    p_py = subprocess.run(["python3", ORACLE, data_dir], input=payload, text=True, capture_output=True, check=True)
    jar = os.path.join(SPIKE, "target", "engine.jar")
    java_bin = os.path.join(SPIKE, ".mise/data/installs/java/openjdk-21.0.2/Contents/Home/bin/java")
    p_clj = subprocess.run([java_bin, "-jar", jar, data_dir, "jsonista"], input=payload, text=True, capture_output=True, check=True)
    py_lines = [json.loads(l) for l in p_py.stdout.splitlines() if l.strip()]
    clj_lines = [json.loads(l) for l in p_clj.stdout.splitlines() if l.strip()]
    assert len(py_lines) == len(clj_lines), f"{label}: len mismatch {len(py_lines)} vs {len(clj_lines)}"
    diffs = [(i, a, b) for i, (a, b) in enumerate(zip(py_lines, clj_lines)) if a != b]
    print(f"E6 [{label}]: compared {len(py_lines)} orders -> {len(diffs)} diffs")
    for idx, a, b in diffs[:5]:
        print(f"  DIFF line {idx}:\n    input     : {payload.splitlines()[idx]}\n    oracle(py): {a}\n    spike(clj): {b}")
    return len(diffs)

tot = 0
tot += run_both("ds0 (default dates, 300 orders)", d0,
                gen_orders(1, ["2025-06-20", "2025-06-30", "2025-07-01", "2025-07-07", "2025-08-31", "2025-09-01", "2025-09-08"]))
tot += run_both("ds1 (merger=08-01, roads=10-01, no Da Nang)", d1,
                gen_orders(2, ["2025-06-20", "2025-07-31", "2025-08-01", "2025-09-30", "2025-10-01", "2025-10-05"]))
tot += run_both("ds2 (odd fees, merger=07-15, roads=07-20, no HCM)", d2,
                gen_orders(3, ["2025-06-20", "2025-07-14", "2025-07-15", "2025-07-19", "2025-07-20", "2025-09-08"]))
print(f"E6 TOTAL DIFFS ACROSS 900 ORDERS / 3 DATA FOLDERS: {tot}")
