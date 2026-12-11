# Vietnamese address parsing (`ext.address-nlp`)

> **Built post-baseline extension (isolated from `./run.sh`).** Part of [the extensions guide](README.md). Free-text addresses are out of scope in brief section 2.9, and section 3.3 lists a parser as a creative bonus. The deterministic Clojure gazetteer (`src/last_minute/coding_challenge_4/ext/address_nlp.clj`) and optional local Python fallback (`src/last_minute/coding_challenge_4/ext/address_nlp_python.clj`) are built and verified behind `:ext-address-nlp` in `deps.edn`. Extension code never enters `./run.sh`, and the judged `1,000,000`-order SHA-256 baseline stays unchanged. Cleanly resolved addresses feed downstream street routing in [real geography and vehicle-aware routing](geography.md) as a separate demonstration.

## Current behavior, entry points, and limits

The built extension runs a deterministic Clojure gazetteer (`ext.address-nlp`) first over `../data/provinces.json`, `../data/mapping.csv`, `data/ext/wards.csv`, and `data/ext/address-aliases.json`, redacting street numbers and phone numbers (`[NUM]`, `[PHONE]`) before logging and preserving administrative prefixes (`P.` vs `Q.`) until disambiguation finishes. Inputs with deterministic confidence below `0.85` route to the optional local Python fallback (`ext.address-nlp-python`) using `libpython-clj`, `underthesea 9.5.0`, and `rapidfuzz 3.14.7`. On the 42-case evaluation set (`data/ext/address-eval-set.json`), the hybrid path reaches `39/42` full-record matches and `34/34` (`100.0%`) precision on auto-accepted cases (`t = 0.85`, `observed`).

- **Entry points and tests:** `bash dev/spikes/address-cold-start/rerun.sh` (isolated cold-start setup + checks), `mise exec -- bb ext:setup-address-nlp`, `mise exec -- bb test:address` (`2` tests, `16` assertions), `mise exec -- bb ext:address-eval`, `mise exec -- bb check:engine` (deterministic tests in `test/`), and Act 1 of `mise exec -- bb ext:story-demo` (deterministic gazetteer only).
- **Current limits:** Not wired ahead of `./run.sh`; `load-gazetteer` seeds ward-only rows from `data/ext/wards.csv` across known districts of the same city, so conflicting `(district, ward)` pairs whose ward appears in `wards.csv` can match deterministically (`inferred`); hosted LLM or human-queue fallback remains unbuilt.

## Business requirement and metric to watch

Shops and buyers paste free-text Vietnamese addresses with `số nhà`, `ngõ`, `ngách`, `hẻm`, abbreviations (`P.`, `Q.`, `TP.`), missing diacritics, and mixed pre-merger and post-merger units. Watch the **silent misparse rate** on auto-accepted addresses (wrong `province` or `ward` emitted above threshold `t`, measured weekly on a sampled human audit).

## Open production choices (beyond the built local fallback)

- Should shorthand city aliases (`HCM`, `HN`, `SG`) auto-resolve inside a production intake adapter when the strict engine rejects `"HCM"`, or require confirmation?
- Can customer address text leave the virtual private cloud (VPC) for a hosted LLM after stripping street numbers and phones, or does personally identifiable information (PII) policy restrict fallback to an in-VPC model or human review?
- Who owns the labelled evaluation set and weekly misparse audit once a production adapter ships: engineering or operations?

## Historical exploration and day-one seam

Before building `ext.address-nlp`, an earlier throwaway Python prototype across `28` messy Vietnamese addresses ran at `15,261 addresses/s` and auto-accepted `67.9%` of cases at `100.0%` precision (`t = 0.85`, `observed`); estimated effort for a full production intake adapter with hosted/human fallback was `3–5` engineer-days (`estimate`). The baseline engine keeps one pure `parse-address` boundary in `core.normalize` called by `parse-order`, leaving parser protocols and free-text branches outside `./run.sh`.

## What real products do

