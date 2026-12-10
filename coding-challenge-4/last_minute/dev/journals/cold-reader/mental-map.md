# A Java engineer’s map of the quote engine

The submitted engine is one sequential JVM process: load a rules snapshot, calculate a quote, reserve capacity in arrival order, remember the first result, and flush one JSON line. Clojure supplies immutable values and small functions; Java supplies the readers, writers, dates, maps, priority queue, HTTP server and virtual threads. The optional HTTP hold demo is a separate application, not a concurrent front end to the stdin dispatcher. Its WAL helpers are not connected to HTTP startup or writes.

Reader: senior Java/Spring/JFR engineer learning Clojure. Surface: cold-reader report. Lifetime: this repository snapshot. Diagrams: implementation-derived runtime sequences, not proposed architecture or recorded call traces.

Reading boundary: started with README.md, AGENTS.md and GLOSSARY.md, then the challenge brief at ../README.md. Inspected all twelve production namespaces, all engine test namespaces, build/task configuration, checks, ADRs and relevant experiment/extension records inside last_minute. No sibling source or documentation was inspected beyond the brief. Authorized runners accessed their sibling data, example and load fixtures. No prior conversation, archived review or memory was used as evidence. Clojure reference pages were consulted only to resolve language semantics.

All repository references below are relative to `last_minute/`. `core/`, `shell/` and `ext/` abbreviate `src/last_minute/coding_challenge_4/` plus the named directory. `tests/` abbreviates `test/last_minute/coding_challenge_4/`; `checks/` abbreviates `scripts/last_minute/coding_challenge_4/checks/`. File-and-line references describe opened source. **Observed** means a run in this audit; **reported** means repository documentation; **inferred** means reasoning or arithmetic, not another measurement. The companion `confusions.toon` contains the reading problems, ordered by severity rather than discovery time.

## 1. Layers, modules and Clojure idioms

### The dependency rule to hold in your head

There is no Spring container. `shell.cli/-main` is the composition root. It passes the rules value into the stream; the stream creates run state and passes both into dispatch. Functions receive dependencies explicitly, including the route-resolver function and the two storage-protocol implementations. A namespace is closest to a Java package plus a class of module-level functions, not an instantiated service.

The call permissions below describe the observed dependency direction, not an enforced module system. Core does not require shell or ext. The lint rule blocks selected clocks and I/O in `core.*`; it does not enforce every dependency edge or prove referential transparency. In particular, dispatch and the memoized route resolver mutate Java maps inside core.

### Domain and calculation modules

| Namespace | Owns; inputs → outputs | Engine namespaces it calls | Java analogue and boundary |
| --- | --- | --- | --- |
| `core.domain` (`domain.clj:7–61`) | Unit records, checked constructor functions, internal-keyword ↔ wire-name tables; nonnegative fixed-width integer → `MoneyVnd`, `WeightGrams`, `DistanceKm`; hub components → `HubKey` | None; Malli declarations only | Immutable value classes resembling Java records, with map operations as well as named fields. Generated `->MoneyVnd` and `map->MoneyVnd` are not the checked `money-vnd` wrapper. `HubKey` is declared but not used by the dispatcher. |
| `core.normalize` (`normalize.clj:55–163`) | One administrative-name normalization function; exact positive whole-number classification; raw order map → parsed map with `LocalDate`, raw address fields, optional checked weight, and dimensions union | `domain` | Boundary mapper plus validation-result values. Invalid measurements deliberately survive parsing until their validation stage. `parse-address` does not normalize names; pricing does. |
| `core.temporal` (`temporal.clj:9–43`) | Explicit date operations; boards → sorted parallel arrays; index + query date → latest board or nil | None | `LocalDate` helpers and `Arrays.binarySearch`, like a floor-entry lookup without per-call sequence creation. Arrays are treated as immutable by convention; the record does not freeze their contents. |
| `core.routes` (`routes.clj:11–84`) | Undirected shortest distance; adjacency + normalized depot pair → integer km/nil; resolver closure → `DistanceKm`/nil | `domain` | Dijkstra using `HashMap` and `PriorityQueue`; a closure captures a `ConcurrentHashMap` cache and private miss sentinel. Lazy memoization, not the eager all-pairs table described in ADR 0006. |
| `core.pricing` (`pricing.clj:14–250`) | Ordered validation, merger address conversion, lane, chargeable weight, vehicle, money and transit calculations; rules + parsed order + resolver → rejected map or priced candidate | `domain`, `normalize`, `routes`, `temporal` | Stateless application calculation split into functions, with an ordered fail-fast pipeline. No capacity is booked here, despite the final stage’s `price-and-capacity` name: that stage only rejects weight exceeding the order-day limit. |

Rules and priced candidates are plain maps, not records. Maps evolve shape as stages add keys. `evaluate-order` starts with rules/order/era facts, then passes the context through eight functions. `reduced` stops the fold on rejection. This is a sequential `for` loop with an accumulator and `break`, not parallel Java Stream reduction (`pricing.clj:220–250`). There is no schema describing every intermediate context or the complete priced candidate.

### State ownership and delivery modules

| Namespace | Owns; inputs → outputs | Engine namespaces it calls | Java analogue and boundary |
| --- | --- | --- | --- |
| `core.dispatch-state` (`dispatch_state.clj:8–42`) | `HubCapacityBook` and `SeenOrders` protocols; daily used grams and first wire result; lookups → grams/result; writes → updated total/result | None | Two interfaces implemented by small classes wrapping ordinary `HashMap`s. The protocol does not supply locking, durability or first-write-wins enforcement. Those properties depend on the caller’s single-writer discipline. |
| `core.dispatch` (`dispatch.clj:14–211`) | Per-run state composition; first-result deduplication; first-fitting pickup day; permanent capacity booking; wire quotes; pure reference reducer | `domain`, `pricing`, `routes`, `dispatch-state`, `temporal` | A single-threaded stateful service plus a value-in/value-out reference implementation. `!` advertises effects; it is a naming convention, not a compiler guarantee. JSON presentation conversion also lives here. |
| `shell.data` (`data.clj:17–225`) | Startup file I/O, JSON schemas, CSV checks, normalized lookup maps, fees, dates, road adjacency and board indexes; folder → rules map or exception | `domain`, `normalize`, `temporal` | Configuration loader/assembler with Bean-Validation-like shape checks. Six JSON files use Malli; CSV uses custom checks. Brief-promised cross-file invariants are mostly trusted. |
| `shell.stream` (`stream.clj:12–68`) | Exact-decimal JSON codec and sequential line loop; rules + reader + writer → number of nonblank orders processed; stdout/trace effects | `dispatch`, `normalize` | Jackson mapper plus explicit `BufferedReader`/`BufferedWriter` loop. No accumulation of all input or output lines. A fresh run state is created per stream invocation. |
| `shell.cli` (`cli.clj:24–73`) | Argument parsing, rules loading, UTF-8 stream ownership, trace target and fatal error handling; argv/stdin → stdout/stderr and process exit | `shell.data`, `shell.stream` | `public static void main`, not Spring Boot. `:gen-class` supports the jar entry class. `with-open` supplies resource closure. |

### Optional extension modules

| Namespace | Owns; inputs → outputs | Engine namespaces it calls | Java analogue and boundary |
| --- | --- | --- | --- |
| `ext.capacity-hold` (`capacity_hold.clj:12–130`) | Policy map; hold lifecycle; pure `[state policy capacity command] → [next-state result]`; independent EDN WAL append/replay helpers | None | Immutable state reducer plus a file utility. The HTTP server calls the reducer, not the WAL helpers. Same namespace contains both pure calculations and I/O, outside the core lint scope. |
| `ext.http-server` (`http_server.clj:24–257`) | Loopback JDK HTTP server; one atom per `[vehicle normalized-hub]`; holds, booking, release, state reads and price previews; demo clients | `domain`, `normalize`, `pricing`, `temporal`, `ext.capacity-hold`, `shell.data` | `HttpServer` handlers on a virtual-thread executor; `ConcurrentHashMap<Key, AtomicReference<HubState>>` is the closest Java model. CAS orders competing updates by successful commit, not by network arrival. No integration with the baseline capacity book or seen-order index. |

