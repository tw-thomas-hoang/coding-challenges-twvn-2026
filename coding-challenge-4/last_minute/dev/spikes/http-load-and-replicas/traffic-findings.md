# Fixture demand and synthetic HTTP traffic

Hồ Chí Minh is the most common raw origin, with 405,840 of 1,000,000 input rows. The busiest dispatched capacity key is `truck:nam`, with 318,633 of 940,437 unique accepted orders (33.8814%). `motorbike:hồ chí minh` has 232,488 (24.7213%). The two statements describe different populations and different keys. Truck dispatch groups provinces into regions; motorbike dispatch uses the normalized post-merger province.

## Reproduce the model

Run from `last_minute`, with the repository's Clojure dependencies installed. All generated evidence stays outside Git.

```sh
OUT=$(mktemp -d "$TMPDIR/http-traffic.XXXXXX")
/usr/bin/time -p clojure -J-Xmx2g -M \
  dev/spikes/http-load-and-replicas/traffic.clj "$OUT/model.json" \
  >"$OUT/analysis.stdout" 2>"$OUT/analysis.stderr"
```

Expected counts are in the tables below. The JSON contains `hubs`, 64 `quote_samples`, all nine input SHA256 values, runtime, versions, sampling rules and the complete normalized traffic profile. The quote samples retain only `order_id`, `created_at`, `weight_g`, `from`, `to`, `length_cm`, `width_cm`, and `height_cm`. They are the first 64 unique accepted raw orders, in fixture order. They are valid quote-preview inputs, not a representative frequency sample. No customer metadata is copied.

The analyzer uses the real `parse-order`, `dispatch-order!`, `evaluate-order`, `hub-name-for-day` and `daily-capacity-g` functions. Classification uses the actual booked pickup date. The second pricing evaluation recovers the vehicle and origin omitted from the wire quote. This extra evaluation is included in the analysis runtime. The runtime is analysis cost, not HTTP throughput or an engine benchmark.

Discovery started with `jg` against `src`; its provider returned HTTP 402. Scoped local discovery then supplied the domain files. No performance recommendation follows from this model.

## Counts and rejection handling

| Raw origin | Rows |
|---|---:|
| Hồ Chí Minh | 405840 |
| Đà Nẵng | 156077 |
| Đồng Nai | 155887 |
| Hà Nội | 145916 |
| Bình Dương | 45610 |
| Bình Phước | 45351 |
| Quảng Nam | 45319 |

All 1,000,000 rows have `created_at=2025-11-11`. There are no timestamp-of-day observations. Raw origin and date counts include duplicates and rejected rows.

| Outcome | Rows |
|---|---:|
| Unique accepted and dispatched | 940437 |
| Duplicate ID replay | 49884 |
| Unique rejected | 9679 |
| Blank lines | 0 |

The engine remembers the first result for an ID, including rejection. Later duplicate IDs replay that result without booking another order. Duplicate counts therefore exclude those rows from both unique accepted and unique rejected counts. Unique rejections are `BAD_WEIGHT=4925`, `UNKNOWN_WARD=2821`, and `NO_ROUTE=1933`. The analyzer does not silently skip malformed JSON, malformed dates or invalid ID shapes; production parsing exceptions stop the run. The completed run encountered none. Blank lines are counted and skipped as in the stream shell.

## Demand weights and distinct capacity boards

| Vehicle | Hub | Unique dispatched | Fixture capacity g | HTTP capacity g |
|---|---|---:|---:|---:|
| truck | nam | 318633 | 119000000 | 100000 |
| motorbike | hồ chí minh | 232488 | 87000000 | 80000 |
| truck | trung | 170796 | 64000000 | 60000 |
| truck | bắc | 117449 | 44000000 | 100000 |
| motorbike | đồng nai | 61750 | 23000000 | 40000 |
| motorbike | hà nội | 20136 | 8000000 | 60000 |
| motorbike | đà nẵng | 19185 | 8000000 | 60000 |

