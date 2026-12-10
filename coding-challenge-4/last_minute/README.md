# `last_minute`: coding challenge 4

The `last_minute/` directory holds our Clojure rebuild of the coding challenge 4 quote engine under namespace root `last-minute.coding-challenge-4`, alongside its architecture decisions, experiment records, runnable spikes, and Babashka verification tasks.

## Build status and how to run the engine

The baseline engine (`src/last_minute/coding_challenge_4/`) clears all 19 worked-example blocks (22 orders) and quotes 1,000,000 orders in `9.39 s` on OpenJDK 25.0.2 with per-line stdout flushing and byte-identical SHA-256 parity against the independent Python oracle.

With `mise` installed, run one-time setup first so toolchain downloads and uberjar compilation stay outside the 60-second quoting timer ([ADR 0001](docs/decisions/0001-language-runtime-and-delivery.md)):

```bash
./run.sh --setup-only
./run.sh ../data < orders.jsonl
```

If you omit the data-folder argument, `./run.sh` reads `./data` relative to your current working directory. Pass `--trace stderr` or `--trace <path>` for explain-a-quote JSONL output while keeping stdout byte-identical.

## How to run the tests and checks

Run all tasks from `coding-challenges-twvn-2026/coding-challenge-4/last_minute/` via `mise` (pinned in [mise.toml](mise.toml) and [bb.edn](bb.edn)):

| Task | What it checks | Known limits |
| --- | --- | --- |
| `mise exec -- bb check:engine` | Runs `clj-kondo` clock/I/O purity lint and all Clojure tests with Malli instrumentation and reflection-warning-as-error | Does not run the 1M load benchmark |
| `mise exec -- bb test:worked-examples` | Runs all 19 blocks (22 orders) of `../examples/worked-examples.json` through `./run.sh` from empty hubs | Covers the 22 official cases only |
| `mise exec -- bb bench:load --with-oracle` | Streams `1,000,000` orders through `./run.sh`, checks `< 60.0 s`, and diffs against the independent Python oracle | Offline acceptance check; keep out of inner edit loops |
| `mise exec -- bb check:docs` | Checks relative links in `docs/**/*.md`, `README.md`, and `AGENTS.md`, two-way ADR-experiment links, experiment structure, and `#heading` anchors | Current docs contain `0` heading anchors, so the anchor check guards future links |
| `mise exec -- bb test:checks` | Runs seeded valid, broken, and secret-redaction fixtures in `$TMPDIR` against the Babashka checks | Verifies script behaviour, not repository content |
| `mise exec -- bb check:public-safe` | Scans generic local-path prefixes plus the external private denylist (`$CC4_DENYLIST` or `$HOME/.config/cc4/denylist.txt`) | Fails loudly with exit `2` when the denylist is missing; matched text is redacted to `file:line` |
| `mise exec -- bb check:public-safe-generic` | Scans generic local-path prefixes only | Partial check; skips the private denylist |

## Engine architecture and five-stop source tour

**Baseline execution and state flow (`last_minute/` runtime):**

```mermaid
flowchart LR
  stdin["JSONL on stdin"] -->|"read-json-line (:bigdecimals true)"| stream["shell.stream"]
  data["7 data files"] -->|"load-rules (Malli + CSV checks)"| cli["shell.cli"]
  cli -->|"passes immutable rules"| stream
  stream -->|"parse-order"| norm["core.normalize"]
  norm -->|"dispatch-order!"| disp["core.dispatch"]
  disp <-->|"lookup / record"| state["core.dispatch-state (HubCapacityBook, SeenOrders)"]
  disp -->|"evaluate-order (8 stages)"| pricing["core.pricing"]
  pricing -->|"board-on-or-before"| temp["core.temporal"]
  pricing -->|"lazy ConcurrentHashMap cache"| routes["core.routes"]
  stream -->|"ordered JSON + flush-per-line"| stdout["JSONL on stdout"]
```

Not shown: optional `--trace` JSONL output and the isolated `ext.*` HTTP capacity-hold demo (volatile in-memory per-hub atoms, separate from `./run.sh`).

For a senior JVM engineer reading the Clojure source for the first time, follow these five stops in order:

1. [cli.clj](src/last_minute/coding_challenge_4/shell/cli.clj) and [data.clj](src/last_minute/coding_challenge_4/shell/data.clj) for CLI entry, startup validation, and eager CSV loading.
2. [domain.clj](src/last_minute/coding_challenge_4/core/domain.clj) and [normalize.clj](src/last_minute/coding_challenge_4/core/normalize.clj) for checked value records, `:post` contracts, and exact whole-number JSON intake.
3. [temporal.clj](src/last_minute/coding_challenge_4/core/temporal.clj) and [routes.clj](src/last_minute/coding_challenge_4/core/routes.clj) for `board-on-or-before` binary search and memoized shortest-path routing.
4. [pricing.clj](src/last_minute/coding_challenge_4/core/pricing.clj) for the flat 8-stage validation and pricing pipeline (`evaluation-stages`).
5. [dispatch_state.clj](src/last_minute/coding_challenge_4/core/dispatch_state.clj), [dispatch.clj](src/last_minute/coding_challenge_4/core/dispatch.clj), and [stream.clj](src/last_minute/coding_challenge_4/shell/stream.clj) for single-writer hub booking, deduplication, and per-line stdout flushing.

## Post-baseline extensions: one-command story