The norm among Vietnamese parcel carriers is structured administrative codes from carrier master-data tables rather than raw free text. [Giao Hàng Nhanh (GHN)](https://developer.ghn.vn/en/docs/order/create) (`opened`) validates orders against its master-data endpoints. J&T Express Vietnam ([jtexpress.vn](https://jtexpress.vn/), `reported`) requires merchant onboarding to map internal `prov`/`city`/`area` codes, while Ninja Van ([ninjavan.co](https://www.ninjavan.co/), `reported`) expects structured area, city, and postcode fields. Global carriers follow the same structured check with explicit ambiguity states. [United Parcel Service (UPS) Address Validation](https://raw.githubusercontent.com/UPS-API/api-documentation/main/AddressValidation.yaml) (`opened`) returns `ValidAddressIndicator`, `AmbiguousAddressIndicator` with candidate lists, or `NoCandidatesIndicator`. [FedEx Address Validation](https://developer.fedex.com/api/en-us/catalog/address-validation/v1/docs.html) (`opened`) normalizes structured fields and annotates input deficiencies before shipping.

Across the range seen for Vietnam's July 1, 2025 two-level merger (63 provinces merged into 34 provinces, district tier abolished), carriers avoided a flag-day cutover by running dual catalogues. [GHN Get Province (New)](https://developer.ghn.vn/en/docs/master-data/get-province-new) (`opened`) and [Get Ward (New)](https://developer.ghn.vn/en/docs/master-data/get-ward-new) (`opened`) serve the post-merger two-level catalogue alongside legacy 3-level endpoints. Callers toggle [GHN Create Order](https://developer.ghn.vn/en/docs/order/create) (`opened`) with `is_new_to_address: true` and leave `to_district_name` empty. [Vietmap Address Migration v3](https://maps.vietmap.vn/docs/migrate-address/migrate-address-docs/) (`opened`) converts free-text addresses both ways (`migrate_type=1` old-to-new, `migrate_type=2` new-to-old with a `focus` coordinate to disambiguate identical street names) and returns boundary IDs. [Province Open API](https://provinces.open-api.vn/) (`opened`) exposes `/api/v1/` (pre-merger), `/api/v2/` (post-merger), and `/from-legacy/` / `/to-legacies/` lookups. Viettel Post ([viettelpost.com.vn](https://viettelpost.com.vn/), `reported`) published updated administrative lists and an old-to-new lookup tool.

The outlier is [Giao Hàng Tiết Kiệm (GHTK)](https://api.ghtk.vn/) (`reported`). GHTK goes one tier deeper than ward with `GET /services/address/getAddressLevel4` for specific alleys and hamlets (`hamlet` defaults to `"Khác"` when absent), and can infer province and district from a full `address` string.

Decision for Thomas and Grace: should this engine accept only structured master-data catalogues (dual pre-merger and post-merger tables behind an era flag, as GHN v3 does), or add free-text parsing with explicit ambiguity states for candidate selection or human review (as UPS and Vietmap do)?

<details>
<summary>Detailed seams, options, evaluation design, prototype results, and non-functional qualities</summary>

### Seam in the current design

The free-text parser is **not** wired ahead of `./run.sh` today; it runs as an isolated extension behind `bb ext:story-demo` (deterministic gazetteer only) and `bb test:address` / `bb ext:address-eval` (deterministic + local Python fallback). If wired upstream of quoting in production, the boundary sits ahead of `core.normalize/parse-order`:

```
raw address text ─(future upstream adapter)─> ext.address-nlp (deterministic Clojure)
                                                    │
                ┌─── confidence >= 0.85 ────────────┴─── confidence < 0.85 ─────────────┐
                v                                                                        v
  core.normalize/parse-order (structured JSON)        ext.address-nlp-python (local) -> future LLM/human queue
```

Four existing boundaries keep the pricing core clean (`observed` in the delivered `last_minute/` engine and ADRs):

- The intake boundary in `core.normalize/parse-order` and `core.normalize/parse-address` ([ADR 0002](../decisions/0002-domain-values.md)) turns raw JSON into typed domain orders and projects raw `{:province :district :ward}` fields without mutating names.
- Name normalization (`core.normalize/normalize-name`, stripping leading prefixes such as `P.`, `Q.`, `TP.`) and era resolution run in `core.pricing`: `stage-provinces` normalizes provinces and private `stage-resolve-addresses` branches on boolean `post-merger?` ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)) to perform exact lookups in `mapping.csv`.
- Startup loading in `shell.data` ([ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md)) reads and validates `provinces.json` and `mapping.csv` once with Malli schemas.
- Line streaming in `shell.stream` reads one JSON line per order. Placing a free-text parser adapter ahead of `parse-order` would leave pricing, dispatch, and the `1,000,000`-order batch loop untouched.

