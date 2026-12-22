import argparse
from contextlib import contextmanager
import gzip
from itertools import islice
from pathlib import Path
import tempfile
import time

import duckdb

CHALLENGE = Path(__file__).resolve().parents[4]
REPO_DATA = CHALLENGE / "load" / "data"
ORDERS_GZ = CHALLENGE / "load" / "orders-1m.jsonl.gz"


@contextmanager
def order_slice(path=None, source=ORDERS_GZ, rows=100000):
    if path is not None:
        yield Path(path)
    else:
        with tempfile.TemporaryDirectory(prefix="cc4-asof-") as root:
            target = Path(root) / "orders.jsonl"
            with gzip.open(source, "rb") as src, target.open("wb") as dst:
                dst.writelines(islice(src, rows))
            yield target


def run_bench(label, path, repo_data=REPO_DATA):
    with duckdb.connect(":memory:") as con:
        return _query(con, label, path, Path(repo_data))


def _query(con, label, path, repo_data):
    t0 = time.perf_counter()
    con.execute("""
        CREATE TABLE fuel AS
        SELECT CAST(effective_from AS DATE) AS eff_date, petrol, diesel
        FROM read_json_auto(?)
        ORDER BY eff_date;
    """, [str(repo_data / "fuel-prices.json")])
    con.execute("""
        CREATE TABLE mapping AS
        SELECT lower(trim(old_province)) AS op, lower(trim(old_district)) AS od, lower(trim(old_ward)) AS ow,
               lower(trim(new_province)) AS np, lower(trim(new_ward)) AS nw,
               CAST(effective_from AS DATE) AS merger_date
        FROM read_csv_auto(?);
    """, [str(repo_data / "mapping.csv")])
    t_load = time.perf_counter()
    # Read JSONL + ASOF JOIN fuel prices + compute dedup row_number + basic weight check
    res = con.execute("""
        WITH raw_orders AS (
            SELECT
                row_number() OVER () AS line_num,
                order_id,
                CAST(created_at AS DATE) AS created_date,
                weight_g,
                "from".province AS from_prov,
                "to".province AS to_prov
            FROM read_json(?, format='newline_delimited', columns={
                order_id: 'VARCHAR',
                created_at: 'VARCHAR',
                weight_g: 'VARCHAR',
                "from": 'STRUCT(province VARCHAR, district VARCHAR, ward VARCHAR)',
                "to": 'STRUCT(province VARCHAR, district VARCHAR, ward VARCHAR)'
            })
        ),
        deduped AS (
            SELECT *, row_number() OVER (PARTITION BY order_id ORDER BY line_num) AS occ
            FROM raw_orders
        ),
        joined AS (
            SELECT d.line_num, d.order_id, d.occ, f.eff_date, f.petrol, f.diesel
            FROM deduped d
            ASOF LEFT JOIN fuel f
              ON d.created_date >= f.eff_date
        )
        SELECT count(*) AS total_rows,
               sum(CASE WHEN occ > 1 THEN 1 ELSE 0 END) AS dups,
               count(eff_date) AS matched_fuel
        FROM joined;
    """, [str(path)]).fetchone()
    t1 = time.perf_counter()
    print(f"[{label}] total={(t1-t0)*1000:.1f} ms (meta={(t_load-t0)*1000:.1f} ms, scan+dedup+ASOF={(t1-t_load)*1000:.1f} ms) | rows={res}")
    return res


def main(argv=None):
    parser = argparse.ArgumentParser(description="Time an offline DuckDB ASOF audit on an order slice.")
    parser.add_argument("--slice", type=Path, help="Existing JSONL slice; default: generate a bounded slice from committed gzip")
    parser.add_argument("--source", type=Path, default=ORDERS_GZ, help="Gzip source for slice generation and --full")
    parser.add_argument("--data-dir", type=Path, default=REPO_DATA, help="Fuel and mapping data directory")
    parser.add_argument("--rows", type=int, default=100000, help="Generated slice rows (default: 100000; smoke: 8)")
    parser.add_argument("--runs", type=int, default=2, help="Trials per input (default: 2; smoke: 1)")
    parser.add_argument("--full", action="store_true", help="Also benchmark the full gzip; omitted for smoke runs")
    args = parser.parse_args(argv)
    if args.rows < 1 or args.runs < 1:
        parser.error("--rows and --runs must be positive")
    print("DuckDB version:", duckdb.__version__)
    with order_slice(args.slice, args.source, args.rows) as path:
        for trial in range(1, args.runs + 1):
            run_bench(f"slice-jsonl (run {trial})", path, args.data_dir)
    if args.full:
        for trial in range(1, args.runs + 1):
            run_bench(f"full-jsonl.gz (run {trial})", args.source, args.data_dir)


if __name__ == "__main__":
    main()