The HTTP endpoints are `/holds`, `/holds/book`, `/holds/release`, `/hub-state` and `/quote-preview`. A preview returns price/lane without booking capacity, pickup date or promised date. Preview capacity checks concern an individual parcel’s order-day limit, not remaining held or confirmed room. Expiry uses caller-supplied epoch seconds. No server clock or expiry timer is involved.

There are no refs or `dosync` in the twelve production namespaces. The docs compare an experimental STM implementation. A ref plus `dosync` would coordinate changes to several immutable references with retrying transactions; it is not simply another spelling of `synchronized`, and it does not establish request order or durable commit.

### Build, checks and tests

`mise.toml:1–5` pins tools; `deps.edn:1–10` declares runtime libraries and test/build aliases. The Clojure CLI version and Clojure language-library version are separate pins. Babashka reads `bb.edn` and runs the checks; the engine itself runs on the JVM. Think of Babashka as the build-task runner, not the submitted application runtime. `build.clj:11–22` creates a dependency basis, deletes/recreates target output, copies source, AOT-compiles the CLI and creates an uberjar. It must not be run during a read-only review.

All check modules below live under namespace prefix `last-minute.coding-challenge-4.checks`. They are development tools, not pricing dependencies.

| Module | Inputs → outputs; internal calls | Java/tool analogue |
| --- | --- | --- |
| `cli` (`cli.clj:31–113`) | Mode/root args → doc and/or publication-check messages and exit; calls `doc-links`, `heading-links`, `public-safe` | Task dispatcher. Default `bb check` means docs only, not engine acceptance. Its help text incorrectly says source/tests are empty. |
| `doc-links` (`doc_links.clj:28–130`) | Docs tree → link, ADR↔experiment symmetry and experiment-field findings | Structural documentation validator. Does not judge evidence or numbers. |
| `heading-links` (`heading_links.clj:84–186`) | Entry docs and docs tree → local-link/heading findings | Markdown anchor checker, including fence handling and cached headings. |
| `public-safe` (`public_safe.clj:29–103`) | Root + external denylist/generic mode → redacted locations and exit | Publication grep wrapper; full scan needs private configuration. Not run in this audit. |
| `engine` (`engine.clj:10–46`) | Optional test namespace args → clj-kondo lint, instrumented tests and reflection-warning failure | Maven/Gradle test-and-lint task. Reflection is rejected by checking captured compiler output. |
| `worked-examples` (`worked_examples.clj:14–58`) | Data/example paths → fresh-process results for each official block, key-order/integer-output checks | Black-box acceptance harness. Calls `run.sh --setup-only` first. |
| `load-bench` (`load_bench.clj:21–88`) | Load path + optional `--with-oracle` → elapsed time, line count, digest and parity | Offline acceptance benchmark. Temp outputs are deleted; setup is excluded from its timed region. |
| `test-checks` (`test_checks.clj:50–135`) | Temp seeded doc/denylist fixtures → exit-code/redaction assertions | Tests of the check tools themselves. Not engine tests; not run here. |

All test modules live under `last-minute.coding-challenge-4`. They use `clojure.test`: `deftest` ≈ JUnit test method, `is` ≈ assertion, `testing` ≈ named test context.

| Test module | Behavior covered; production calls |
| --- | --- |
| `normalize-test` | Prefixes, Unicode, checked values, exact decimals and dimension union; `domain`, `normalize` |
| `pricing-and-precedence-test` | Three roundings, wrong-unit failure, rejection priority, shifted merger date; `domain`, `normalize`, `pricing`, `shell.data` |
| `temporal-and-data-test` | Floor-board lookup and selected startup failures; `temporal`, `shell.data`; temp copies of fixtures |
| `routes-dispatch-and-compat-test` | Indirect shortest routes, capacity slips, both backward-compatibility rules, duplicates; `routes`, `dispatch`, `normalize`, `temporal`, `shell.data` |
| `cli-and-flush-test` | Wire order/integer numbers, live-pipe progress before EOF, caller-relative data and trace byte identity; `shell.stream`, `shell.data`, subprocess `run.sh` |
| `purity-contract-test` | Temporary snippets prove the configured lint hook rejects `LocalDate/now` and allows explicit parsing |
| `ext-capacity-hold-and-http-test` | Pure hold expiry/booking/replay; HTTP last-room race, immediate reads and booking; `ext.*`, `shell.data` |
| `test-runner` (`test_runner.clj:12–38`) | Discovers `_test.clj` files, requires namespaces, enables Malli instrumentation, runs tests, removes instrumentation, shuts down future pools and sets failure exit |

The seeded property test compares mutable dispatch with the pure reference on 100 generated sequences (`routes_dispatch_and_compat_test.clj:144–162`). That is useful state-machine equivalence evidence, but both dispatchers share pricing; it is not an independent oracle. The Python black-box comparison supplies a different check.

### Idioms I needed to look up

I used the official references linked below. The table records the lookup, its local meaning and whether the code made that meaning clear. Familiar Java APIs such as `LocalDate` and `PriorityQueue` did not need a language lookup.

