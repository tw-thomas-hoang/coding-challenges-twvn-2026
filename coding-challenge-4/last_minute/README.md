# `last_minute`: coding challenge 4

`last_minute` is a Clojure quote engine for Coding Challenge #4. The repository also holds architecture decision records (ADRs), experiment records and isolated extension demos.

Thomas led the Clojure rebuild. Grace led the requirements audit and follow-up correctness work.

The engine clears all 19 worked-example blocks (22 orders) and meets the 60-second budget for 1,000,000 orders on OpenJDK 25.0.2. The load check compares the quote stream with the independent Python oracle and checks that both produce the same SHA-256 (`320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4`).

## Run the submission

Start in `coding-challenge-4/last_minute/` with Bash and [mise](https://mise.jdx.dev/getting-started.html) available. First-time setup needs network access for the pinned tools and Maven dependencies.

```sh
./run.sh --setup-only
mise exec -- bb test:worked-examples
```

The worked-example command should report **19/19 blocks passed (22 orders)**. To run one order through the same launcher:

```sh
printf '%s\n' '{"order_id":"quick-check","created_at":"2025-06-30","weight_g":1500,"from":{"province":"Bình Dương","district":"Thủ Dầu Một","ward":"Phú Cường"},"to":{"province":"Hồ Chí Minh","district":"Quận 1","ward":"Bến Nghé"}}' | ./run.sh ../data
```

Expect one JSON line on stdout for `quick-check`. The lane is `SAME_REGION`, the total is 36,000 Vietnamese dong (VND), pickup is `2025-06-30`, and the promised date is `2025-07-02`. The explicit `../data` selects the public files from the team directory. With the argument omitted, the launcher uses `./data` relative to the caller.

For the public load, return to `coding-challenge-4/` after setup. Decompress before timing so the elapsed time measures the launcher and quoting workload. The brief leaves setup timing unspecified.

```sh
cd ..
load_run=$(mktemp -d)
gzip -dc load/orders-1m.jsonl.gz > "$load_run/orders.jsonl"
time ./last_minute/run.sh load/data < "$load_run/orders.jsonl" > "$load_run/quotes.jsonl"
wc -l < "$load_run/quotes.jsonl"
shasum -a 256 "$load_run/quotes.jsonl"
```

Expect `1000000` output lines and the SHA-256 shown above. In the revision originally recorded as `2d2565f` (reachable as `b566443`) with the pinned tools and dependencies cached, setup built a fresh JAR in 5.97 seconds. The separate run on decompressed input took 10.90 seconds. See [candidate verification](docs/reproduce.md#candidate-verification) for the submission run and its timing boundary.

## Submission requirements and evidence

The [rubric evidence map](docs/rubric-evidence-map.md) links each public criterion to code, decisions, tests and reproducible results.

| [Public requirement](../README.md#31-deliverables) | Where to verify |
| --- | --- |
| Launcher and worked examples (§§2.7 and 3.1) | [Launcher](run.sh), [public examples](../examples/worked-examples.json) and the command in [Run the submission](#run-the-submission). |
| Backward compatibility, full hub, duplicate order and indirect route (§3.1) | [Dispatch and route tests](test/last_minute/coding_challenge_4/routes_dispatch_and_compat_test.clj) cover both backward compatibility rules, exact hub fill and slip, quoted and rejected replay, and the shorter indirect route. The [CLI suite](test/last_minute/coding_challenge_4/cli_and_flush_test.clj) also checks a replacement road threshold through the launcher. |
| Diagram, merger and scale (§3.1) | [Architecture diagram](#system-architecture-one-repository-two-kinds-of-entry-point) and [merger and scale answer](#how-the-engine-handles-merger-dates-and-scale). |
| AI use and checks (§§3.1–3.2) | [Agent instructions](AGENTS.md), [task briefs](docs/ai-briefs/README.md), [the PR review loop](docs/working-with-ai.md#the-pr-review-loop-2026-12-13), [Grace's requirements review](docs/working-with-ai.md#graces-requirements-and-correctness-review), and the [submission revision map](docs/submission-revision-map.md). |
| Million-order budget (§2.8) | [Benchmark commands and revision-specific results](docs/reproduce.md#candidate-verification) and [documented limits](#documented-contract-and-demo-limitations). |

## System architecture: one repository, two kinds of entry point

The repository contains two kinds of executable entry point: the judged JSON Lines (JSONL) pipeline in `./run.sh` and four separate `bb ext:*` demonstration entry points. The judged pipeline never imports or calls any `ext.*` namespace. Still, the extensions reuse shared read-only data (`../data`, `data/ext/`) and selected pure helpers (`core.normalize`, `core.temporal`, `shell.data`), while staying outside `./run.sh` so no single parcel flows from free-text address intake through baseline booking.

**System entry points, data boundaries, and state ownership (`last_minute/`, container/component level):**

```mermaid
flowchart LR
  subgraph judged["Judged entry point (./run.sh)"]
    stdin["JSONL on stdin"] -->|"streams lines"| stream["shell.cli + shell.stream"]
    stream -->|"classifies measurements and parses the order"| intake["core.normalize"]
    stream -->|"dispatches each parsed order"| disp["core.dispatch"]
    disp -->|"prices only first-seen orders"| core["core.pricing + core.routes"]
    disp -->|"mutates run-local state"| dstate["core.dispatch-state (HubCapacityBook, SeenOrders)"]
    stream -->|"flushes ordered JSONL"| stdout["JSONL on stdout"]
  end

  subgraph shared["Read-only datasets & shared pure helpers"]
    jdata["Judge data (../data: 7 files)"]
    edata["Extension data (data/ext/)"]
    osm["OSM slices (.map-cache/*.osm.pbf)"]
    helpers["core.normalize + core.temporal + shell.data"]
  end

  subgraph exts["Isolated extension entry points (bb ext:*, never called by ./run.sh)"]
    http["bb ext:serve / ext:demo (ext.http-ring + ext.http-demo + ext.capacity-hold)"]
    hstate["Volatile per-hub atoms (Jetty 12)"]
    route["bb ext:routing-demo (ext.vehicle-fit + GraphHopper + ext.routing-promise)"]
    rcache["In-process ward route cache"]
    addr["bb ext:address-eval (ext.address-nlp + libpython-clj)"]
    story["bb ext:story-demo (5 independent demonstration acts)"]
  end

  jdata -->|"loaded once at startup"| stream
  jdata -.->|"reads rules"| http
  jdata -.->|"reads provinces & mapping"| addr
  edata -.->|"reads boards, wards, policy"| route
  edata -.->|"reads wards, aliases, eval set"| addr
  osm -.->|"reads street graph"| route
  helpers -.->|"reused by"| http
  helpers -.->|"reused by"| route
  helpers -.->|"reused by"| addr
  http -->|"mutates volatile holds"| hstate
  route -->|"caches ward routes"| rcache
  story -->|"runs 5 separate demos"| addr
  story -->|"runs optional OSM demo"| route
  story -->|"runs ephemeral Jetty race"| http
```

Line grammar: solid arrows (`-->`) mark live runtime calls or state mutations; dashed arrows (`-.->`) mark read-only datasets or pure core helpers reused without runtime coupling to `./run.sh`.

Not shown: optional `--trace` JSONL output from `./run.sh`, standalone non-HTTP write-ahead log (WAL) helpers in `ext.capacity-hold`, historical spikes under `dev/spikes/`, and the four unbuilt future proposals in [docs/extensions/README.md](docs/extensions/README.md).

### Entry-point ownership table

| Command | What runs | State it owns | What the judge runs |
| --- | --- | --- | --- |
| `./run.sh [data-dir]` | `shell.cli` streams through `shell.stream`, `core.normalize`, `core.pricing`, `core.routes`, and `core.dispatch` over stdin/stdout JSONL | Run-local `HubCapacityBook`, `SeenOrders`, and lazy route cache in one JVM process | Yes (official judged entry point) |
| `mise exec -- bb ext:story-demo` | Five separate acts in `ext.story-demo`: deterministic addresses, vehicle-fit plus optional OSM street route, fixed-6-minute city promise demo, temporary loopback Jetty race, temporary JSON rule-change reload | Ephemeral Jetty atoms and temp JSON copy created and torn down during the run | No (five-act demonstration; acts do not chain one parcel) |
| `mise exec -- bb ext:serve [port]` / `bb ext:demo` | Loopback Ring + reitit + Muuntaja on Jetty 12 (`ext.http-ring` + `ext.http-demo` + `ext.capacity-hold`) with server-owned monotonic clock | Volatile in-memory per-`[vehicle hub]` atoms (`X-Hold-Durability: volatile-in-memory`); no baseline booking or WAL persistence | No (isolated HTTP hold demonstration) |
| `mise exec -- bb ext:routing-demo` | `ext.routing-demo`: vehicle-fit gate, GraphHopper 11.1 routing over `.map-cache/`, ward cache benchmark, city-calibrated `p90` promises, and synthetic SLO/SLA simulation | Local GraphHopper graph cache under `.map-cache/gh-cache/` and in-process ward route cache | No (isolated routing and promise demonstration) |
| `mise exec -- bb ext:address-eval` | `ext.address-nlp` deterministic Clojure gazetteer plus `ext.address-nlp-python` (`libpython-clj`, `underthesea`, `rapidfuzz`) on 42 labelled addresses | Isolated Python venv `.venv-address-nlp/` | No (isolated free-text address evaluation) |

For HTTP load-testing tools and their pinned versions, see the load-study spike in [dev/spikes/http-load-and-replicas/](dev/spikes/http-load-and-replicas/) and [docs/experiments/http-load-and-replicas.md](docs/experiments/http-load-and-replicas.md). Every tool and deployment choice here follows two criteria recorded in [docs/drivers.md](docs/drivers.md). First, pick the most primitive prebuilt tool that works and pins through `mise` without changing the system toolchain. Second, confirm a top professional would trust the production counterpart at 20,000,000 orders at peak without heavy operational burden (for example, the load study pins Caddy locally via `mise`'s `aqua` backend while naming nginx or HAProxy as the Linux production norm, and avoids closed-model generators when constant arrival rate is required).

## How the engine handles merger dates and scale

The challenge brief ([../README.md](../README.md)) asks every submission to explain Vietnam's administrative merger handling and how the design scales from 1,000,000 to 20,000,000 orders.

The pricing pipeline splits date resolution along two axes ([core/pricing.clj](src/last_minute/coding_challenge_4/core/pricing.clj)). First, the order date (`created_at`) fixes the address era (pre-merger 3-level province/district/ward versus post-merger 2-level province/ward), lane, fuel board, base fee, fuel surcharge, and distance-rule activation (`roads.json` effective date). Second, the pickup date (`pickup_date`) selects the daily hub capacity board (`capacity.json`) and, when a pre-merger motorbike order slips onto or past the merger date, maps its pickup hub to the merged province (`hub-name-for-day`). So a slipped pre-merger order consumes capacity from the merged hub while preserving its original pre-merger lane, base fee, surcharge, and total. The [transition regressions](test/last_minute/coding_challenge_4/routes_dispatch_and_compat_test.clj) also cover arrival order at the merged hub and a pre-roads truck that slips across roads activation.

The submitted engine keeps one writer. For 20,000,000 orders per day, [ADR 0007](docs/decisions/0007-from-1m-to-20m-orders.md) proposes an active writer and a standby first. Pricing can fan out over workers with the same rule data. If dispatch later needs partitions, deduplicate by `order_id` before choosing a hub. A repeat can name a different hub, but it must replay the first quote without reserving capacity again. Each allocator owns bookings for its hub and applies reservations in arrival order, including orders that slip across the merger. A final stage restores global output order. These proposals have not been benchmarked across machines.

## Where to inspect first (recommended reading order)

Follow this order to separate the judged contract from the isolated extensions before reading deeper docs:

1. Read [../README.md](../README.md), [run.sh](run.sh), and [cli.clj](src/last_minute/coding_challenge_4/shell/cli.clj) to see what the judge executes.
2. Read [bb.edn](bb.edn) and [deps.edn](deps.edn) to see which aliases (`:ext-http`, `:ext-routing`, `:ext-address-nlp`) stay outside the baseline uberjar.
3. Walk the baseline engine in five stops:
   - [cli.clj](src/last_minute/coding_challenge_4/shell/cli.clj) and [data.clj](src/last_minute/coding_challenge_4/shell/data.clj) for CLI entry, startup validation, and eager CSV/JSON loading.
   - [domain.clj](src/last_minute/coding_challenge_4/core/domain.clj) and [normalize.clj](src/last_minute/coding_challenge_4/core/normalize.clj) for checked value records (`MoneyVnd`, `WeightGrams`, `DistanceKm`, `HubKey`) and exact whole-number JSON intake.
   - [temporal.clj](src/last_minute/coding_challenge_4/core/temporal.clj) and [routes.clj](src/last_minute/coding_challenge_4/core/routes.clj) for `board-on-or-before` binary search and memoized shortest-path routing.
   - [pricing.clj](src/last_minute/coding_challenge_4/core/pricing.clj) for the flat 8-stage validation and pricing pipeline (`evaluation-stages`).
   - [dispatch_state.clj](src/last_minute/coding_challenge_4/core/dispatch_state.clj), [dispatch.clj](src/last_minute/coding_challenge_4/core/dispatch.clj), and [stream.clj](src/last_minute/coding_challenge_4/shell/stream.clj) for single-writer hub booking, deduplication, and per-line stdout flushing.
4. Read [story_demo.clj](src/last_minute/coding_challenge_4/ext/story_demo.clj) and [ext/data.clj](src/last_minute/coding_challenge_4/ext/data.clj) alongside `data/ext/` to see how demonstrations stay separate from `./run.sh`.
5. Follow [docs/reproduce.md](docs/reproduce.md) for prerequisites, baseline verification, map slicing, Python setup, current extension tests, and historical experiments.

## Tests, checks, and extension commands

Run all Babashka tasks from `coding-challenges-twvn-2026/coding-challenge-4/last_minute/` via `mise` (pinned in [mise.toml](mise.toml) and [bb.edn](bb.edn)):

| Task | What it checks | Known limits |
| --- | --- | --- |
| `mise exec -- bb check:engine` | Runs `clj-kondo` clock/I/O purity lint and the engine plus dependency-free extension suite under `test/` with Malli instrumentation and reflection-warning-as-error | Does not run alias-dependent `test-ext/` suites or the 1M load benchmark |
| `mise exec -- bb test:worked-examples` | Runs all 19 blocks (22 orders) of `../examples/worked-examples.json` through `./run.sh` from empty hubs | Covers the 22 official cases only |
| `mise exec -- bb bench:load --with-oracle` | Streams `1,000,000` orders through `./run.sh`, checks `< 60.0 s`, pins canonical SHA-256 `320e51cf...` on `../load`, and enforces byte/line-count parity against the independent Python oracle | Offline acceptance check; pass a custom load dir or `--no-expected-sha` for replacement judge datasets |
| `mise exec -- bb test:http` | Runs Ring + reitit + Muuntaja on Jetty 12 contract, adversarial, 64-shop race, and concurrent `test.check` tests in `test-ext/` | Extension HTTP layer only; volatile in-memory state |
| `mise exec -- bb test:routing` | Runs dual-city GraphHopper 11.1 routing, snap-guard, property, and routing-demo tests in `test-ext/` | Requires `.map-cache/hanoi-center.osm.pbf` and `.map-cache/hcmc-center.osm.pbf` |
| `mise exec -- bb test:address` | Runs `libpython-clj` + `underthesea` + `rapidfuzz` address-normalizer tests in `test-ext/` | Requires `.venv-address-nlp/` created by `bb ext:setup-address-nlp` |
| `mise exec -- bb check:docs` | Checks relative links in `docs/**/*.md`, `README.md`, `AGENTS.md`, and `GLOSSARY.md`, two-way ADR-experiment links, experiment structure, and `#heading` anchors | Does not verify numbers or external citations |
| `mise exec -- bb test:checks` | Runs seeded valid, broken, and secret-redaction fixtures in `$TMPDIR` against the Babashka checks | Verifies script behaviour, not repository content |
| `mise exec -- bb check:public-safe` | Scans every file git would publish for local-path prefixes | Matched text is redacted to `file:line`; names and other identifiers need a human read |

### Extension setup notes and honest boundaries

When you run `mise exec -- bb ext:fetch-osm`, the task downloads only the national Vietnam OpenStreetMap extract (`vietnam-261209.osm.pbf`) and verifies city slices only if they already exist. Fetching the national extract alone does **not** enable live routing in `bb ext:story-demo`. Generate `hanoi-center.osm.pbf` and `hcmc-center.osm.pbf` using the slice recipe in [docs/reproduce.md](docs/reproduce.md) before running `bb ext:story-demo` or `bb test:routing`.

Running `mise exec -- bb ext:story-demo` demonstrates and prints outcomes for all five acts, including the four adversarial Jetty checks (ignored caller clock, non-canonical date `400`, mismatched `hold_id` `409`, unknown release `404`). However, the story driver does not fail the process on changed HTTP statuses; run `mise exec -- bb test:http` for automated pass/fail assertions.

Five other proposals (split linehaul and last mile, price-lock window, pickup cut-off and capacity calendar, late fuel-board correction, and nightly delivery-outcome lane learning) stay cut from implementation as documented future proposals in [docs/extensions/README.md](docs/extensions/README.md). The legacy Java Development Kit (JDK) `HttpServer` adapter was retired after adversarial testing exposed 8 contract failures and client hangs.

### Documented contract and demo limitations

The order reader classifies JSON measurement tokens from their digits and decimal position. It keeps the exact positive integer wherever it can affect a quote. A dimension is exact through five times `Long/MAX_VALUE`. Any larger dimension makes volumetric weight exceed signed long because the other dimensions are at least one centimetre. An oversized valid weight reaches the final capacity check, after the earlier business checks. Fractional and invalid measurements keep their existing rejection reasons. Quoted weights use checked `WeightGrams` records.

Pricing can produce a base fee, surcharge or total above `Long/MAX_VALUE`. The engine writes each as an exact JSON integer. Readers must use an exact integer parser to preserve large amounts. Pricing configuration inputs and capacity-board grams still use signed 64-bit integers. [ADR 0010](docs/decisions/0010-exact-arithmetic-and-representation-bounds.md) explains the representation choices and their trade-offs.

A capacity board accepts non-negative decimal kilograms with a signed 64-bit whole-gram floor. Since order weights and bookings use whole grams, the floor preserves each capacity comparison. Capacity below one gram has the same booking effect as zero, so a positive order at that hub on the order date receives `TOO_HEAVY`. Negative values and overflowing floors fail startup validation. So does a decimal exponent outside the signed 32-bit range, such as `1e-2147483648`, because the JSON decoder cannot build the number. [ADR 0011](docs/decisions/0011-floor-capacity-at-the-booking-boundary.md) records the proof and the team's interpretation of the public format.

Name normalisation and blank district checks use Java whitespace and Unicode space separators (`Zs`), including non-breaking space and em space. District presence is checked before stripping administrative prefixes. A prefix delimiter can include a dot with a space on either side, as in `Q . 1`. This is the team's interpretation of the space and address rules in [§2.2](../README.md#22-pricing-rules) and [§2.4](../README.md#24-merger-day-ac-06).

A shortest route longer than signed 64-bit kilometres fails at quote time, even though the search can compare larger detours. Transit settings that overflow the day count or the Java calendar also fail at quote time. Pickup scans one day at a time without an explicit search horizon when future capacity stays insufficient. The official examples and load data stay within the supported ranges.

The order reader keeps Jackson’s default length ceiling for decoded strings as a per-value allocation guard. The reader has already buffered the input line when that ceiling applies. The replay store also retains each distinct order ID and its first quote for the run. Raising the string ceiling would allow larger individual allocations and leave cumulative replay memory unbounded. See the [stream reader](src/last_minute/coding_challenge_4/shell/stream.clj) and [ADR 0006](docs/decisions/0006-one-writer-and-ordered-output.md).

A temporary probe originally recorded on `9e481ab` (reachable as `f3a37d4`) reported that a 21-million-character ASCII order ID stopped the run before either that quote or the following quote. This is a limitation of the one-quote-per-valid-line contract in [§2.7](../README.md#27-input-and-output), which gives no ID length bound. The [public brief’s §3.2](../README.md) separately evaluates first-result storage by ID, line-by-line input and output, one-time data loading and route lookup reuse. The parser ceiling is an implementation boundary.

The brief leaves the intended configuration bounds and conflicts between fee-file vehicle or fuel assignments and the written rules open.

In the extension demos, `ext.vehicle-fit/truck-class-for-weight` classifies `:light` versus `:heavy` trucks from parcel chargeable weight as a demo proxy rather than legal vehicle gross-weight metadata, and applies inclusive `>=` against Hồ Chí Minh City's `2,500,000 g` threshold (`> 2,500 kg` in legal text; inferred from source). The [free-text address demo](docs/extensions/address-nlp.md) abstains on known district–ward conflicts even when the recognised tokens are reordered, and can still infer districts for ward-only demo rows with no old district in the public mapping.

## Working with AI

Thomas coordinated the rebuild through `omp` and `herdr`, giving each agent named files and keeping repository-level rules in [the repository agent guide](AGENTS.md) and scrubbed task briefs in [docs/ai-briefs/README.md](docs/ai-briefs/README.md). Agents prototyped measurable choices in `$TMPDIR`, drafted ADRs and experiment records, ran Babashka verification scripts, and rebuilt the engine test-first slice by slice. Thomas made every product, policy, and taste decision, reviewed drafts, and approved what entered the repository.

The team checked AI output with `clj-kondo` clock-purity lint, Malli-instrumented tests, byte-identical parity against an independent Python oracle on 1,000,000 orders, Babashka link and publication-safety checks, and read-only reviews by a different vendor's model. See [Working with AI](docs/working-with-ai.md) for Thomas's rebuild workflow, [The PR review loop (2026-12-13)](docs/working-with-ai.md#the-pr-review-loop-2026-12-13) for the landed PR #1 review and test-first fixes alongside the unmerged address-proposer experiment, and the [submission revision map](docs/submission-revision-map.md) for how historical review SHAs map to reachable branch commits.

## Further documentation

- [docs/reproduce.md](docs/reproduce.md): cold-clone reproduction guide for the baseline engine, current extensions, historical experiments, and agent provenance.
- [docs/drivers.md](docs/drivers.md) and [GLOSSARY.md](GLOSSARY.md): challenge forces, priority rule, evidence labels, and domain terms (`shop`, `depot`, `hub`, `board`, `hub capacity book`, `seen orders`).
- [docs/decisions/](docs/decisions/): architecture decision records for runtime, value records and [exact arithmetic](docs/decisions/0010-exact-arithmetic-and-representation-bounds.md), [capacity flooring](docs/decisions/0011-floor-capacity-at-the-booking-boundary.md), dated board lookup, contracts, libraries, single-writer output order, scaling, doc linking, and rule placement. [AGENTS.md](AGENTS.md#where-to-find-decisions-and-evidence) says which record governs which task.
- [docs/experiments/](docs/experiments/) and [dev/spikes/](dev/spikes/): experiment records paired with their runnable spikes.
- [docs/extensions/README.md](docs/extensions/README.md) and [the repository agent guide](AGENTS.md): built vs future extension boundaries and coding-agent guards.
