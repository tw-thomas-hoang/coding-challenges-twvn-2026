# Extension proposal: Vietnamese address parsing (`address-nlp`)

> **Not part of the submission.** Proposal for later (part of [the extensions guide](README.md)). Nothing here enters `src/`, `test/`, or `run.sh`. Free-text addresses are out of scope in brief section 2.9, and section 3.3 lists a large language model (LLM) parser as a creative bonus. Cleanly resolved addresses also feed downstream street routing in [real geography and vehicle-aware routing](geography.md).

## Business requirement

Shops and buyers paste free-text Vietnamese addresses with `số nhà`, `ngõ`, `ngách`, `hẻm`, abbreviations (`P.`, `Q.`, `TP.`), missing diacritics, and mixed pre-merger and post-merger units. Turning free text into structured `{province, district, ward}` inputs cuts manual fixes and misrouted parcels. Logistics operations pays for this work through fewer failed deliveries and support tickets, alongside merchant onboarding through lower checkout friction (inferred).

## Recommendation and effort

Use `deterministic-plus-llm-fallback` as an upstream parser adapter ahead of `core.normalize/parse-order`, keeping administrative prefix type (`P.` vs `Q.`) until disambiguation finishes. In our throwaway Python prototype across `28` messy Vietnamese addresses, the deterministic gazetteer ran at `15,261 addresses/s` and auto-accepted `67.9%` of cases at `100.0%` precision (`t = 0.85`, observed). Estimated build effort is `3–5` engineer-days (estimate).

## One metric to watch

Watch the silent misparse rate on auto-accepted addresses (wrong `province` or `ward` emitted above threshold `t`, measured weekly on a sampled human audit).

## Day-one seam for `last_minute/`

Include one pure `parse-address` function in `core.normalize` called by `parse-order` for `:from` and `:to` (estimated cost `10–15` minutes inside the 6–8 hour box, because the brief already requires a single normalization function). Skip any parser protocol, confidence fields, or free-text input branches on day one.

## Open questions for Thomas and Grace

- Should shorthand city aliases (`HCM`, `HN`, `SG`) auto-resolve inside the parser adapter when the strict engine rejects `"HCM"`, or require confirmation?
- Can customer address text leave the virtual private cloud (VPC) for a hosted LLM after stripping street numbers and phones, or does personally identifiable information (PII) policy restrict fallback to an in-VPC model or human review?
- Who owns the labelled evaluation set and weekly misparse audit once the adapter ships: engineering or operations?

## What real products do

The norm among Vietnamese parcel carriers is structured administrative codes from carrier master-data tables rather than raw free text. [Giao Hàng Nhanh (GHN)](https://developer.ghn.vn/en/docs/order/create) (`opened`) validates orders against its master-data endpoints. J&T Express Vietnam ([jtexpress.vn](https://jtexpress.vn/), `reported`) requires merchant onboarding to map internal `prov`/`city`/`area` codes, while Ninja Van ([ninjavan.co](https://www.ninjavan.co/), `reported`) expects structured area, city, and postcode fields. Global carriers follow the same structured check with explicit ambiguity states. [United Parcel Service (UPS) Address Validation](https://raw.githubusercontent.com/UPS-API/api-documentation/main/AddressValidation.yaml) (`opened`) returns `ValidAddressIndicator`, `AmbiguousAddressIndicator` with candidate lists, or `NoCandidatesIndicator`. [FedEx Address Validation](https://developer.fedex.com/api/en-us/catalog/address-validation/v1/docs.html) (`opened`) normalizes structured fields and annotates input deficiencies before shipping.

Across the range seen for Vietnam's July 1, 2025 two-level merger (63 provinces merged into 34 provinces, district tier abolished), carriers avoided a flag-day cutover by running dual catalogues. [GHN Get Province (New)](https://developer.ghn.vn/en/docs/master-data/get-province-new) (`opened`) and [Get Ward (New)](https://developer.ghn.vn/en/docs/master-data/get-ward-new) (`opened`) serve the post-merger two-level catalogue alongside legacy 3-level endpoints. Callers toggle [GHN Create Order](https://developer.ghn.vn/en/docs/order/create) (`opened`) with `is_new_to_address: true` and leave `to_district_name` empty. [Vietmap Address Migration v3](https://maps.vietmap.vn/docs/migrate-address/migrate-address-docs/) (`opened`) converts free-text addresses both ways (`migrate_type=1` old-to-new, `migrate_type=2` new-to-old with a `focus` coordinate to disambiguate identical street names) and returns boundary IDs. [Province Open API](https://provinces.open-api.vn/) (`opened`) exposes `/api/v1/` (pre-merger), `/api/v2/` (post-merger), and `/from-legacy/` / `/to-legacies/` lookups. Viettel Post ([viettelpost.com.vn](https://viettelpost.com.vn/), `reported`) published updated administrative lists and an old-to-new lookup tool.

The outlier is [Giao Hàng Tiết Kiệm (GHTK)](https://api.ghtk.vn/) (`reported`). GHTK goes one tier deeper than ward with `GET /services/address/getAddressLevel4` for specific alleys and hamlets (`hamlet` defaults to `"Khác"` when absent), and can infer province and district from a full `address` string.

Decision for Thomas and Grace: should this engine accept only structured master-data catalogues (dual pre-merger and post-merger tables behind an era flag, as GHN v3 does), or add free-text parsing with explicit ambiguity states for candidate selection or human review (as UPS and Vietmap do)?

<details>
<summary>Detailed seams, options, evaluation design, prototype results, and non-functional qualities</summary>

### Seam in the current design

```
raw address text ─(parser adapter)─> deterministic parser + gazetteer
                                             │
               ┌──────── confidence >= t ────┴──── confidence < t ────────┐
               v                                                          v
  core.normalize/parse-order (structured JSON)               LLM fallback or human queue
```

Four existing boundaries keep the pricing core clean (`observed` in the reference implementation and ADRs):

- The intake boundary in `core.normalize/parse-order` ([ADR 0002](../decisions/0002-domain-values.md)) turns raw JSON into typed domain orders and strips leading prefixes (`P.`, `Q.`, `TP.`).
- The era multimethod `core.pricing/resolve-addresses` ([ADR 0003](../decisions/0003-dated-data-and-board-lookup.md)) dispatches on `:era/pre-merger` vs `:era/post-merger` and performs exact lookups in `mapping.csv`.
- Startup loading in `shell.data` ([ADR 0005](../decisions/0005-libraries-chosen-by-experiment.md)) reads and validates `provinces.json` and `mapping.csv` once with Malli schemas.
- Line streaming in `shell.stream` reads one JSON line per order. Placing the address parser adapter ahead of `parse-order` leaves pricing, dispatch, and the `1,000,000`-order batch loop untouched.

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

### Non-functional qualities

- Reliability: the confidence gate fails closed to fallback rather than guessing and misrouting a parcel.
- Security and PII: free-text lines carry house numbers and phone numbers (such as `0909123456`). Strip street-level PII before any external LLM call.
- Latency: deterministic parsing stays sub-millisecond on the common path, while LLM fallback runs outside the `1,000,000`-order batch loop.
- Observability: emit parse method, confidence score, and fallback reason alongside `core.trace`.

</details>
