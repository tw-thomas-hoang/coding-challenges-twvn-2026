#!/usr/bin/env python3
"""Generate seeded, brief-compliant synthetic datasets and order streams for hub-scale, skew, and burst experiments."""
import csv
import json
import os
import random
import sys
from pathlib import Path

SEED = 20251111
N_ORDERS = 100_000
TOTAL_DAILY_CAP_KG = 40_000  # 40,000 kg/day -> ~6 days backlog on 100k orders (~2.5 kg avg)

# 34 post-merger provinces (exact names from coding-challenge-4/data/provinces.json)
NEW_34_PROVINCES = [
    # Nam (9)
    "Hồ Chí Minh", "Đồng Nai", "Tây Ninh", "Cần Thơ", "Vĩnh Long", "Đồng Tháp", "An Giang", "Cà Mau", "Lâm Đồng",
    # Bắc (15)
    "Hà Nội", "Hải Phòng", "Quảng Ninh", "Bắc Ninh", "Hưng Yên", "Ninh Bình", "Phú Thọ", "Thái Nguyên",
    "Lào Cai", "Tuyên Quang", "Lạng Sơn", "Cao Bằng", "Sơn La", "Điện Biên", "Lai Châu",
    # Trung (10)
    "Đà Nẵng", "Huế", "Thanh Hóa", "Nghệ An", "Hà Tĩnh", "Quảng Trị", "Quảng Ngãi", "Gia Lai", "Đắk Lắk", "Khánh Hòa",
]


def load_base(cc4_root: Path):
    data_dir = cc4_root / "data"
    load_data = cc4_root / "load" / "data"
    provinces = json.loads((data_dir / "provinces.json").read_text(encoding="utf-8"))
    regions = json.loads((data_dir / "regions.json").read_text(encoding="utf-8"))
    fees = json.loads((data_dir / "fees.json").read_text(encoding="utf-8"))
    fuel = json.loads((load_data / "fuel-prices.json").read_text(encoding="utf-8"))
    return provinces, regions, fees, fuel