| Idiom and first useful location | Translation for this reader | Was the use clear? |
| --- | --- | --- |
| `ns`, `:require … :as`, `:import`; `pricing.clj:1–10` | Module declaration, namespace aliases and imported JVM classes. Hyphens in namespace names map to underscores in file/class names. | Calls are readable once the naming translation is known; no local onboarding note explains it. |
| `def`, `defn`, `defn-`, `^:private`; `normalize.clj:15–55` | Vars holding values/functions; private module helper. Neither `def` nor privacy is a Java object field declaration. | Small functions are clear. Distinguishing a Var from its function value needed the reference. |
| Keywords as lookup functions, namespaced keywords, sets as predicates; `domain.clj:25,36–61`, `pricing.clj:124` | `(:weight order)` is lookup; `:reason/bad-weight` is a namespaced value, not a Java enum class; `#{…}` can test membership. | Wire maps explain states. Callable-set syntax is unexplained. |
| `nil`, truthiness, `if-let`, `when`, `when-not`, `some?`; `routes.clj:36–41,76–84` | Only nil and false are falsey. Zero and empty collections are truthy. `if-let` tests the bound value; `some?` means non-nil. | Important for valid zero-km distances. Explicit `some?` in the resolver helps. |
| `{:keys […] :as ctx}`, vector destructuring, `_`, `&`; `pricing.clj:124`, `dispatch.clj:155`, `cli.clj:52` | Extract fields/elements, retain the whole context, ignore a binding, accept rest arguments. | Short stage signatures are helpful; the complete evolving context shape is missing. |
| `#(…)`, `%`, first-class function values and multiple arities; `pricing.clj:231–250` | Lambda, implicit argument, injected function, overloaded argument counts. | The route-resolver parameter teaches dependency injection better than another protocol would. |
| `->`, `->>`; `normalize.clj:68`, `test_runner.clj:14–23` | Compile-time insertion into first/last argument position. No concurrency is created. | Clear pipelines after expansion; the word “threading” would mislead a Java newcomer without that warning. |
| `assoc`, `assoc-in`, `update`, `update-in`, `conj`, `get-in`; `data.clj:130–138`, `capacity_hold.clj:89–93` | Return new structurally shared collections; unlike `Map.put`, they do not mutate the old map. `conj` appends to these vectors. | State reducer is readable when the returned map is treated as a new value. |
| `reduce`, `reduce-kv`, `reduced`; `pricing.clj:244–250`, `capacity_hold.clj:29–45` | Sequential fold; map-entry fold; early termination. Equivalent to a loop with accumulator and break. | Ordered stage vector is clear; `reduced` needed lookup. Not a Java parallel-stream reduction contract. |
| `loop`/`recur`; `dispatch.clj:72–80`, `stream.clj:31–44` | Compiler-checked tail loop with new local values, not recursive stack growth. | Very clear after lookup. The pickup loop’s potentially growing number of probes needs a performance warning. |
| Lazy `map`/`line-seq`, eager `mapv`, `into`, `doall`, `doseq`; `data.clj:111`, `capacity_hold.clj:124–130` | Lazy sequences defer work; `mapv` materializes a vector; `into` collects; `doall` realizes before closing a reader; `doseq` is an effects loop. `(map f)` without a collection returns a transducer; `(map f coll)` returns a lazy sequence. | The resource scopes are correct to read. Why CSV needs `doall` is not explained locally. |
| `fnil`; `data.clj:149–150`, `capacity_hold.clj:93` | Substitute an initial value when the updater receives nil, like `computeIfAbsent` initialization without mutation. | Compact but not self-explanatory; one expanded example would help. |
| `defrecord`, `->Type`, `map->Type`; `domain.clj:7–26` | Named immutable map-like values and generated constructors. Similar to Java records, but fields can be assoc-ed and extra keys added. | Units are clear; checked wrapper versus unchecked generated constructors is not taught. |
| `defprotocol` and `deftype`; `dispatch_state.clj:8–42` | Interface-like operations plus concrete JVM implementation classes. Protocol dispatch uses the first argument and can be extended to existing types. | Best small idiomatic boundary in the code. The scheduling precondition matters more than interface syntax. |
| `reify`; `routes.clj:14–17`, `http_server.clj:69` | Anonymous implementation of a Java interface, capturing lexical context. | Immediately familiar as an anonymous `Comparator` or `HttpHandler`. |
| `^long`, `^String`, `^objects`, array-class string, `set! *warn-on-reflection*`; `temporal.clj:18–28` | Compiler/interop hints, primitive representation and Java array types; not general static validation. | Familiar performance intent; array type-hint spelling needed lookup. |
| `(.g weight)`, `(Class.)`, `(Class/staticMethod …)`; `pricing.clj:26`, `routes.clj:30` | Java field/member access, construction and static invocation. | Clear once syntax is learned. Record fields are not Java record accessor methods even when the shorthand looks similar. |
| `doto`; `dispatch.clj:46–59` | Mutate/configure the same object and return it. Unlike `->`, the next expression does not receive the previous method’s result. | Particularly good for the ordered `LinkedHashMap`; no need for a custom builder. |
| `:pre`/`:post`, `%` in postconditions, `int?`; `domain.clj:12–22`, `normalize.clj:80–110` | Assertion-backed runtime checks when compiled in; `%` is the returned value; `int?` means fixed-precision integer, not specifically Java `Integer`. | Unit intent is clear. Generated constructors, compilation-time assertion settings and signed-long limits weaken a Java “validated type” reading. |
| Malli vectors and `m/=>`; `normalize.clj:23–45,163` | Schemas are data; `m/=>` declares a function contract for instrumentation, not a Java signature or unconditional per-call validation. | Must follow `test-runner` to understand when active. This distinction deserves an entry in the glossary. |
| `with-open`, `try/finally`; `cli.clj:59–69` | Try-with-resources; reverse-order closure. | Clear. Trace-to-stderr deliberately flushes rather than closing the process’s stderr stream. |
| `binding [*out* *err*]`; `cli.clj:56,71` | Scoped dynamic thread binding of a Var, not changing stdout globally and not Spring DI binding. | The redirection intent is clear; the dynamic-Var mechanism needed lookup. |
| `atom`, `@`, `swap!`, `reset!`; `http_server.clj:48–51,86–95` | AtomicReference-like value, dereference, retrying CAS update, unconditional replacement. | State placement is clear. Resetting a result atom inside `swap!` is an unexpected side effect in a retryable updater; not an idiom I would teach without explaining the private result channel. |
| `future`, deref with timeout, `promise`, `shutdown-agents`; `http_server.clj:194–210,247–252`, `cli_and_flush_test.clj:47–80` | Async task/Future.get, timeout, one-shot completion cell, shared pool shutdown. | Familiar after lookup. The server’s virtual-thread executor and the client-side future pool are different executors. `@(promise)` is an intentional indefinite wait in serve mode. |
| EDN and `pr-str`/`edn/read-string`; `capacity_hold.clj:111–130` | Data notation and serialization/deserialization of command values; not an evaluator or a rule engine. | WAL syntax is simple. There is no external EDN policy loader in the current extension; policy is a literal Clojure map. |
| `ref`/`dosync` and `locking`, discussed in extension/experiment docs | Retrying coordinated in-memory transactions versus a JVM monitor. Neither grants durability or arrival order. | Clear after reference lookup; the documents’ prototype comparisons can make these look active in the delivered source when they are not. |

