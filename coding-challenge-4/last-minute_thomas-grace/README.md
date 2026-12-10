# last-minute_thomas-grace: Merger Day at Mini Delivery/works

## Team members

- Thomas Hoang
- Grace

## How to run

You need a Mac or Linux shell and network access for the first run. You do not need Java, Clojure or Docker installed. `run.sh` downloads its own pinned toolchain into `.mise/` inside this folder and changes nothing outside it ([ADR 0001](docs/decisions/0001-run-sh-bootstraps-java-with-mise.md)).

### Step 1: one-time setup

```bash
./run.sh --setup-only
```

This downloads `mise` `v2026.11.14`, OpenJDK `21.0.2`, the Clojure command-line tools `1.12.7.1681`, `clj-kondo` `2026.10.26` and the Maven dependencies, then builds the uberjar. All of it lands in `.mise/` and `target/` in this folder. Your shell profile, system Java and Homebrew stay untouched.

On a clean Mac this step took 81.6 s on a connection of about 3 MB/s (measured 2026-12-01): about 43 s of downloads, mostly the 197.5 MB Java Development Kit (JDK), then about 38 s of dependency downloads and the build. The time grows or shrinks with your network. A second run of the same command takes 0.16 s.

Without step 1, the first `./run.sh` call performs this setup itself, so a cold first call includes the download time. The brief does not say whether that first call is timed. Running step 1 once before the load run measures the engine alone.

### Step 2: the timed run

```bash
gunzip -k ../load/orders-1m.jsonl.gz                 # the brief asks to unzip the load file first
./run.sh ../load/data < ../load/orders-1m.jsonl     # the 1,000,000-order load run
./run.sh ../data < orders.jsonl                      # any data folder and order file
```

After step 1, the 1,000,000-order run took about 8 s on an Apple Silicon Mac (one warm run; see "Measured performance").

### Other commands

```bash
# Opt-in explain-a-quote trace (writes JSONL traces to a file or stderr; stdout stays byte-identical)
./run.sh ../data --trace /tmp/trace.jsonl < orders.jsonl
./run.sh ../data --trace stderr < orders.jsonl 2> /tmp/trace.jsonl

# Single command to run examples/worked-examples.json end-to-end through ./run.sh
./scripts/worked-examples.sh

# Full verification suite (purity lint, reflection guard, unit/property/demo tests, worked examples, determinism)
./scripts/check.sh

# 1,000,000-order load check: runs step 1 first, then times only step 2 (budget: under 60 s)
./scripts/load-bench.sh
```

## Engine architecture

### Quote engine data flow (one process, one writer)

```mermaid
flowchart LR
  DataDir["7 data files"] -->|"loaded and validated once (Malli)"| Rules["Immutable rules, board index, road graph"]
  Stdin["stdin: one JSON order per line"] -->|"jsonista, exact decimals"| Parse["parse-order: pure parsing, called by the shell"]
  Parse -->|"typed order or parse failures"| Eval["delivery.core.pricing"]
  Rules -->|"boards and cached routes"| Eval
  Eval -->|"priced or rejected evaluation"| Dispatch["delivery.core.dispatch: dedup and hub capacity"]
  Dispatch -->|"one JSON quote line"| Stdout["stdout"]
  Dispatch -.->|"only with --trace"| Trace["trace file or stderr"]
```

Not shown: the isolated `.mise/` bootstrap inside `run.sh`, the pure persistent reference dispatcher used by `test.check`, and the optional Read-Eval-Print Loop (REPL) `tap>` viewer in [`dev/demo_notebook.clj`](dev/demo_notebook.clj).

## Approach and key design decisions

### 1. Pricing model

