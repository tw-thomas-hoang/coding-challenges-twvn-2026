import time, os, duckdb

repo_data = "../../../../load/data"
orders_100k = os.environ["TMPDIR"] + "/cc4-spikes/orders-100k.jsonl"
orders_1m_gz = "../../../../load/orders-1m.jsonl.gz"

print("DuckDB version:", duckdb.__version__)

def run_bench(label, path):
    con = duckdb.connect(":memory:")
    t0 = time.perf_counter()
    con.execute(f"""
        CREATE TABLE fuel AS
        SELECT CAST(effective_from AS DATE) AS eff_date, petrol, diesel
        FROM read_json_auto('{repo_data}/fuel-prices.json')
        ORDER BY eff_date;
    """)
    con.execute(f"""
        CREATE TABLE mapping AS
        SELECT lower(trim(old_province)) AS op, lower(trim(old_district)) AS od, lower(trim(old_ward)) AS ow,
               lower(trim(new_province)) AS np, lower(trim(new_ward)) AS nw,
               CAST(effective_from AS DATE) AS merger_date
        FROM read_csv_auto('{repo_data}/mapping.csv');
    """)
    t_load = time.perf_counter()
    # Read JSONL + ASOF JOIN fuel prices + compute dedup row_number + basic weight check
    res = con.execute(f"""
        WITH raw_orders AS (
            SELECT
                row_number() OVER () AS line_num,
                order_id,
                CAST(created_at AS DATE) AS created_date,
                weight_g,
                "from".province AS from_prov,
                "to".province AS to_prov
            FROM read_json('{path}', format='newline_delimited', columns={{
                order_id: 'VARCHAR',
                created_at: 'VARCHAR',
                weight_g: 'VARCHAR',
                "from": 'STRUCT(province VARCHAR, district VARCHAR, ward VARCHAR)',
                "to": 'STRUCT(province VARCHAR, district VARCHAR, ward VARCHAR)'
            }})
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
    """).fetchone()
    t1 = time.perf_counter()
    print(f"[{label}] total={(t1-t0)*1000:.1f} ms (meta={(t_load-t0)*1000:.1f} ms, scan+dedup+ASOF={(t1-t_load)*1000:.1f} ms) | rows={res}")
    con.close()

run_bench("100k-jsonl (run 1)", orders_100k)
run_bench("100k-jsonl (run 2)", orders_100k)
run_bench("1M-jsonl.gz (run 1)", orders_1m_gz)
run_bench("1M-jsonl.gz (run 2)", orders_1m_gz)