Lookup sources: [special forms and destructuring](https://clojure.org/reference/special_forms), [evaluation](https://clojure.org/reference/evaluation), [datatypes](https://clojure.org/reference/datatypes), [protocols](https://clojure.org/reference/protocols), [Java interop](https://clojure.org/reference/java_interop), [threading macros](https://clojure.org/guides/threading_macros), [atoms](https://clojure.org/reference/atoms), [refs and transactions](https://clojure.org/reference/refs), and [core API](https://clojure.github.io/clojure/clojure.core-api.html). The API page served during this read identifies itself as 1.12.4; the engine pins 1.12.7. I used established semantics, not a claim of patch-version equivalence.

## 2. Whole-run paths and state mutation

### One order from stdin to flushed stdout

Scope: function-level baseline sequence, one JVM. Solid arrows below mean calls/messages; dashed arrows mean returns only. The diagram is reconstructed from source, not a runtime trace.

```mermaid
sequenceDiagram
    participant In as stdin reader
    participant S as shell.stream
    participant N as core.normalize
    participant D as core.dispatch
    participant P as core.pricing
    participant B as dispatch-state maps
    participant Out as stdout writer
    In->>S: BufferedReader.readLine returns complete JSON text
    S->>S: read-json-line decodes with exact decimals
    S->>N: parse-order(raw)
    N-->>S: parsed order, invalid measurements retained
    S->>D: dispatch-order!(rules, state, order)
    D->>D: dispatch-order-with-trace!
    D->>B: lookup-first(order-id)
    B-->>D: first result or nil
    alt order-id already recorded
        D->>D: assoc duplicate true without pricing or booking
    else first arrival
        D->>P: evaluate-order with run route resolver
        P-->>D: rejected result or priced candidate
        opt quoted candidate
            D->>D: find-pickup-day probes hub and capacity for each day
            D->>B: used-weight then record-weight! on first fitting day
            D->>D: plus-days, make-wire-quote
        end
        D->>B: remember-first! stores quoted or rejected wire result
    end
    D-->>S: first of [wire-quote, trace-map]
    S->>D: wire-map->ordered-java-map via write-quote-json
    D-->>S: LinkedHashMap in wire member order
    S->>S: Jsonista writes JSON string
    S->>Out: write string, newLine, flush
```

Not shown: individual pricing helpers, Java I/O constructor calls, blank-line skipping, fatal errors and opt-in trace output. The complete engine function chain is expanded next.

1. `run.sh` resolves the data directory relative to the caller, locates the pinned Java and `exec`s the jar. `shell.cli/-main` calls `parse-args`, then `shell.data/load-rules`, constructs UTF-8 65,536-character buffered reader/writer objects, and selects `process-stream-fast!` or `process-stream-traced!`.
2. `process-stream-fast!` calls `dispatch/make-stream-state` once, then `BufferedReader.readLine` for each line. Blank lines are ignored. For an order line, `read-json-line` calls Jsonista with keyword keys and `:bigdecimals true`.
3. `normalize/parse-order` calls `parse-pos-whole`, `domain/weight-grams` when valid, `LocalDate/parse`, `parse-address` for both endpoints, and `parse-dimensions`. `parse-dimensions` calls `parse-pos-whole` on each supplied dimension. No business rejection is emitted yet.
4. `dispatch-order!` calls `dispatch-order-with-trace!`, then selects its first return value. `lookup-first` runs **after parsing**, but before pricing. A repeated ID returns the first stored result with `duplicate=true`, even if the new weight/address payload differs. Repeated rejected orders are replayed too.
5. A first ID calls `pricing/evaluate-order`. `temporal/on-or-after?` computes the merger and road-rule eras from `created-at`. The stage vector executes in this exact order:

| Stage | Calls and result |
| --- | --- |
| `stage-fuel-board` | `temporal/board-on-or-before` on order date; reject NO_PRICE_BOARD if absent |
| `stage-provinces` | `normalize-name` for both provinces; reject UNKNOWN_PROVINCE before any district/weight error |
| `stage-pre-merger-districts` | Blank-district checks on both addresses, only in the old era |
| `stage-weight` | Reject nil weight as BAD_WEIGHT |
| `stage-dimensions` | Reject `:dims/invalid` as BAD_DIMENSIONS |
| `stage-resolve-addresses` | Post-merger: `resolve-post-merger-address` normalizes province/district/ward and looks up old/new mapping; choose from-address error before to-address error. Pre-merger: normalize districts without converting addresses |
| `stage-route` | Before roads: nil distance. After roads: captured resolver → pair cache → `shortest-route-km` → `dijkstra-km` → `make-min-queue`/`relax-neighbors!` on a miss; reject NO_ROUTE if absent |
| `stage-price-and-capacity` | `determine-lane`; choose vehicle from distance or lane; `chargeable-weight-g` → `volumetric-weight-g` if dimensions exist; `hub-name-for-day` and `daily-capacity-g` → board lookup on order date; reject TOO_HEAVY; otherwise `compute-base-fee`, `compute-fuel-surcharge`, `compute-total`, transit/extra-day arithmetic |

6. A rejected first arrival goes through `make-wire-quote` with nil quote fields and `domain/reason->wire`; `remember-first!` stores the result. It books no capacity.
7. A quoted candidate calls `first-eligible-day`, then `find-pickup-day`. Each iteration calls `hub-slot`, `pricing/hub-name-for-day`, `used-weight`, `capacity-for-day` → `pricing/daily-capacity-g` → `board-on-or-before`. On a full day, `temporal/plus-days` advances by one; on a fitting day, `record-weight!` adds grams. Hub identity is recalculated for every candidate day, so a pre-merger motorbike order can slip into the merged province’s book without being repriced.
8. `temporal/plus-days` adds total transit days to pickup day. `domain/lane->wire`, record field access and `LocalDate.toString` produce wire values. `make-wire-quote` constructs the 12 contract fields. `remember-first!` stores the result before any output write.
9. The dispatcher also builds a trace map even on the fast path. `write-quote-json` calls `wire-map->ordered-java-map`, then Jsonista serialization. The stream calls `.write`, `.newLine`, **`.flush` after this quote**, before reading the next order. EOF causes a final flush too (`stream.clj:35–44`).
10. The traced loop uses the same state/decisions, flushes stdout first, then writes and flushes trace JSONL (`stream.clj:55–67`). The trace target is stderr or an opened file. A slow trace sink delays the next order. A trace-write failure can occur after the corresponding quote was already emitted.

Concrete contract example: `order-0001`, dated 2025-06-30, 1,500 g from Bình Dương to Hồ Chí Minh, gives SAME_REGION/truck, base 35,000, surcharge 1,050, total 36,000, pickup 2025-06-30 and promised 2025-07-02. These values come from the brief; the official worked-example runner passed the block in this audit. This is not a newly captured per-function trace.

### Where state lives

| State | Lifetime, representation and writer | Meaning of mutation |
| --- | --- | --- |
| Rules | One CLI run; nested maps/sets, LocalDates and board arrays returned by `load-rules` | Constructed before input; not reloaded mid-run. Board arrays remain technically mutable if exposed. |
| Hub capacity book | One stream invocation; `HashMapCapacityBook` wraps a Java `HashMap` keyed by `[slot normalized-hub LocalDate]` | Only the stream’s dispatcher calls `record-weight!`; no atom, STM or synchronization. Booked grams never expire in the baseline. |
| Seen orders | One stream invocation; `HashMapSeenOrders` maps ID → first 12-field wire map | Dispatcher records all first results, including rejects. No eviction, persistence or cross-run deduplication. |
| Route cache | Resolver closure created in `make-stream-state`; `ConcurrentHashMap` keyed by sorted undirected depot pair | First lookup computes/publishes `DistanceKm` or miss sentinel. Same-depot zero bypasses cache. Thread-safe publication is not single-flight computation under concurrent callers. |
| Current order | Stack/local bindings and successive immutable context maps | `assoc`/`update` create new values; no mutation of the original parsed order |
| Output buffers | Java readers/writers owned by CLI | Synchronous writes/flushes. Flush means visibility toward the OS/consumer, not durable storage or a consumer acknowledgement. |

The two state maps are not updated atomically with stdout. A failed process loses them; a restart begins empty. That is compatible with run-scoped challenge semantics, not a durable production service guarantee.

`quote-orders-pure` (`dispatch.clj:149–211`) carries `{:cap … :dedup … :out …}` through a reducer rather than mutating the store adapters. It retains the entire result vector and is a test/reference path, not the streaming path. Its locally captured route cache still mutates internally, so “pure” describes observable returned behavior rather than banning all internal Java mutation.

### Startup: data loading and validation

Scope: baseline startup, function level. Every arrow names a call or data transfer.

```mermaid
flowchart TD
    R["run.sh"] -->|"checks jar freshness and locates Java"| J["shell.cli/-main"]
    J -->|"parse-args selects folder and trace target"| L["shell.data/load-rules"]
    L -->|"read-json-file or direct Jsonista reads"| F["six JSON files"]
    F -->|"decoded values"| V["validate! with Malli schemas"]
    L -->|"load-mapping reads header and common effective date"| C["mapping.csv"]
    C -->|"normalize-name and reduce build mapping indexes"| M["old/new ward and province maps"]
    V -->|"normalize names and transform units and keys"| A["fees, regions, provinces, adjacency"]
    V -->|"parse-date and make-board-index"| B["fuel and capacity sorted arrays"]
    A -->|"assemble rules map"| S["rules snapshot"]
    B -->|"attach dated indexes"| S
    M -->|"attach merger date and address maps"| S
    S -->|"process-stream creates state and lazy route resolver"| I["first stdin read"]
```

Not shown: detailed schema fields, Java class loading and missing-file/malformed-data exception paths. No eager all-pairs routing happens along this path.

`load-rules` reads fees, provinces, regions, fuel boards, capacity boards, roads and mapping exactly once per application startup. JSON keys are keywordized except name-keyed regions and capacity maps, which keep string keys until normalization. It converts capacity kg to grams, external lane/vehicle strings to internal keywords, effective dates to LocalDate, and roads to a bidirectional adjacency map. `load-mapping` realizes CSV rows while the reader is open, checks the exact header, nonempty body and one shared merger date, then builds three lookup maps.

Validation is narrower than “all seven with Malli”: six JSON shapes use Malli; CSV uses custom checks. Completeness, nondecreasing capacities, coherent mappings and other promises in brief §2.1 are generally assumed. Equal effective dates are not rejected, and binary search has no documented winner for ties; ADR 0003 explicitly leaves that question open. Extra metadata fields are accepted by open schemas, but ignored during conversion; accepting `published_at` does not implement bitemporal rules.

The wrapper is another implementation/doc mismatch. `run.sh:84–98` requires an already-installed `mise`, invokes ordinary inherited `mise install` only for setup, and may rebuild target output. It does not set the folder-isolation variables promised by ADR 0001. Setup during this audit reported 12 inherited tools, not just the four local pins; all were already installed. I did not inspect parent configuration or test a clean install.

### Extension: HTTP capacity holds

Scope: implemented optional HTTP application, function level. Solid arrows mean calls/messages; dashed arrows mean returns.

```mermaid
sequenceDiagram
    participant Main as ext.http-server/-main
    participant Data as shell.data
    participant HTTP as JDK HttpServer
    participant Map as hub-atoms ConcurrentHashMap
    participant A as one hub atom
    participant Hold as ext.capacity-hold
    participant Shop as HTTP caller
    Main->>Data: load-rules(data-dir)
    Data-->>Main: rules snapshot
    Main->>HTTP: start-server!, contexts, virtual-thread executor, start
    Shop->>HTTP: hold request with hub, day, weight and explicit now
    HTTP->>HTTP: read-body-json, parse-vehicle, normalize-name, hub-capacity-g
    HTTP->>Map: hub-atom lookup or putIfAbsent([vehicle, hub])
    Map-->>HTTP: atom of immutable confirmed and holds maps
    HTTP->>A: swap! retryable updater
    A->>Hold: apply-command(state, policy, capacity, command)
    Hold-->>A: next-state and result
    A->>A: CAS replacement; retry if another writer won
    HTTP->>HTTP: read private result atom
    HTTP-->>Shop: send-json! with held/booked/conflict result
    Shop->>HTTP: hub-state query with explicit now
    HTTP->>A: deref current hub snapshot
    HTTP->>Hold: confirmed-weight-g and active-held-weight-g
    Hold-->>HTTP: confirmed and unexpired held grams
    HTTP-->>Shop: remaining capacity JSON
```

Not shown: release and preview request branches, malformed-request behavior, demo client futures and response-stream closure. There is deliberately no WAL arrow: the implemented HTTP path never appends or replays one.

`start-server!` creates a fresh hub map every time. A request constructs a command, then runs `apply-command` inside `swap!`. A successful CAS publishes a new immutable hub value; a competing handler retries the calculation. The updater also `reset!`s a private request-result atom. Because that atom is per request and the final successful iteration overwrites it, the pattern is not evidence of a demonstrated response race here. It is nevertheless a side effect inside a function that Clojure’s atom guidance says should be side-effect-free.

Holds reserve a specific caller-chosen day; this extension does not search for another pickup day. `confirmed-weight-g` reads permanently booked grams. `active-held-weight-g` scans all holds and counts only matching-day entries with status held and `now < expires-at`. Account limits scan active holds across days of this hub. Limits are not global across hubs, and default anonymous requests share one account name. Expired records are not automatically deleted; a later explicit time can make a held record inactive without changing its stored status. Booking at or after expiry writes expired status. Release of any stored held entry writes released status, even after its expiry. The proposal’s lifecycle diagram is not an exact diagram of these implemented branches.

The policy is a literal map with duration, overbooking, account cap and a `backfill-expired?` field (`capacity_hold.clj:12–16`). The last field is never read. There is no policy schema, external policy file loader, version pin in WAL commands, expiry index or STM adapter in current `src`. The HTTP weight path casts with `long`, unlike baseline exact whole-number validation. Validity and error responses must not be assumed from the baseline’s stronger parser.

### WAL replay: implemented helper, not server recovery

Scope: standalone file helpers as exercised by the unit test. Every edge is an actual helper/data relationship, not a proposed HTTP integration.

```mermaid
flowchart LR
    T["caller or test supplies command"] -->|"append-wal! serializes with pr-str"| W["FileWriter append, newline, flush and close"]
    W -->|"stores EDN command lines"| F["WAL file"]
    F -->|"replay-wal opens UTF-8 line reader"| E["edn/read-string per nonblank line"]
    E -->|"reduce calls apply-command with supplied policy and fixed capacity"| S["next hub state"]
    S -->|"next reducer accumulator"| E
    S -->|"return after final line"| C["caller receives rebuilt state"]
```

Not shown: any running HTTP server, because no integration exists; fsync, replication, snapshots and damaged-tail handling, because none is implemented.

The unit test appends commands itself and compares replayed state with a pure command sequence (`ext_capacity_hold_and_http_test.clj:19–60`). A missing WAL file returns empty state. Replay uses the caller’s current policy and one fixed capacity for every command; policy/capacity versions are not recorded. `FileWriter.flush`/close is not fsync. A malformed or truncated EDN line is not explicitly recovered. Successful helper replay does not demonstrate restart recovery of acknowledged HTTP bookings.

## 3. Design choices: rationale, implementation and Java comparison

Java alternatives below are plausible defaults for the stated Spring/concurrency background, not claims that all Java teams choose them. Java can implement the same immutable snapshot, exact arithmetic and single writer.

| Choice and documentary reason | Does code match? | Plausible Java default; cost here |
| --- | --- | --- |
| **Checked unit records**, ADR 0002:8–14,24–32. Catch grams passed as money under hurried edits; reported warmed representation overhead is 2.4%, below the experiment’s 5% threshold. | Mostly. Three unit records and explicit boundary assertions are used. Capacity map keys are vectors as the ADR requires. `HubKey` remains unused. `^MoneyVnd` is not a static type check; generated constructors/assoc can bypass checked wrappers. | Primitive `long` DTO fields plus Bean Validation are concise but allow money/weight confusion after parsing. Java record wrappers provide a close equivalent with extra types/accessors. Clojure avoids a service/class hierarchy but still pays constructor/schema maintenance. |
| **One arrival-ordered writer**, ADR 0006:8–22,60–64. First-fit pickup and first-result dedup depend on order; atomicity alone does not select the right winner. | Yes in the CLI. The stream is sequential and only it mutates the two ordinary maps. HTTP atom/CAS semantics are separate, not a replacement for this arrival-order guarantee. | Concurrent Spring requests with `ConcurrentHashMap`, locks or database transactions can prevent lost updates but still choose winners by scheduling. A sequence/queue plus one owner or ordered commit stage would restore semantics, adding coordination unnecessary at this load. |
| **Judge data folder is truth**, ADR 0003:8–24,39–45. Judges replace fees, boards, mappings, dates and roads. Load one snapshot, not per-order files. | Yes for value sourcing. Loader builds all values from the seven files. Validation mechanism is overstated in the docs: CSV is not Malli-validated, and cross-file promises are trusted. | Spring configuration beans or a database are possible. Bundling example business values would violate the challenge; per-order database access adds latency, failure modes and snapshot consistency work. An immutable Java configuration object would cost little beyond equivalent loader code. |
| **Explicit time**, ADR 0003:41–44 and ADR 0004:53. Historical order dates choose prices/rules; candidate pickup dates choose capacity. | Yes on the inspected paths. LocalDate arguments flow into shared floor lookup. Core lint blocks named clock APIs, not every indirect source of time. Holds also take explicit event time. | Injected `Clock` is conventional Java testability, but calling `clock.instant()` still uses processing time unless the algorithm passes the business date. Here an explicit LocalDate is both simpler and more correct. |
| **Plain EDN extension policies**, ADR 0009:8–16,95–103. Developers own policies and releases; avoid a separate publishing workflow or interpreter until a concrete need justifies one. | Partial, and proposed. Current hold parameters are a literal data map in `.clj`; transitions are ordinary `case`/`cond` code. There is no generic EDN rule engine, startup policy-file loader or implemented set of five extension tables. One advertised flag is inert. | Spring configuration properties plus `if`/strategy functions are comparable. Drools/statechart engines add working memory, activation and integration semantics. External versioned snapshots are also possible without per-request network reads; their publication/version/replay work is not free. |
| **Flush each quote line**, ADR 0006:70–87. A request/reply pipe must see a completed quote even when stdin remains open or the next line is partial. | Yes, observed through the live-pipe test and opened source. Trace output has its own synchronous flush. Wire member order is an extra team choice, not a JSON/brief requirement. | A buffered Java file processor might flush only at EOF for throughput. That can deadlock an interactive caller. Servlet response flushing has a different transport model and does not remove the need to state visibility. Historical per-line cost was about 1.81 s per million, not a budget threat here. |
| **Shared sorted board index**, ADR 0003:28–42. Binary search avoids `rsubseq` allocation and a fixed dense-day horizon. | Yes. Both fuel and capacity use aligned Java arrays and `Arrays.binarySearch`. Equal-date policy remains unresolved. | `TreeMap.floorEntry` is a natural Java implementation; compact sorted arrays are also ordinary Java. Dense daily maps can be fast but need a horizon for orders slipping into later days. |
| **Jsonista exact decimals and direct java.time**, ADR 0005:16–34. Classification correctness precedes parser speed; direct dates avoid measured wrapper cost. | Yes for order intake and dates. Production mapper uses `:bigdecimals true`; `.longValueExact` rejects fractional/too-large values. The latter creates an undocumented signed-long domain limit. | Jackson with BigDecimal parsing is the same underlying approach. Default double coercion could incorrectly accept a fractional weight rounded to an integer. Fory’s tested custom codec needed five Java classes and a javac path; its reported speed win did not settle edit/packaging cost. |
| **Startup schemas plus test-only function instrumentation**, ADR 0004:47–68. Keep production boundaries cheap while checking richer shapes in tests. | Yes for declared function schemas; `mi/instrument!` surrounds the test run, not the CLI. Not every function has `m/=>`. The default check’s actual contents differ across ADR, README and task names. | Bean Validation at startup and JUnit contracts are close analogues. A test schema is not Java compile-time typing, nor proof that every production call has been validated. |
| **Eager read-only routing**, ADR 0006:53,66,84. Pay small all-pairs startup cost and avoid shared worker cache updates. | **No.** Current code makes an empty lazy concurrent cache. ADR 0003 also describes nonexistent pricing multimethods. The owner must resolve which text/implementation is intended. | Precompute immutable distances or use a memoized service. Both are plausible Java choices; the difference affects startup work, pair-count memory and concurrent miss coordination, not the single-writer result. |
| **One active writer plus standby before partitioning**, ADR 0007:8–18,42–46. Daily average alone does not justify brokers; retention and failure recovery may. | Proposal only. No standby, replicated log, takeover fence or baseline durable result store exists. Storage protocols are seams, not implemented distributed guarantees. | A Java team might reach for Kafka or a transactional database. Either can address real durability/retention needs, but introduces ordering, changed-duplicate routing, replay and result-commit work. In-memory maps cannot be replaced by remote stores without addressing those semantics. |

Coupling trade-off: the baseline splits calculation from state ownership without introducing a separate service per arithmetic step. Function maps and records keep calls small; the context-map pipeline makes implicit stage inputs harder to discover than Java signatures. The two store protocols defer storage implementation, but not durable transaction design. These are reading judgments, not measured maintainability outcomes.

ADRs 0002 and 0006 are marked Accepted; most others remain Proposed even where code implements the choice. I treat source as the current execution truth and the ADR as evidence of rationale, not automatic proof that every rule landed. No repository decision or gate was changed by this review.

## 4. Performance: observed run, reported profiles and scaling inference

### What ran in this audit

All writes from the review went under `$TMPDIR/cc4-cold-read/`. Existing jar freshness was checked with `stat`, `find src -type f -newer target/last-minute-engine.jar -print`, and timestamp comparisons for deps/build files. No input was newer; setup reported no tools installed and no jar rebuild. Test fixtures and lint cache were redirected to this temporary directory. The ordinary Clojure CLI can write `.cpcache`, so the test runner and extension demo were invoked through Java using the existing cached test classpath instead of regenerating it. That is an explicit invocation adaptation, not a claim that the exact `bb check:engine` wrapper ran.

Commands, from `last_minute/`:

```bash
work="$TMPDIR/cc4-cold-read"
# For each runner, TMPDIR was set to "$work/".
cp="$(cat .cpcache/1870177387.cp)"
mise exec -- clj-kondo --cache-dir "$work/kondo-cache" --lint src test
mise exec -- java -Djava.io.tmpdir="$work" -cp "$cp" clojure.main \
  -m last-minute.coding-challenge-4.test-runner
mise exec -- bb test:worked-examples
mise exec -- bb bench:load --with-oracle
mise exec -- java -Djava.io.tmpdir="$work" -cp "$cp" clojure.main \
  -m last-minute.coding-challenge-4.ext.http-server demo ../data
```

The last command executes the same extension main/arguments as `bb ext:demo`; only classpath startup is bypassed. Runtime observation: OpenJDK 25.0.2, arm64 workstation. Exact logs are `engine-check.log`, `worked-examples.log`, `load-bench.log` and `extension-demo.log` beside this report. The cached classpath is an existing local artifact, not a portable command for another checkout.

| Evidence | Observed result | Limit |
| --- | --- | --- |
| clj-kondo lint | Exit 0; zero errors/warnings | Named purity rules only |
| Engine test runner, with Malli instrumentation | 22 tests, 165 assertions, zero failures/errors; exit 0; no reflection warning in captured output | Existing tests, not exhaustive contract proof |
| Official worked examples | 19/19 blocks, 22 orders; exit 0 | Official scenarios only; fresh process/state per block |
| One load acceptance run | 1,000,000 output lines in **9.94 s**; exit 0 | One run, no spread, fixture-specific, not 20M or a slow-consumer test |
| Python oracle comparison | Engine and oracle SHA-256 both `320e51cf545064a5dffeca3ee675c464a0993f5bda454452ba33aecde0d613a4` | Agreement cannot resolve a shared interpretation error |
| HTTP demo last-room race | 1 held/201, 15 conflicts/409, remaining 0 | One run on one hub; no persistence or multi-machine failure |
| HTTP demo preview:booking workloads | 1:1: 60 requests/47.1 ms; 10:1: 240/110.5 ms; 100:1: 2,040/341.2 ms | Sequential loopback mixed-request demo, not concurrent capacity benchmark; each booking means two write requests |

The benchmark’s timed region is the shell pipeline `gzip -dc ../load/orders-1m.jsonl.gz | ./run.sh ../load/data > <temporary output>`, including shell/JVM startup, data loading, decompression feeding and per-line output to a file. Setup is before the timer; line-count/hash checks and the Python run are after it (`checks/load_bench.clj:32–57`). The entire tool call’s 24.13 s is **not** the engine’s load time. Engine tests/worked examples had finished before the load run; the HTTP demo ran afterward. No second load run was made.

Derived from 9.94 s, **inferred arithmetic**: approximately 100,604 orders/s; 50.06 s left under the 60 s limit; 6.04× elapsed-time margin. This is elapsed-time margin for the same workload, not guaranteed CPU reserve or permission to add six times as much state. The README’s 9.39 s is **reported**, not this audit’s result. I did not rerun to make the numbers agree.

The demo advertises freshness, but `run-demo!` merely prints the post-race remaining value. The existing HTTP test does assert read-after-write freshness, and passed here. I do not equate demo exit 0 with independently asserted success of every demo condition.

### Where time and allocation go

No new JFR, allocation profile, RSS or post-GC heap measurement was made. The following numbers are **reported historical evidence**, not attribution of this 9.94-second run. `docs/experiments/refactor-gap-jfr-attribution.md:19–22,37–72` profiles older JDK 21 prototype/refactor artifacts, including a date wrapper and HubKey equality path absent from current execution.

| Historical mechanism | CPU sample share, refactor 100k | Weighted allocation share, refactor 1M | What transfers to current code |
| --- | ---: | ---: | --- |
| Stage/context maps | 23.8% | 17.4%, 3,648 MB | Current eight-stage map pipeline still exists; exact present cost unknown |
| JSON I/O | 19.7% | 16.3%, 3,422.8 MB | Decode, wire map conversion, JSON string and output remain per order |
| Normalize/parse-order | 15.2% | 25.7%, 5,390 MB | Regex/name work, map/date creation remain; current normalization has explicit fast paths |
| Old date wrapper | 12.4% | 11.6%, 2,425.5 MB | Already replaced with direct LocalDate calls; do not charge this to current code |
| Unit records plus HubKey equality | 3.4% | 12.1%, 2,543.1 MB | Combined row is not record-object allocation. Actual wrappers were 0.55%; HubKey equality sequences were a separate large cost, avoided by vector keys |
| Dispatch loop | 4.7% | 10.0%, 2,086.1 MB | Candidate-day probes and output construction remain; growth depends on slip horizon |
| Pricing math | 4.3% | 0.7%, 139.7 MB | Integer formulas are not the leading historical cost |

The historical 20,940 MB is cumulative sampled allocation over a million orders, **not** a 20.94 GB live-heap requirement. CPU shares were based on 534 refactor samples at 100k; startup, sampling noise and attribution overlap matter. Sample percentages are not elapsed-time deltas.

Matched ablations reported direct date parsing saving 0.55 s, vector hub keys saving 0.13 s, and all three tested changes together saving 0.99 s. Dedup-before-parse alone was slightly slower in that study; no independent positive saving was established. Assertions removed: 8.05 s versus 7.88 s, overlapping ranges. The unattributed 1.58 s remainder was subtraction, not a measurement of context-map cost. The later warmed representation study reports records 2.4% slower than its bare-map version, but shares a dedup-first shell not used in the present stream.

Current-code cost inventory, **inferred from opened source**:

- Every line creates decoded maps/strings, parsed values and stage context maps. Duplicates still pay decode and parse before the first-result lookup, but skip pricing/booking.
- Direct LocalDate parsing, integer money arithmetic, pre-normalized data names, NFC fast checking, compiled regexes and binary-searched boards avoid repeated generic work. Type hints prevent unresolved reflective Java calls where used.
- Lazy route caching bounds Dijkstra work by encountered undirected pairs in this sequential run, rather than orders. Same-depot calls construct a new zero-distance record. Pair-key vectors and lookup cost remain per routed order.
- Mutable capacity/seen maps avoid persistent-map rebuilding on every booking. Vector capacity keys still allocate on probes. The capacity search restarts from each order’s eligible day and checks dates one by one; it has no next-free-day index.
- The fast dispatcher still constructs and discards trace values, including a trace map and fuel-board date string for successful quotes (`dispatch.clj:131–147`). This is a visible avoidable-work candidate, not a measured dominant hotspot.
- Every quote creates a 12-field Clojure wire map, an ordered Java map and a serialized string. Per-line flush trades throughput for observable progress. A slow stdout or trace consumer blocks this same writer.
- Seen results are retained by every unique ID, whether quoted or rejected. Hub/day entries are much smaller in count on the supplied fixture. No expiry/eviction reduces this baseline retained state.

Historical flush comparison: 8.02 s EOF versus 9.83 s per-line, medians of three on JDK 21 (`docs/experiments/flush-policy-interactive-pipe.md`, ADR 0006:72–80). Historical trace comparison: 5.11 s trace off versus 10.71 s trace on, with a 1.37 GB **trace file**, not heap (`docs/experiments/explain-a-quote-cost.md`). Neither subtraction estimates a component’s cost in the present run.

### What breaks first at 20,000,000 orders?

There are two different questions. **Twenty million in one day** averages only 231.5 orders/s. **Twenty million under the same 60-second batch limit** requires 333,333 orders/s. The brief asks the former scale-design question, not the latter acceptance target. Linear repetition of this audit’s elapsed result gives 198.8 s for 20M; that is an inference, not a benchmark or guarantee.

| Pressure | Evidence and likely first failure | Boundary of the claim |
| --- | --- | --- |
| Distinct IDs retained for one long run | Reported old-prototype live-heap growth: 366,576,640 bytes / 950,116 IDs ≈386 bytes/ID after forced GC. Extrapolated 20M distinct IDs ≈7.72 GB before heap headroom/process overhead | Includes both store maps and other growth; historical reply representation. Current footprint unmeasured. Under a small heap, retention/GC/OOM is the leading risk, not a proven failure order |
| Restart or host loss | Current baseline maps and HTTP atoms are volatile; HTTP does not use WAL. Acknowledged work can disappear on restart regardless of throughput | No failure injection was run. Source shows no durable recovery path; helper replay is not a replicated commit log |
| Same capacities, denser burst | Repeated candidate-day scans grow as hubs fill. More weight can push promised dates far beyond the intended service window before CPU is exhausted | Generated skew study reports max 131-day slip and 3,289,963 probes for 100k orders; not a forecast for every 20M dataset |
| One hot hub under partitioning | Reported real fixture: seven hubs; busiest 33.9% of orders; eight-thread dispatch gain 1.67×. Synthetic steep skew: busiest 43.2% orders/86.9% probes; gain 1.23× | In-process generated/workload study, not a broker or cluster measurement. Inverse probe share is not a strict timing ceiling |
| Output/trace consumer | Synchronous flush makes sink throughput part of completion time; adding workers cannot bypass a stalled ordered sink | No slow-consumer or traced full-load run in this audit |
| Larger geography or hold history | Pair cache grows with encountered depot pairs. HTTP hold/account calculations scan retained holds and no purge bounds their history | Same supplied graph does not grow merely because order count grows. Extension history cost is separate from baseline dedup retention |

Sources for retention/skew: `docs/experiments/duplicate-store-memory-per-order-id.md:14–25,41–56`, `docs/experiments/hub-scale-skew-and-burst.md`, `docs/decisions/0007-from-1m-to-20m-orders.md:16–18,30,78–85`. Peak RSS, live retained bytes, total allocation and output-file size are different quantities. None can substitute for another when sizing a heap.

What could parallelize: decoding, normalization and first-arrival pricing calculations, with one consistent rules snapshot and an explicitly managed route cache. What must preserve order: first result by ID, capacity allocation among orders reaching the same hub, and final stdout sequence. A changed duplicate payload can name another hub, so deduplication cannot simply be partitioned by the latest payload’s hub. Pre-merger orders can slip into merged hubs, so partition ownership must account for that transition.

ADR 0007’s proposed multi-machine path assigns intake sequence numbers, deduplicates by ID, prices concurrently, allocates by post-merger hub and restores global output order. Progress barriers, pending duplicates, bounded buffering, replay positions, rules versions and atomic result/capacity commits are acknowledged obligations, not implemented features. Virtual threads do not remove CPU cost or decide arrival order. JDK 25’s reported improvement over JDK 21 monitor pinning also does not remove lock contention.

Unresolved owner questions: organisers must define peak rate and latency if daily throughput is insufficient; the product/data owner must define ID retention and tolerated loss; the routes maintainer must resolve eager-versus-lazy ownership; the extension maintainer must state whether WAL durability is intended for HTTP. Those requirements cannot be inferred from the 60-second success.

### What I did not check

No repository edits, builds, git operations, new tests, additional load runs, clean-machine bootstrap, fresh profiling, 20M case, slow consumer, HTTP malformed-input probing, crash recovery, enabled-policy full-load test, cloud pricing or external book/source attribution verification. Mermaid diagrams were checked structurally as text, not rendered by a Mermaid engine. The accompanying evidence notes preserve the delegated doc/extension reading; they are not additional runtime observations.

## Comments and docstrings

The current code explains the main calculations better than the callable boundaries. All 28 namespaces have docstrings, but ownership is more consistently stated than non-goals. Of 115 explicit public declarations, 42 have attached documentation and 73 do not. Presence is not contract completeness. Tests mostly communicate well through scenario names and `testing` labels; adding duplicate Javadoc-style prose to every test would be noise.

This focused pass reads the current files. Several explanations absent in the earlier snapshot now exist: raw record constructors versus checked wrappers, mutable board arrays, stage-context progression, CSV realization before reader closure, and the private result channel inside retryable `swap!`. No repository edits were made by this review. Earlier sections retain their original snapshot; this section is the current commenting assessment. Every public declaration and every bb task has an individual verdict in `comments-review.toon`.

| Namespace (common root `last-minute.coding-challenge-4`) | Namespace doc | Public declarations with / without attached docs | Ownership/non-goal judgment |
| --- | --- | ---: | --- |
| `core.dispatch` | yes | 8 / 0 | Clear owner of arrival-order booking and deduplication; no HTTP/JSON I/O. Non-goals inferred from requires/body rather than stated explicitly; route-cache mutation means pure reference is observational purity. |
| `core.dispatch-state` | yes | 4 / 6 | Clear owner of run-scoped single-writer storage protocols. Should state stores do not enforce capacity limits or atomically protect first writes; dispatcher owns those rules. |
| `core.domain` | yes | 0 / 15 | Strong unit-value and wire-mapping ownership, raw-constructor/assertion boundary explained. Explicit unused HubKey is honest; no persistence or business-pricing responsibility. |
| `core.normalize` | yes | 5 / 3 | Names normalization and exact whole-number intake ownership. Public parser docs correctly defer address validation; malformed date/ID behavior needs stronger boundary. |
| `core.pricing` | yes | 9 / 0 | Clear validation/pricing/address-resolution ownership; no bookings. evaluate-order names no hub/dedup mutation; route resolver may mutate a cache without altering pricing results. |
| `core.routes` | yes | 2 / 0 | Clear shortest-path and resolver cache ownership plus concurrency limits. Should state fixed symmetric non-negative graph precondition; no routing by effective date here. |
| `core.temporal` | yes | 2 / 4 | Clear date/index ownership and explicit no-system-clock guarantee. Immutable-by-convention arrays and unique-date assumption are documented; no bitemporal/holiday-calendar behavior. |
| `ext.capacity-hold` | yes | 3 / 5 | Clear post-baseline state-machine/WAL-demo ownership and explicit clock input. WAL helpers correctly deny fsync/HTTP durability; no historical policy versioning or global account cap. |
| `ext.http-server` | yes | 2 / 2 | HTTP adapter and demo ownership recognizable, but dependency/freshness claims overstate implementation. start-server! correctly marks volatile/unauthenticated/stateless-preview limits; method/input/error limitations need explicitness. |
| `shell.cli` | yes | 1 / 1 | Clear baseline stdin/stdout entrypoint ownership. Operational/data failure versus assertion defect is explicit; CLI parsing semantics need their own contract. |
| `shell.data` | yes | 1 / 0 | Clear seven-file startup loading/validation owner. Does not promise runtime I/O, but all validation is too broad if read as cross-file integrity or board-date uniqueness. |
| `shell.stream` | yes | 2 / 3 | Clear JSONL and ordered per-line flushing owner. Does not own closing caller resources; count, blank-line handling and error/trace ordering should be explicit. |
| `checks.cli` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.doc-links` | yes | 1 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.engine` | yes | 0 / 4 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.heading-links` | yes | 1 / 1 | Literal docstring present, but ownership scope is stale; see findings. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.load-bench` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.public-safe` | yes | 1 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.test-checks` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `checks.worked-examples` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |
| `cli-and-flush-test` | yes | 0 / 3 | Literal docstring present, but ownership scope is stale; see findings. Test namespace exercises behavior rather than owning implementation. |
| `ext-capacity-hold-and-http-test` | yes | 0 / 2 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `normalize-test` | yes | 0 / 3 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `pricing-and-precedence-test` | yes | 0 / 5 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `purity-contract-test` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `routes-dispatch-and-compat-test` | yes | 0 / 5 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `temporal-and-data-test` | yes | 0 / 3 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Test namespace exercises behavior rather than owning implementation. |
| `test-runner` | yes | 0 / 1 | Ownership stated by literal namespace docstring; see findings for scope qualifications. Operational scope stated; non-goals and caller working-directory assumptions mostly implicit. |

Counting includes explicit public functions, value/schema maps, record/type/protocol declarations and separately declared protocol methods. Generated constructors and private helpers are excluded. The 22 test vars lack attached docstrings; that count is not itself a defect. All 14 bb tasks have `:doc`. No transients or user-defined `^:dynamic` vars occur in the reviewed production namespaces, so neither warrants invented commentary. Existing `binding` redirects core dynamic output Vars.

The three patterns that hurt most:

1. **Intent without caller obligations.** Units often appear in names, but single-writer ownership, valid dimension sentinels, supported vehicle values, resource ownership and exception behavior require reading bodies. Protocol methods do not themselves enforce first-write-wins or capacity limits. One short contract at each real boundary would save more lookups than line-by-line explanations.
2. **Scope claims exceed the implementation or assertions.** Heading-check docs omit files actually scanned; one test namespace still claims worked-example coverage elsewhere; threshold and property-test wording claim more than their assertions establish. HTTP namespace/demo text still overstates dependencies, workload ratios or freshness. Suggested replacements state what the current code actually does.
3. **Documentation is attached inconsistently, with a small amount of noise.** Useful record/type-hint rationale lives in namespace prose while many public vars have no hover/REPL documentation. Conversely, the personal approval note beside the default hold policy belongs in a decision record, not a runtime explanation. The numeric test comments and prefix-order comment explain why and should stay. The longer namespace notes now earn their space by resolving real Java-to-Clojure traps; there is no evidence for a blanket comment-trimming pass.

Useful one-line addition: `A rejected stage returns reduced so reduce stops immediately and preserves the first rejection in the required validation order.` Existing CSV-laziness and atom-retry explanations already solve their respective lookup problems. Do not add a syntax tutorial to every Java interop call. Review method: static comparison of current declarations, comments and bodies/assertions; no tests or benchmarks rerun.


### Clojure register and book grounding

Suggested text leads with returns or effects and names source arguments. Data shapes belong with their records/schemas; callers describe only additional obligations. Lazy results must be named when returned; in the inspected APIs, the critical CSV and WAL sequences are consumed before resource closure. No rich-comment block is needed merely to restate these small functions. A usage example would earn space only at a multi-step stateful boundary, using explicit time and visibly separate next-state/result values.

Opened primary conventions: [community style guide documentation](https://guide.clojure.style/#documentation), positional-argument documentation, unsafe-function naming and comment-upkeep sections; [clojure.core API](https://clojure.github.io/clojure/clojure.core-api.html), specifically `map`, `reduce`, `reduced`, `swap!` and `with-open`; [Normand on calculations](https://ericnormand.me/podcast/what-is-a-calculation); [Clojure transients](https://clojure.org/reference/transients). The guide recommends concise complete first sentences and documented positional args; return/effect-first wording is the user-selected register, illustrated by core, not a universal grammar rule attributed to either book. The ! convention warns of unsafe effects; it is not a rule to rename every main, test or conventional read.

All 160 explicit public/private function and protocol-method declarations have an operational classification in `comments-review.toon`; nonfunction declarations are data. `find-pickup-day` books grams despite its calculation-like name. `load-rules`, `replay-wal`, mutable store reads and script runners are actions without !. `evaluate-order` and `stage-route` invoke a resolver that normally changes a captured cache: their business answers can be deterministic without literal effect-freedom. By contrast, Dijkstra local maps/queues do not escape as shared state, so local mutation does not make the enclosing value calculation an external action. CLI entry points and deftest names remain idiomatic exceptions rather than proposed mechanical renames.

Book evidence below is **NotebookLM-reported, chapter not verified**. Four source-limited questions used the two requested sources after a successful passive auth check; no original book passage was inspected and no quotation is claimed.

- Ben Vandgrift and Alex Miller, Clojure Applied: From Practice to Practitioner, The Pragmatic Bookshelf, “Model Your Domain”; NotebookLM-reported, chapter not verified. Reported preference for records for domain entities and minimal protocol SPIs; maps for public/configuration boundaries. The code uses unit records, two small storage protocols and map-shaped rules/results; no demonstrated disagreement. Neither maps nor records eliminate contracts.
- Ben Vandgrift and Alex Miller, Clojure Applied: From Practice to Practitioner, The Pragmatic Bookshelf, “State, Identity, and Change” and “Use Your Cores”; NotebookLM-reported, chapter not verified. Reported synchronous independent atoms, coordinated refs and asynchronous agents. HTTP uses one hub atom; no production ref/agent alternative exists. Private result capture inside swap! differs from a strictly effect-free updater; current comment bounds it to a request-local effect. Arrival order/durability are audit inferences, not explicit book guarantees.
- Michael Fogus and Chris Houser, The Joy of Clojure, second edition, Manning Publications, “Performance” and “Java.next”; NotebookLM-reported, chapter not verified. Reported profiling before transients and type hints to avoid reflection. Current code uses direct Java interop, hints and local Java scratch structures, not transients. The book does not require transients here or prove the current code fast.
- Michael Fogus and Chris Houser, The Joy of Clojure, second edition, Manning Publications, “Being lazy and set in your ways” and “Macros”; NotebookLM-reported, chapter not verified. Reported lazy realization/resource-lifetime hazards support the existing doall within with-open explanation. The code consumes replay line-seq inside the open-reader reduction; no lazy resource escape identified.
- Michael Fogus and Chris Houser, The Joy of Clojure, second edition, Manning Publications, “Drinking from the Clojure fire hose”, “Macros” and “Why ClojureScript?”; NotebookLM-reported, chapter not verified. Reported make-set and notes examples describe inputs/results; no explicit docstring-writing style rule or example explicitly promising a lazy result was found. Clojure Applied likewise did not supply a docstring-format prescription. Use the opened style guide/core docs for conventions.

Version disagreement worth preserving: the Joy synthesis describes transient cross-thread use throwing, whereas the opened current Clojure reference says that owner-thread check was removed in 1.7 while single-threaded access remains required. No transients occur here, so this is an applicability limit, not a repository defect. Likewise, NotebookLM first describes type hints as class names only, then separately covers primitive long/double hints; the code uses both. Do not turn the simplified synthesis into a prohibition against the current primitive hints. Book-grounded findings carry their full locator and evidence label in `comments-review.toon`; other findings remain source-only judgments.