- Every fee, block size, fuel setting, province, region, capacity board, mapping row and road edge comes from the data folder, read once at startup. Startup schemas in [`data.clj`](src/delivery/shell/data.clj) validate all seven files with `metosin/malli` (`0.20.3`) and stop the run with an error on a missing or malformed file.
- One function (`normalize-name` in [`normalize.clj`](src/delivery/core/normalize.clj)) normalizes every province, district, ward, region and depot name, both at data load and at order intake. It applies Unicode Normalization Form C (NFC), trims and collapses spaces, lower-cases with `Locale/ROOT`, and removes one leading Vietnamese administrative prefix.
- At order intake, [`stream.clj`](src/delivery/shell/stream.clj) decodes each line with `metosin/jsonista` (`1.0.2`) and `:bigdecimals true`, then calls the pure `parse-order` function in [`normalize.clj`](src/delivery/core/normalize.clj) once before dispatch. Input names become normalized strings and `created_at` becomes a `LocalDate`. Measurements become domain values or failure values (`nil` weight, `:dims/invalid`). Parsing does not choose a rejection. So `BAD_WEIGHT` waits for its turn in the contract order. Exact decimal parsing keeps `1500.0000000000000001` intact instead of rounding it to `1500` through an IEEE-754 `Double`. The seven data files have a separate startup boundary in [`data.clj`](src/delivery/shell/data.clj).
- Lane selection, volumetric weight, base fee, fuel surcharge and total rounding are separate pure functions in [`pricing.clj`](src/delivery/core/pricing.clj). All money and weight math stays in exact `long` integers. Each rounding happens only at its own step: volumetric weight up to whole grams, fuel surcharge down to whole Vietnamese dong (VND), and the total half-up to 1,000 VND.
- The shortest depot route is its own function (`shortest-route` in [`routes.clj`](src/delivery/core/routes.clj)). It runs Dijkstra once per unordered depot pair and caches the distance and path for later orders.

### 2. Clojure design choices

Each choice below names the rule change or the mistake it makes easy to see, and where the choice stops helping.

- **Records for units, keywords for closed sets.** The four records in [`domain.clj`](src/delivery/core/domain.clj) are `WeightGrams`, `MoneyVnd`, `DistanceKm` and `HubKey`. The checked constructors reject negative amounts, fractions and values outside the `long` range. A hub combines a known vehicle keyword with a nonempty normalized name. Unit records distinguish grams from VND at function boundaries; arithmetic unwraps the integer only inside each calculation. Lanes, vehicles, fuels, statuses and rejection reasons use namespaced keywords. Lanes, vehicles and reasons also have Malli enum schemas. Boundary adapters such as `parse-lane` and `lane-name` convert enum wire names. The cost is record allocation. Still, the 1,000,000-order load check passed in 8.02 s against the 60 s budget.
- **Multimethods for rule eras.** Three `defmulti`s choose a rule by date, so each era's rule is one method. A new era needs a change to the dispatch function as well as a new `defmethod`.
  - Address: `resolve-addresses` in [`pricing.clj`](src/delivery/core/pricing.clj) dispatches on the order date. `:era/pre-merger` keeps the address as written; `:era/post-merger` maps both sides through `mapping.csv`.
  - Transport: `choose-vehicle` in [`pricing.clj`](src/delivery/core/pricing.clj) dispatches on the order date against the `effective_from` of `roads.json`. `:era/pre-roads` takes the lane's vehicle from `fees.json`; `:era/post-roads` compares the shortest route with `motorbike_max_km`.
  - Pickup hub: `hub-key-for-day` in [`dispatch.clj`](src/delivery/core/dispatch.clj) dispatches on each candidate pickup day, not on the order date. So a pre-merger order keeps its price but uses the merged hub once it slips past the merger date.
- **Store protocols for the run state.** Run state has two boundaries in [`stores.clj`](src/delivery/core/stores.clj). The capacity protocol handles grams reserved per hub and day; the dedup protocol handles each `order_id`'s first reply. The CLI implementations, `MemoryCapacityStore` and `MemoryDedupStore`, own run-local `HashMap`s. Neither protocol supplies durability or locking; one loop owns every write. A [dispatcher test](test/delivery/core_contracts_test.clj) injects `reify` implementations backed by atoms and checks pickup days, duplicate replay and hub loads. The separate pure reference dispatcher, `quote-orders-pure`, uses persistent maps and its own allocation loop. A property test compares that reference with the streaming engine on generated orders.
- **Native unit assertions and test-instrumented function schemas.** Native `:pre` and `:post` conditions check unit arithmetic and date operations in both tests and the CLI. Default Clojure compilation keeps assertions enabled; [`build.clj`](build.clj) does not disable them. Core function boundaries also declare Malli `m/=>` schemas. Tests install instrumentation through [`test_runner.clj`](test/delivery/test_runner.clj) and remove it in `finally`. The uberjar has no instrumentation wrappers. Passing grams to `compute-total` therefore fails at its schema in tests and at its native precondition in the CLI.
- **Rejections are returned values, not exceptions.** The `evaluation-steps` vector declares the contract's check order. Intermediate stages pass context onward; `railway-pipe` stops on the first `:result/rejected` value. The final stage returns the priced value. A ten-minute rule change can add a rejection with one function and one entry in that vector. Slingshot could preserve the same order, but `throw+` and `try+` would add exception handling for expected outcomes. Returned values keep rejected stages inspectable in the REPL without exception unwinding. Broken code and malformed startup data still throw.