Beyond the judged `./run.sh` baseline, five isolated extensions ground the pickup-side quote engine in Vietnamese operations using free data only. They rely on OpenStreetMap extracts, municipal truck-ban decisions, carrier limits, and open natural language processing (NLP) libraries. Every extension keeps the engine's five invariants intact: no hub-day over-allocation, clock-free core, determinism, data-driven rules, and byte-identical `./run.sh` output. Extension dependencies live strictly in `deps.edn` aliases (`:ext-http`, `:ext-routing`, `:ext-address-nlp`).

Run the entire five-act story in one command (about 5 seconds, explainable in 5 minutes):

```bash
mise exec -- bb ext:story-demo
```

The command walks through five acts in order:

1. **Messy Vietnamese addresses:** parses raw alley and abbreviated addresses while redacting personally identifiable information (PII) via the deterministic gazetteer (`ext.address-nlp`, optional Python fallback via `mise exec -- bb ext:address-eval`).
2. **Hà Nội and Hồ Chí Minh City wards, motorbike limits, and truck bans:** evaluates dated `data/ext/vehicle-fit-boards.json` (`20 kg` and `50 x 40 x 50 cm` motorbike cap, Hà Nội `01/2026/QĐ-UBND` and Hồ Chí Minh City `23/2019/QĐ-UBND` ban windows) and routes over cached OpenStreetMap extracts with GraphHopper `11.1` and a `50 m` snap guard (`truck@07:30=snap-rejected` is expected during peak ban hours; if `.map-cache/` has no extracts, live routing is skipped until you run `mise exec -- bb ext:fetch-osm`).
3. **Delivery-promise target:** applies per-city joint-tuned `p90` last-mile models from `data/ext/promise-policy.json` (Hà Nội `2.20x + 7.0 min`, Hồ Chí Minh City `2.05x + 8.1 min`, beside the `1.45x + 11.2 min` control) with a `10`-minute Service Level Agreement (SLA) grace window and `15,000 VND` credit.
4. **Hardened capacity holds over Jetty 12:** runs a 16-shop concurrent last-room race over Ring + reitit + Muuntaja on Jetty 12 (`ext.http-ring`, virtual threads, shell-owned monotonic server clock, O(1) active-hold indexes, `X-Hold-Durability: volatile-in-memory`) and proves four adversarial invariants live (future caller clock ignored, non-canonical date rejected `400`, mismatched `hold_id` reuse rejected `409`, unknown release rejected `404`).
5. **Live rule-change rehearsal:** raises the motorbike weight cap from `20 kg` to `30 kg` in a temporary JSON copy and reloads with zero code edits, flipping a `25 kg` parcel from truck to motorbike.

Verification commands for the extension layer:

```bash
mise exec -- bb test:http      # 60 assertions: contract, adversarial repros, 64-shop race, concurrent HTTP test.check, hub isolation
mise exec -- bb test:routing   # 223 assertions: dual-city GraphHopper routing and property checks
mise exec -- bb test:address   # 16 assertions: libpython-clj + underthesea + rapidfuzz fallback
mise exec -- bb ext:serve 8080 # starts the local Jetty 12 capacity-hold server on port 8080
```

Five further proposals (third `van` tier, split linehaul and last mile, price-lock window, pickup cut-off and capacity calendar, and late fuel-board correction) stay cut from implementation as documented future proposals in [Future business extensions](docs/extensions/README.md). The legacy Java Development Kit (JDK) `HttpServer` adapter was retired in favour of Jetty 12 after adversarial testing exposed 8 contract failures and client hangs.

## Working with AI

Thomas coordinated the rebuild through `omp` and `herdr`, giving each agent named files and keeping repository-level rules in [`AGENTS.md`](AGENTS.md) and scrubbed task briefs in [docs/ai-briefs/](docs/ai-briefs/README.md). Agents prototyped measurable choices in `$TMPDIR`, drafted ADRs and experiment records, ran Babashka verification scripts, and rebuilt the engine test-first slice by slice. Thomas made every product, policy, and taste decision, reviewed drafts, and approved what entered the repository.

The team checked AI output with `clj-kondo` clock-purity lint, Malli-instrumented tests, byte-identical parity against an independent Python oracle on 1,000,000 orders, Babashka link and publication-safety checks, and read-only reviews by a different vendor's model. One mistake surfaced early when an instruction to keep ADRs short caused agents to strip Context reasoning and book citations. Thomas noticed the thin sections while reading, so the team restored the reasoning and verified citations against book passages. See [Working with AI](docs/working-with-ai.md) for the full log, all six mistakes found, and open items (including Grace's own workflow, still to be added).

## Where to start reading

- Start with [Architectural drivers](docs/drivers.md) for the challenge forces, priority rule, and evidence labels, and [GLOSSARY.md](GLOSSARY.md) for shared domain terms (`shop`, `depot`, `hub`, `board`, `hub capacity book`, `seen orders`).
- Read the [Architecture Decision Records](docs/decisions/) (`0001` through `0009`) for the language, value records, dated board lookup, contracts, libraries, single-writer output order, scaling analysis, doc linking, and rule placement.
- Inspect [Experiment records](docs/experiments/) alongside their runnable [spikes](dev/spikes/) to verify cited numbers.
- Read [Working with AI](docs/working-with-ai.md) and the scrubbed [agent briefs](docs/ai-briefs/README.md) for how the team used and checked AI tools.
- Read [Future business extensions](docs/extensions/README.md) for post-submission proposals and [`AGENTS.md`](AGENTS.md) for coding-agent boundaries and architectural guards.