**Known limitation (`ext.address-nlp` startup index):** `load-gazetteer` currently seeds ward-only rows from `data/ext/wards.csv` into every known district of the same city, so a conflicting `(district, ward)` pair whose ward appears in `wards.csv` can match deterministically without verifying district membership from `mapping.csv` (inferred from source inspection).

### Options and forces

| Option | How it works | Forces and trade-offs |
| --- | --- | --- |
| `deterministic-plus-llm-fallback` | Token rules plus a diacritic-stripped gazetteer over `provinces.json` and `mapping.csv` handle clean inputs in-process. Low-confidence cases route to an LLM or a human queue. | Keeps the hot path fast and cheap, paying LLM latency and token cost only on the ambiguous tail. Needs an explicit alias policy because the strict engine rejects `"HCM"`. |
| `jvm-nlp-pipeline` | Run OpenNLP, VnCoreNLP, or ONNX Runtime natural language processing (NLP) models inside the Clojure JVM ([ADR 0001](../decisions/0001-language-runtime-and-delivery.md)). | Keeps one runtime, zero network hops, and no external data egress. Larger model files slow cold start, and administrative boundary changes require retraining. |
| `python-bridge-or-sidecar` | Call Python Vietnamese NLP models (such as PhoBERT or `underthesea`) through `libpython-clj` or an HTTP/gRPC sidecar. | Gives access to the widest Vietnamese NLP ecosystem. Embedding Python via `libpython-clj` couples JVM stability and thread contention to quoting; a sidecar isolates memory at the cost of IPC latency and a second service. |

### Labelled evaluation set and metrics

Build a stratified test set of at least `200` labelled addresses across six buckets: clean pre-merger three-level units, post-merger two-level units (including ward and district name collisions), street and alley noise (`số nhà`, `ngõ`, `ngách`, `hẻm`), abbreviations and missing diacritics, unpunctuated or reversed text with delivery notes, and out-of-gazetteer or landmark-only lines.

Track five metrics on every run: exact-match accuracy per field (`province`, `district`, `ward`) and full-record match, precision on the auto-accepted slice above confidence threshold `t` (target at least `99%`), fallback rate, p95 latency in milliseconds, and cost per `1,000` addresses in US dollars.

### Prototype results and undo cost

We ran a throwaway Python deterministic rule-and-gazetteer prototype over `28` labelled synthetic messy Vietnamese addresses grounded in `provinces.json` (`63` provinces) and `mapping.csv` (`12` old rows, `10` new wards). All measurements below are `observed`:

- Field exact match reached `27/28` provinces (`96.4%`), `24/28` districts (`85.7%`), `23/28` wards (`82.1%`), and `23/28` full records (`82.1%`).
- At confidence threshold `t = 0.85`, the parser auto-accepted `19/28` cases (`67.9%`) with `19/19` precision (`100.0%`) and sent `9/28` cases (`32.1%`) to fallback.
- Four fallback cases matched correctly at lower confidence (edit-distance-1 typos and reversed order with phone notes). Five missed: missing province, landmark-only, out-of-gazetteer ward, comma-less tokens, and a post-merger collision where stripping `P.` from `"P. Hoàn Kiếm, Hà Nội"` matched the old district `"Hoàn Kiếm"` before checking new wards.
- Throughput reached `28,000` parses in `1.835 s`, or `15,261 addresses/s` (`65.5 µs` per address) on single-threaded Python `3.14`. Still, a full `3,300`-ward gazetteer will need indexed fuzzy lookup rather than a linear scan (`inferred`).

To undo this choice, remove the parser adapter and require structured JSON at the API boundary; core pricing and dispatch stay unchanged.