**Design scratchpads.** Two files under `dev/scratchpads/` hold the reasoning behind these choices as `comment` forms with synthetic values and `assert`s. Loading either namespace does not execute its examples.

- [`polymorphism_and_value_objects.clj`](dev/scratchpads/polymorphism_and_value_objects.clj): unit records against Malli schemas, a `reify` `CapacityStore`, the `choose-vehicle` eras, and the contracts and returned rejections above, compared with Go where the two languages differ.
- [`concurrency_elixir_vs_clojure.clj`](dev/scratchpads/concurrency_elixir_vs_clojure.clj): the shipped single-writer loop, a Clojure `agent` per hub with notes on how an Elixir `GenServer` differs, and what partitioned streams must add. The agent example creates its own two-thread executor and shuts it down.

The `:repl` alias in [`deps.edn`](deps.edn) adds `dev/`, Portal and Clerk to the classpath. The CLI does not start a REPL, so development needs a Clojure command-line interface on your `PATH`. From this folder, start a REPL, enter the scratchpad namespace, and evaluate the forms inside `(comment ...)` individually:

```bash
clojure -M:repl
```

```clojure
(require 'scratchpads.polymorphism-and-value-objects)
(in-ns 'scratchpads.polymorphism-and-value-objects)
```

### 3. Temporal design: how we handle the merger date

A quote depends only on the order, the data files and the earlier orders of the run. The order's `created_at` chooses the pricing rules. Dispatch uses each candidate pickup day for hub capacity. Replaying the complete input from empty state reproduces the quote bytes; resuming partway also requires restoring the earlier run state.

- Explicit date parsing in [`temporal.clj`](src/delivery/core/temporal.clj) uses `java-time.api/local-date` from `clojure.java-time/clojure.java-time` (`1.4.3`). Every call passes a date string; the zero-argument clock-reading form is forbidden. Pickup arithmetic uses `LocalDate.plusDays` directly, without allocating a `java.time.Period` through `jt/days`. Rule comparisons and pickup arithmetic use `LocalDate`; retained raw payloads and wire maps contain date strings.
- One effective-dated lookup (`make-board-index` and `board-on-or-before`, a sorted array searched with `Arrays/binarySearch`) serves both `fuel-prices.json` and `capacity.json`.
- Both transition dates (`effective_from` in `mapping.csv` and in `roads.json`) come from the data folder. The predicates `pre-merger?` and `post-roads?` compare them with the order date the same way.
- A pre-merger order is never converted and keeps its pre-merger lane, fee, vehicle and transit days. When a pre-merger motorbike order slips to a pickup day on or after the merger date, `hub-key-for-day` switches only its pickup hub to the merged province and reads that day's capacity board.
- A custom `clj-kondo` `:analyze-call` hook in [`.clj-kondo/hooks/purity.clj`](.clj-kondo/hooks/purity.clj) fails the check when a namespace under `delivery.core.*` reads the clock: `LocalDate/now`, `Instant/now`, `System/currentTimeMillis`, `System/nanoTime`, `java-time.api/system-clock`, or a zero-argument date constructor such as `(jt/local-date)`. An explicit call such as `(jt/local-date "2025-06-30")` stays legal. The same [`.clj-kondo/config.edn`](.clj-kondo/config.edn) forbids `clojure.java.io`, `slurp`, `spit` and printing in core namespaces.
- Calendar tests in [`date_library_test.clj`](test/delivery/date_library_test.clj) cover month end, year end, a leap-day parse, and the end of a non-leap February. The same tests lint a throwaway core namespace: explicit date calls must pass and clock reads must fail.

### 4. Service design and the explain-a-quote trace