The demand weights come from dispatch using `../load/data`. The large load-fixture capacity board permits the fixture's full dispatch analysis. The HTTP server uses `../data`, whose current board is much smaller. JSON `fixture_capacity_g` records the former; JSON `capacity_g` records the latter, both resolved on 2025-11-11. Neither capacity table is a measured service rate. Replaying fixture parcel weights against the HTTP board would quickly exhaust available capacity and measure rejection rather than the intended contention path.

For hold contention experiments, sample each `[vehicle,hub]` independently with probability `count/940437`. Use 1 g per hold to separate contention from parcel mass and finite-capacity exhaustion. The generator must still account for finite booked capacity during its run. The model does not claim that a 1 g hold represents a production parcel.

The largest probability is `p_max=318633/940437=0.33881376423939086`. If the busiest key can serve at most `mu` holds/s, total hold rate cannot exceed `mu/p_max=2.9514739527920835*mu`. The reciprocal is a relative ceiling, not a measured throughput or a predicted replica speedup. No `mu` was measured here.

## One million holds per synthetic day

One million successful holds/day means 11.574074 holds/s on average. Each hold has two write requests, hold then book. Reads per hold are `R=1`, `10` or `100`, with half quote-preview and half state reads. For `R=1`, alternate quote and state on successive holds. An even number of holds gives an exact 50:50 read split. Rates exclude retries and cancellations and assume every hold succeeds.

Synthetic hour weights, starting at hour 00, are:

```text
1 1 1 1 1 2 3 5 7 7 6 5 5 6 7 8 8 7 6 5 4 3 2 1
```

The weights sum to 102. Divide each bin by 102 to obtain its fraction of daily holds. Hours 15 and 16 each receive 8/102 of the day. Within hour 15, minute 00 runs at ten times that hour's baseline. The remaining 59 minutes each run at 50/59 of baseline, preserving both hourly and daily totals. This shape is declared synthetic, not inferred from the date-only fixture.

| Reads/hold | Average HTTP req/s | Peak-hour HTTP req/s | Flash-minute HTTP req/s |
|---:|---:|---:|---:|
| 1 | 34.722222 | 65.359477 | 653.594771 |
| 10 | 138.888889 | 261.437908 | 2614.379085 |
| 100 | 1180.555556 | 2222.222222 | 22222.222222 |

Hold rates are 11.574074/s average, 21.786492/s peak-hour and 217.864924/s flash-minute. Multiply each by `R+2` for total HTTP requests. At any profile point, quote and state each contribute `R/2` times the hold rate; hold and book each contribute once the hold rate.

## Recorded evidence

The completed capacity-corrected run took 9.67729225 seconds inside the analyzer and 10.68 seconds process wall time (`user=22.34`, `sys=0.69`). An earlier run before splitting the two capacity fields took 8.869141625 seconds inside the analyzer and 9.88 seconds process wall time. These two runs were not a performance comparison. No HTTP traffic was generated by this analyzer.

Versions were Clojure 1.12.7, Clojure CLI 1.12.7.1681, Java 25.0.2, OpenJDK 64-Bit Server VM, Jsonista 1.0.2 and Malli 0.20.3. Raw stdout, stderr and model JSON remain in the run's temporary evidence directory; the coordinating report records its machine-local location.

The compressed order fixture SHA256 is `b5d6adcf5056cbdd222c8cbc7a9ea6d08aa254d3da55bd1050bcab28eff6ba0e`. HTTP `../data/capacity.json` SHA256 is `1f2f91fd3489627933819973699e15b443a221cef0f850520cf14a88de7f98de`. Load `../load/data/capacity.json` SHA256 is `041ddaab30d8dfafac38ea22bacfa10f0d7ed7ec3be0c7d5cdcd77605b1c6427`. Remaining load-input hashes are embedded in `input_sha256` in the model JSON.

Build the Lever shaped the rerunnable analyzer instead of a hand-maintained count table. Explain the Number shaped the distinction between raw origins, booked dispatch keys, capacity mass and an unmeasured service-rate ceiling.