def build_data_folder(out_dir: Path, provinces, regions, fees, fuel, n_moto_hubs: int):
    out_dir.mkdir(parents=True, exist_ok=True)
    # Pick n_moto_hubs active new provinces balanced across regions, always starting with HCM, HN, DN, Dong Nai
    priority = ["Hồ Chí Minh", "Hà Nội", "Đà Nẵng", "Đồng Nai"]
    active_new = priority + [p for p in NEW_34_PROVINCES if p not in priority]
    active_new = active_new[:n_moto_hubs]
    active_set = set(active_new)

    # Map every one of the 63 old provinces to an active new province in the same region
    by_region = {"Bắc": [], "Trung": [], "Nam": []}
    for p in active_new:
        by_region[regions[p]].append(p)

    old_to_new = {}
    for p in provinces:
        if p in active_set:
            old_to_new[p] = p
        else:
            r = regions[p]
            pool = by_region[r]
            old_to_new[p] = pool[provinces.index(p) % len(pool)]

    # mapping.csv: one unique new ward per old province (brief 2.1: new ward name appears once per province,
    # all old wards of a new ward come from one old province)
    mapping_rows = []
    for idx, old_p in enumerate(provinces):
        new_p = old_to_new[old_p]
        mapping_rows.append({
            "old_province": old_p,
            "old_district": f"Quận {idx + 1}",
            "old_ward": f"Phường Cũ {idx + 1}",
            "new_province": new_p,
            "new_ward": f"Phường Mới {idx + 1}",
            "effective_from": "2025-07-01",
        })

    # capacity.json: 2 boards (2025-06-01 has all 63 old provinces; 2025-07-01 has active_new only).
    # Split TOTAL_DAILY_CAP_KG: 70% motorbike hubs (equal share), 30% truck hubs (equal share across 3 regions).
    moto_cap_each = max(100, int((TOTAL_DAILY_CAP_KG * 0.70) // n_moto_hubs))
    truck_cap_each = max(100, int((TOTAL_DAILY_CAP_KG * 0.30) // 3))

    # Pre-merger capacity <= post-merger merged hub capacity (brief 2.1 monotonic promise)
    pre_moto = {p: moto_cap_each for p in provinces}
    post_moto = {p: moto_cap_each for p in active_new}
    truck_caps = {"Bắc": truck_cap_each, "Trung": truck_cap_each, "Nam": truck_cap_each}
    cap_boards = [
        {"effective_from": "2025-06-01", "motorbike_kg_per_day": pre_moto, "truck_kg_per_day": truck_caps},
        {"effective_from": "2025-07-01", "motorbike_kg_per_day": post_moto, "truck_kg_per_day": truck_caps},
    ]

    # roads.json: connected ring + regional hub spokes over all 63 provinces (no duplicate pairs).
    # Every active_new province is connected to at least one neighbor at 25 km (<= 35 km motorbike)
    # and to cross-province / cross-region depots at 120 km - 900 km (truck).
    edges = {}
    def add_edge(a, b, km):
        if a == b:
            return
        k = (a, b) if a < b else (b, a)
        if k not in edges:
            edges[k] = km

    # Connect every province in a ring with 120 km roads so graph is fully connected
    for i in range(len(provinces)):
        add_edge(provinces[i], provinces[(i + 1) % len(provinces)], 120)
    # Add short 25 km roads from each active_new province to itself (0 km already) and one nearby partner if needed
    # Connect regional anchors across regions at 650 km
    add_edge("Hồ Chí Minh", "Đà Nẵng", 850)
    add_edge("Đà Nẵng", "Hà Nội", 760)
    add_edge("Hồ Chí Minh", "Hà Nội", 1630)

    roads_obj = {
        "effective_from": "2025-09-01",
        "motorbike_max_km": 35,
        "extra_day_km": 500,
        "roads": [{"from": a, "to": b, "km": km} for (a, b), km in sorted(edges.items())],
    }

    (out_dir / "provinces.json").write_text(json.dumps(provinces, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "regions.json").write_text(json.dumps(regions, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "fees.json").write_text(json.dumps(fees, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "fuel-prices.json").write_text(json.dumps(fuel, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "capacity.json").write_text(json.dumps(cap_boards, ensure_ascii=False, indent=2), encoding="utf-8")
    (out_dir / "roads.json").write_text(json.dumps(roads_obj, ensure_ascii=False, indent=2), encoding="utf-8")
    with (out_dir / "mapping.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=["old_province", "old_district", "old_ward", "new_province", "new_ward", "effective_from"])
        w.writeheader()
        w.writerows(mapping_rows)

    # Return lookup info for order generation: new_province -> (new_ward, region)
    prov_to_ward = {}
    for r in mapping_rows:
        if r["old_province"] == r["new_province"]:
            prov_to_ward[r["new_province"]] = r["new_ward"]
    return active_new, prov_to_ward


def zipf_weights(n: int, s: float):
    if s == 0.0:
        return [1.0] * n
    return [1.0 / ((i + 1) ** s) for i in range(n)]


def generate_orders(out_file: Path, active_new, prov_to_ward, zipf_s: float, burst_mode: str, seed_offset: int):
    rng = random.Random(SEED + seed_offset)
    weights = zipf_weights(len(active_new), zipf_s)
    # Build cumulative distribution
    total_w = sum(weights)
    cdf = []
    acc = 0.0
    for w in weights:
        acc += w / total_w
        cdf.append(acc)
    cdf[-1] = 1.0

    def pick_prov():
        u = rng.random()
        lo, hi = 0, len(cdf) - 1
        while lo < hi:
            mid = (lo + hi) // 2
            if cdf[mid] < u:
                lo = mid + 1
            else:
                hi = mid
        return active_new[lo]

    days_7 = [f"2025-11-{d:02d}" for d in range(8, 15)]
    non_peak_days = [d for d in days_7 if d != "2025-11-11"]

    with out_file.open("w", encoding="utf-8") as f:
        for i in range(1, N_ORDERS + 1):
            orig = pick_prov()
            # 70% motorbike (same province -> 0 km <= 35 km), 30% truck (different province -> >= 120 km > 35 km)
            if rng.random() < 0.70:
                dest = orig
            else:
                dest = active_new[(active_new.index(orig) + 1 + rng.randrange(len(active_new) - 1)) % len(active_new)]

            if burst_mode == "burst-1111":
                day = "2025-11-11"
            elif burst_mode == "steady-7d":
                day = days_7[(i - 1) % 7]
            elif burst_mode == "burst-5x":
                # 50% on 2025-11-11 (6x the daily rate of the other 6 days)
                day = "2025-11-11" if (i % 2 == 0) else non_peak_days[(i // 2) % 6]
            else:
                raise ValueError(burst_mode)

            # Realistic parcel weights 500 g to 4,500 g (mean ~2,500 g)
            w_g = rng.randrange(500, 4501, 100)
            rec = {
                "order_id": f"ext-{i:07d}",
                "created_at": day,
                "weight_g": w_g,
                "from": {"province": orig, "ward": prov_to_ward[orig]},
                "to": {"province": dest, "ward": prov_to_ward[dest]},
            }
            f.write(json.dumps(rec, ensure_ascii=False, separators=(",", ":")) + "\n")


def main():
    cc4_root = Path(sys.argv[1]).resolve()
    out_root = Path(sys.argv[2]).resolve()
    out_root.mkdir(parents=True, exist_ok=True)
    provinces, regions, fees, fuel = load_base(cc4_root)

    # Build 3 synthetic data folders: 7 hubs (4+3), 19 hubs (16+3), 37 hubs (34+3)
    meta = {}
    for n_moto in (4, 16, 34):
        d_dir = out_root / f"data-{n_moto + 3}hubs"
        active_new, prov_to_ward = build_data_folder(d_dir, provinces, regions, fees, fuel, n_moto)
        meta[n_moto] = (str(d_dir), active_new, prov_to_ward)

    scenarios = [
        # (name, n_moto, zipf_s, burst_mode, seed_offset)
        ("hubs-7-uniform", 4, 0.0, "burst-1111", 1),
        ("hubs-19-uniform", 16, 0.0, "burst-1111", 2),
        ("hubs-37-uniform", 34, 0.0, "burst-1111", 3),
        ("hubs-37-zipf-1.0", 34, 1.0, "burst-1111", 4),
        ("hubs-37-zipf-1.5", 34, 1.5, "burst-1111", 5),
        ("hubs-37-zipf-2.0", 34, 2.0, "burst-1111", 6),
        ("hubs-37-steady-7d", 34, 1.0, "steady-7d", 7),
        ("hubs-37-burst-5x", 34, 1.0, "burst-5x", 8),
    ]

    manifest = []
    for name, n_moto, zipf_s, burst_mode, off in scenarios:
        d_dir, active_new, prov_to_ward = meta[n_moto]
        orders_path = out_root / f"{name}.jsonl"
        generate_orders(orders_path, active_new, prov_to_ward, zipf_s, burst_mode, off)
        manifest.append({
            "name": name,
            "data_dir": d_dir,
            "orders_file": str(orders_path),
            "total_hubs": n_moto + 3,
            "zipf_s": zipf_s,
            "burst_mode": burst_mode,
        })

    (out_root / "manifest.json").write_text(json.dumps(manifest, indent=2), encoding="utf-8")
    print(f"Generated {len(manifest)} scenarios ({N_ORDERS} orders each) under {out_root}")


if __name__ == "__main__":
    main()