- Data loads once. Orders stream one line at a time through 64 KB `BufferedReader` and `BufferedWriter` streams in [`stream.clj`](src/delivery/shell/stream.clj).
- One loop owns both pieces of run state, so input line order is arrival order and no lock is needed. Both are run-local stores implemented by `HashMap`s behind the `DedupStore` and `CapacityStore` protocols (section 2). The dedup store keeps each `order_id`'s first output line, already serialized with `duplicate: true`. A repeated `order_id` gets that line back without re-pricing and without taking hub capacity. The capacity store holds the grams used per hub and day.
- Quote explanations are opt-in with `--trace <path|stderr>`. Each order yields one JSON Lines (JSONL) trace without changing stdout. The input line number identifies each trace; no clock timestamp is used. Trace fields include board dates, lane, depots, shortest path and distance, hub loads, slipped days and merger crossings. Duplicate traces identify the source line and payload changes; rejection traces identify the check that fired.
- File traces are complete; interactive taps can drop values. The bounded `tap>` queue holds 1,024 entries and rejects new values when full. In the historical trace spike on 2026-11-27, 975 of 2,000 rapid taps were dropped. So [`dev/demo_notebook.clj`](dev/demo_notebook.clj) taps only a five-order slice into Portal or Clerk. Use the trace file when every order must be present.

### Measured performance (1,000,000 orders)

| Build | Wall clock (`real` from `/usr/bin/time -p`) | Stdout |
|---|---|---|
| Prototype, before the idiomatic refactor | 5.85 s | 1,000,000 lines |
| Idiomatic refactor (this submission) | 7.88 s | 1,000,000 lines, 236,419,496 bytes |

Both stdout files have SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012`, and `cmp` finds no difference between them, so the refactor prints the same quote bytes as the prototype. Of the 1,000,000 output lines, 10,165 are rejections, duplicate replays of rejected orders included.

The table shows one warm replay per build on the same Apple Silicon machine with OpenJDK `21.0.2`, not medians. An earlier refactor replay took 7.87 s. These samples support no statistical speed claim. The refactor took about 2 s longer than the prototype, and the difference has not been profiled. The timed pipeline decompresses `load/orders-1m.jsonl.gz` with gzip and pipes it into `./run.sh ../load/data`. Timing includes JVM start, data loading and stdout writes, but excludes `./run.sh --setup-only`. The separate load-check script reported 8.02 s initially and 7.89 s on the final run, both inside the 60 s budget.

In the trace spike (historical, 2026-11-27, a separate spike engine), a file trace roughly doubled the run time, from a 5.11 s to a 10.71 s median of three runs, and wrote 1.37 GB of raw trace.

## Scale question: 20,000,000 orders in one day across several machines

This section is a proposed design. We have not built, run or benchmarked it. Numbers marked *estimate* are arithmetic on the measurements above.

- Stateless workers can run in parallel on separate orders and immutable rule data. Parsing, normalization, mapping and pricing belong here. The `TOO_HEAVY` threshold reads the order-date capacity board, not mutable reservations. Each worker needs its own route cache or a precomputed immutable route table.
- Arrival order governs which copy of an `order_id` came first and which order reserves hub capacity first.
- Each `order_id` partition has a dedup owner; each hub partition has one allocator for hub-day counters. Both restore state from durable logs. Every worker uses the same versioned rule data.

### What the numbers say before any design

- 20,000,000 orders over 86,400 seconds average about 231 orders per second (arithmetic). Still, the brief gives no peak rate; production sizing needs that input.
- One sequential process would quote 20,000,000 orders in about 2 minutes at the prototype's rate, or about 2.6 minutes at the refactored build's (*estimate*: 20 × 5.85 s and 20 × 7.88 s, assuming linear scaling and enough memory for dedup state). The average rate alone does not justify several machines. Peak traffic, durability, availability and memory still need explicit budgets.
- The prototype keeps one serialized quote line per distinct `order_id`. On the load file, stdout averaged 236 bytes per line (measured: 236,419,496 bytes for 1,000,000 lines). 20,000,000 distinct ids would hold about 4.7 GB of line text before keys and map overhead (*estimate*).

### Three ways to own the state

| | `single-writer-loop` (shipped) | `actor-per-hub` | `partitioned-streams` (proposed) |
|---|---|---|---|
| Familiar shape | our command-line engine | one Elixir `GenServer`, or one Clojure `agent`, per hub | a partitioned durable log with local state per partition |
| Dedup state | first map in the single loop | needs its own owner, because a hub actor never sees a copy that names another hub | owner per `order_id` partition |
| Hub-day counters | second map in the same loop | one actor per hub | one writer per hub partition |
| Arrival order | input line order | one sequencer must send each hub's orders in intake order; independent senders have no global order | intake sequence number, restored per hub before allocation |
| After a crash | state is gone; replay the input from line 1, which gives the same bytes | queued messages and counters live in memory and are gone | rebuilt from the logs, provided every write is idempotent |
| What limits it | one process: a failure stops all quoting, and dedup memory grows with every id | the busiest hub serializes on one mailbox; nothing is durable | the allocator runs at most one writer per hub; more moving parts |

### Proposed scale data flow (logical stages across machines)

```mermaid
flowchart LR
  Intake["Order intake"] -->|"appends with sequence number"| OrdersLog[("orders log")]
  OrdersLog -->|"partitioned by order_id"| Dedup["Dedup owner"]
  Dedup -->|"first copies only"| Price["Pricing workers, stateless, any number"]
  Price -->|"rejections as final quotes"| Dedup
  Price -->|"partitioned by post-merger hub"| Hub["Hub allocator, one writer per hub"]
  Hub -->|"final quote by order_id"| Dedup
  Dedup -->|"first quote, then duplicates"| QuotesLog[("quotes log")]
