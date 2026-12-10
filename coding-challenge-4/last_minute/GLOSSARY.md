# Domain glossary for `last_minute/`

Every term below has one meaning across the code, tests, and architecture records in `last_minute/`. Use these exact names instead of overloaded words such as `store` or `location`.

## Delivery and pricing terms

| Term | Meaning in this codebase | Where it lives |
| --- | --- | --- |
| **Shop** | The merchant sending a parcel and requesting a quote. Never call a shop a `store` in code. | Challenge brief, extension demos |
| **Order** | One JSON line on stdin with `order_id`, `created_at`, `from` and `to` addresses, `weight_g`, and optional dimensions. | `core.normalize/parse-order` |
| **Lane** | The geographic tariff class (`LOCAL`, `SAME_PROVINCE`, `SAME_REGION`, `CROSS_REGION`). Determines base fee and lane transit days. | `core.pricing/determine-lane` |
| **Chargeable weight** | `max(actual weight, volumetric weight)` in whole grams (`WeightGrams`), where volumetric weight is `ceil(L * W * H / 5)`. | `core.pricing/chargeable-weight-g` |
| **Board** | An effective-dated tariff or capacity snapshot (`fuel-prices.json`, `capacity.json`). Always queried via `board-on-or-before`. | `core.temporal/board-on-or-before` |
| **Merger date** | The `effective_from` date read from `mapping.csv`. Splits pre-merger district rules from post-merger ward mapping. | `shell.data/load-rules` |
| **Depot** | The old-province node used for road-distance routing on or after `roads.json`'s `effective_from`. New-format addresses map back to their old province. | `core.routes/shortest-route-km` |
| **Hub** | The dispatch facility with a daily weight limit: origin province for motorbike orders (new province on or after merger day) and origin region for truck orders. | `core.pricing/hub-name-for-day` |
| **Pickup day** | The first day on or after `created_at` when the hub has enough remaining daily capacity for the order's chargeable weight. | `core.dispatch` |
| **Slip** | Pushing an order's pickup day forward by one or more days because earlier days at its hub are full. | `core.dispatch` |
| **Promised date** | `pickup_date + lane_transit_days + extra_days`, where `extra_days` adds one day per full `extra_day_km` once the distance rule starts. | `core.dispatch` |

## Dispatch state and extension terms

| Term | Meaning in this codebase | Where it lives |
| --- | --- | --- |
| **Hub capacity book** | Run-scoped single-writer ledger tracking grams already booked per `[hub-slot hub-name day]` (`HubCapacityBook` protocol). Replaces the ambiguous `CapacityStore` name. | `core.dispatch-state` |
| **Seen orders** | Run-scoped single-writer index of the first output emitted for each `order_id`, quoted or rejected (`SeenOrders` protocol). Replayed with `duplicate: true` on repeats. | `core.dispatch-state` |
| **Capacity hold** | Post-baseline checkout reservation that temporarily claims hub weight until an explicit `expires_at` timestamp (`requested` to `held`, then `booked`, `expired`, or `released`). | `ext.capacity-hold` |
| **Write-ahead log (WAL)** | Standalone single-hub demonstration helper (`append-wal!`, `replay-wal`) without `fsync`. HTTP server handlers hold volatile in-memory state and do not persist or replay holds. | `ext.capacity-hold/replay-wal` |

## Control vocabulary

[ADR 0004](docs/decisions/0004-contracts-for-agent-edited-code.md) separates controls into four roles:

| Term | Meaning in this codebase | Examples |
| --- | --- | --- |
| **Guide** | Descriptive feedforward help that steers an author before writing | `README.md`, `AGENTS.md`, `GLOSSARY.md`, ADR context |
| **Guard** | Normative requirement narrowing acceptable solutions | ADR rules, Malli schemas, `:pre`/`:post` contracts |
| **Sensor** | Advisory feedback measurement after writing | `w-thomas-score`, profiles, human review |
| **Check** | Pass/fail criterion returning an honest exit code | `bb check:engine`, `bb test:worked-examples`, `bb check:docs`, `bb check:public-safe` |
| **Schema declaration (`m/=>`)** | Metadata attached to a function; inactive at runtime until `malli.instrument/instrument!` runs in `test_runner.clj` (distinct from startup Malli validation in `shell.data`) | `core.domain`, `core.normalize`, `test_runner.clj` |