### Implemented `ext.address-nlp` and `libpython-clj` fallback (`underthesea` + `rapidfuzz`)

The implemented extension follows `python-bridge-or-sidecar` using only free, local, offline packages pinned in `mise.toml` (`python = "3.14.7"`) and a SHA-256 hashed requirements lock (`data/ext/address-nlp-requirements.txt`, installed into the gitignored `.venv-address-nlp/` by `mise exec -- bb ext:setup-address-nlp`). The deterministic gazetteer (`ext.address-nlp`) runs first in pure Clojure over `../data/provinces.json`, `../data/mapping.csv`, `data/ext/wards.csv`, and `data/ext/address-aliases.json`. The parser preserves administrative prefixes (`P.` vs `Q.`) until disambiguation finishes (fixing the `P. Hoàn Kiếm, Hà Nội` post-merger collision), classifies narrow alleys (`ngõ`, `ngách`, `hẻm`, `kiệt`, `sẹc`) as `:road-access :alley`, attaches a seeded point inside the ward from `data/ext/wards.csv`, and strips house numbers and phone numbers (`[NUM]`, `[PHONE]`) before any log output.

Only inputs whose deterministic confidence falls below threshold `t = 0.85` enter `ext.address-nlp-python`, which calls `underthesea 9.5.0` (`word_tokenize`) and `rapidfuzz 3.14.7` (`process.extractOne`) in-process through `libpython-clj 2.026`. If raw text contains an explicit district prefix (`Q.`, `Quận`) that is absent from the gazetteer, the fallback caps confidence at `0.75` and fails closed rather than silently dropping the district.

**Measured evaluation on `42` labelled messy Vietnamese addresses (`data/ext/address-eval-set.json`: `28` baseline cases plus `14` Hồ Chí Minh City `hẻm` and post-merger cases, `t = 0.85`, `observed` via `mise exec -- bb ext:address-eval`):**

| Mode | Province exact | District exact | Ward exact | Full-record exact | Auto-accept (`>= 0.85`) | Auto-accept precision | Throughput |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Deterministic Clojure only (`ext.address-nlp`) | `40/42` (`95.2%`) | `37/42` (`88.1%`) | `33/42` (`78.6%`) | `33/42` (`78.6%`) | `32/42` (`76.2%`) | `32/32` (`100.0%`) | `32,765 addr/s` (`30.5 µs`) |
| Hybrid (`+ libpython-clj` `underthesea` + `rapidfuzz`) | `41/42` (`97.6%`) | `39/42` (`92.9%`) | `40/42` (`95.2%`) | `39/42` (`92.9%`) | `34/42` (`81.0%`) | `34/34` (`100.0%`) | `1,690 addr/s` (`591.7 µs`) |

The Python fallback ran on `10/42` (`23.8%`) of inputs and recovered `6` new exact full-record matches (typos in province and ward names, unpunctuated lines, and landmark-only input) while keeping `0` silent misparses in the auto-accepted slice (`observed`). The `3` remaining misses are genuinely outside the `12`-row challenge gazetteer (missing province, District `3`, and District `10` / Ward `11`) and failed closed to `:fallback`.

**Recommendation from the numbers:** keep deterministic Clojure parsing as the primary path (`32,765 addr/s`, `100.0%` auto-accept precision) and route only the low-confidence tail to the local `underthesea` + `rapidfuzz` fallback (`591.7 µs` hybrid mean, zero API cost, zero PII egress). Keep `libpython-clj` isolated behind the `:ext-address-nlp` alias or a dedicated intake sidecar so Python Global Interpreter Lock (GIL) contention never touches the `1,000,000`-order batch quoting loop.

### Non-functional qualities

- Reliability: the confidence gate fails closed to fallback rather than guessing and misrouting a parcel.
- Security and PII: free-text lines carry house numbers and phone numbers (such as `0909123456`). Strip street-level PII before any external LLM call.
- Latency: deterministic parsing stays sub-millisecond on the common path, while LLM fallback runs outside the `1,000,000`-order batch loop.
- Observability: emit parse method, confidence score, and fallback reason alongside `core.trace`.

</details>