```

Not shown: sequence watermarks, durable state checkpoints, retries, and rule-version distribution.

### Obligations a second queue does not remove

Splitting the work into a dedup stage and a hub stage moves the hard parts; it does not solve them. Each obligation below needs its own mechanism.

1. **`misaligned-keys`.** Dedup is keyed by `order_id`, and capacity by hub. A duplicate with a changed payload can name another origin province and so another hub. The hub allocator therefore cannot decide duplicates. The dedup owner decides first and forwards only first copies.
2. **`merger-slip-partition`.** The hub partition key is the post-merger hub of the origin province, taken from `mapping.csv`, not the hub on the order date. A pre-merger Bình Dương motorbike order that slips to the merger date takes room in the Hồ Chí Minh hub, so both hubs must live in one partition. Truck hubs are regions and do not change. The partition count comes from `capacity.json`: the load data lists 4 motorbike hubs after the merger and 3 truck hubs, so at most 7 allocators can work in parallel on that data.
3. **`arrival-order-restore`.** Arrival order needs one definition across machines. We take the intake log's sequence number. Parallel pricing finishes out of order, so each hub allocator buffers by sequence number and applies order *n* only when no lower number can still arrive, for example once every upstream partition reports a watermark past *n*. One slow pricing worker then holds back its hubs; that wait is the price of correct capacity.
4. **`in-flight-duplicate`.** A shop can resend while the first copy is still being priced or waits for its hub. The dedup owner marks the id as pending and parks every later copy. Once the first final quote returns, it releases the parked copies with `duplicate: true`. Pricing a parked copy again would take capacity twice.
5. **`idempotent-handoff`.** A crash between "counter updated" and "quote acknowledged" makes a redelivered order take room again. Each owner commits its state change, its output and its input position together. The allocator stores each allocation by `order_id` next to the day counter, so a redelivered order gets its stored quote back. The dedup owner does the same for its pending and final records. A broker's delivery setting does not give this property; the writer must detect the replay itself.

What the design still leaves open: a down hub partition stops quoting for that hub until its state is restored, because we choose correct capacity over availability. Shops read their quote from the quotes log, so a request-response API would wait for the slowest hub. Every worker must also price with the same rule data version.

Keep `single-writer-loop` for the challenge's 1,000,000-order run. For several machines, prefer `partitioned-streams` because durable replay is an explicit part of the design. An in-memory `actor-per-hub` model still needs the ordering and handoff mechanisms above. Actors can gain durability through a log and recovery logic; actor message passing alone does not supply either.

## Working with AI

### What we gave the assistant

We gave the assistant the [challenge brief](../README.md), our [agent guide](AGENTS.md), and two decision records: [runtime bootstrap](docs/decisions/0001-run-sh-bootstraps-java-with-mise.md) and [specification vocabulary](docs/decisions/0002-specification-vocabulary-guides-guards-sensors-checks.md).

### Division of work

- **Thomas** decided the runtime in ADR 0001: an isolated `mise` inside `run.sh`, Clojure on Java 21, and no Docker for judges. **Thomas and Grace** proposed the four-part specification vocabulary of guides, guards, sensors and checks in ADR 0002. We read the spike results and rejected Apache Fory JSON and `core.async` pipeline parallelism.
- After the prototype, Thomas criticized its bare primitives and nested `if` chain and asked the assistant for a principal-engineer style review. He chose which findings to apply: value types for grams, VND, kilometres and hubs, `java.time` dates through `clojure.java-time`, and the scale comparison above.
- **The assistant** ran the historical experiments numbered 1 through 10 outside the repo, profiled them with Java Flight Recorder (JFR), drafted the prototype's namespaces, tests and scripts, and wrote the review.
- **For the idiomatic refactor**, GLM workers completed the date-library slice and began the domain-value and scratchpad slices. The latter two stopped at the provider's usage limit. Thomas approved the GPT coordinator to finish the code and integrate the slices. Claude Opus drafted the README and [traceability table](docs/ac-traceability.md); the coordinator checked claims and integrated corrections.
- **A second model** (OpenAI Codex CLI) wrote an independent Python reference engine from the brief only, without access to the Clojure code.

### How we checked AI work

| Layer | Controls | What they rule out |
|---|---|---|
| Guards (before orders run) | `metosin/malli` startup schemas, pinned `mise.toml`, the `.clj-kondo` namespace split | Malformed data files, toolchain drift, and I/O dependencies leaking into core namespaces |
| Checks (runtime and after a run) | Checked constructors, native `:pre`/`:post`, and `./scripts/check.sh`: the clock hook, reflection guard, tests with instrumented function schemas, worked examples, determinism and trace fidelity | Invalid unit construction, mixed-up arithmetic units, clock reads, reflection, contract regressions, and traces that misreport quotes |
| Differential oracle | The independent Python engine: 0 diffs over 900 generated orders on 3 data folders (historical spike result, 2026-11-27) | A misunderstanding of pricing, merger, routing or slip rules shared by our tests and our code |

The trace-fidelity check recomputes each quote with the engine's own functions. It rules out a trace that misreports what the engine did. It is not a differential test; the oracle is.

### Mistakes the assistant made and how we caught them

1. A first `clj-kondo` purity config used `:discouraged-var` for `LocalDate/now` and `System/currentTimeMillis`, yet reported zero findings on a test file calling both. A negative test showed that `:discouraged-var` skips Java static calls, so we replaced it with an `:analyze-call` hook in [`.clj-kondo/hooks/purity.clj`](.clj-kondo/hooks/purity.clj).
2. The first `run.sh` piped `curl -fsSL https://mise.run | sh < /dev/null`, which failed on a cold start with `curl` exit 56, because `< /dev/null` replaced the piped stdin. Next, `mise install` walked up parent directories and downloaded unrelated tools (`node`, `terraform`, `go`). Running `./run.sh --setup-only` on a clean `.mise/` folder caught both. Writing the installer to a temp file and exporting `MISE_CEILING_PATHS` plus an empty `MISE_GLOBAL_CONFIG_FILE` limited setup to the pinned tools.
3. During parser benchmarking, Apache Fory JSON's default `Object` binding silently rounded `1500.0000000000000001` to `1500` through an IEEE-754 `Double`. Our whole-number boundary matrix caught it and confirmed `jsonista` with `:bigdecimals true`, without custom Java Data Transfer Object (DTO) classes.
4. The first scale answer assumed a 50,000 orders per second peak with no source, and the review assumed a fixed 37-hub count. Checking the brief and `capacity.json` caught both: the brief gives no peak, and the hub count comes from the data, which lists 7 hubs after the merger in the load set. We removed both numbers and marked every remaining scale number as arithmetic or an estimate.

## Challenges faced and what we learned

- Isolating a JVM and Clojure toolchain inside a team folder takes five separate cache and config settings: `MISE_*`, `MISE_CEILING_PATHS`, `DELIVERY_M2` passed into `tools.build`'s `:extra {:mvn/local-repo ...}`, `CLJ_CONFIG`, and `CLJ_CACHE`.
- The prototype's sequential single-writer loop, on an ahead-of-time compiled uberjar, quoted 1,000,000 orders in 5.85 s without `core.async` or custom Java classes. Profiling before optimizing kept that complexity out. The idiomatic refactor kept the same loop and output bytes, at 7.88 s on the final replay.
- Keeping the trace-fidelity check separate from the independent differential oracle keeps our test claims honest.

## Next steps with more time

- Add a Windows `run.cmd` script and verify `DELIVERY_MISE_SHA256` checksum pinning on Linux runners.
- Build a 63-province `roads.json` from real coordinates, and export the Clerk explain-a-quote notebook as a static HTML walkthrough for Demo Day.
