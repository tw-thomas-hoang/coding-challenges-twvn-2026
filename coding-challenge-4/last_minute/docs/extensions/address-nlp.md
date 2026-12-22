# Vietnamese address parsing (`ext.address-nlp`)

> **Built post-baseline extension (isolated from `./run.sh`).** [Challenge §2.9](../../../README.md) leaves free-text input outside the mandatory engine. §3.3 suggests an LLM parser. The [extensions guide](README.md) describes our local approach using a Clojure gazetteer and optional Python tokenisation and fuzzy matching. Structured results can feed the separate [street-routing demo](geography.md).

## Current behavior, entry points, and limits

The Clojure gazetteer (`ext.address-nlp`) preserves `P.` and `Q.` to tell ward and district tokens apart. For old-format input, `mapping.csv` takes precedence over ward-only demo rows. `P. Bến Nghé, Q.1, TP.HCM` resolves, while the same ward in `Q.7` returns `:fallback` with reason `:district-ward-conflict`. The check also applies when known ward and district tokens are reordered, including unprefixed names that identify only one kind of unit. The hybrid parser keeps that abstention. Province selection respects administrative tags. `P. Bình Phước` is a ward token. With `Đồng Nai, Bình Phước`, the public mapping supports Đồng Nai as the province and Bình Phước as the ward. If the mapping cannot resolve competing province choices, both modes abstain. Distinct ward tags produce a terminal abstention that retains the selected province. Two distinct district tags (`:ambiguous-district`) and a district tag that names a district of another province (`:district-province-conflict`, as in `Q.7, Hà Nội, P. Hàng Đào`) abstain the same way, before any Python call. So does a district tag that the public mapping does not list (`:unknown-district`, as in `Q. Ba Đình, Hà Nội, P. Hàng Đào`), in any part order. Tags count in any letter case and in either Unicode normalisation form, composed (NFC) or decomposed (NFD). Non-breaking and em spaces also delimit tags. Both parsers recognise the whole multiword tag in `Thị xã Thủ Dầu Một`. The deterministic parser counts `Q1` and `Q.1` as one district when both match District 1. A tag also starts a new part when the comma before it is missing, as in `Hẻm 4 P. Bình Phước, P. Tân Phú`. The same applies to every prefix that the name rule in [brief section 2.2](../../../README.md#22-pricing-rules) drops, whether dotted, spelled out, or attached to a number as in `Hẻm 4 Q7`. When an unprefixed name can denote a district or a ward, an old ward's mapped district can resolve the role. For example, Hàng Bạc identifies Hoàn Kiếm as the district in `Hoàn Kiếm, Hà Nội, Hàng Bạc`. Other low-confidence inputs can use the optional local Python parser (`ext.address-nlp-python`).

- `mise exec -- bb ext:setup-address-nlp` prepares the local venv. `mise exec -- bb ext:address-eval` runs the 42 labelled cases. `mise exec -- bb test:address` runs the [hybrid integration tests](../../test-ext/last_minute/coding_challenge_4/ext_address_nlp_python_test.clj).
- `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-address-nlp-test` runs the [deterministic tests](../../test/last_minute/coding_challenge_4/ext_address_nlp_test.clj) without the Python venv.
- For a mapped new ward with no matching old-ward name, an explicit district must be among the source districts. For example, `Q.1, TP.HCM, P. Tân Hưng` abstains, while `Q.7, TP.HCM, P. Tân Hưng` remains eligible for `:auto`.
- **Abstention sensors:** both suites hold a list of addresses that must abstain. Each one is rewritten in every part order, in upper case, lower case and NFD, and with each comma before a tag removed. No rewrite may return `:auto`. The 42-case panel cannot see these rewrites, so add an address to both lists when a new conflict rule lands.
- **Current limits:** Ward-only rows in `data/ext/wards.csv` extend the demo catalogue. Where the public mapping supplies no old district, the parser can still infer one from the input and the demo data. A final `:fallback` means the parser abstained. A hosted LLM and a human review queue remain proposals.
- **Known limit, provincial cities:** `TP.` (thành phố, city) is read as a province tag. So a provincial city such as `TP. Thủ Dầu Một` or `TP. Biên Hòa` counts as a district only when the address also names its own province. With another province, as in `TP. Thủ Dầu Một, Hồ Chí Minh, P. Bến Nghé`, the city is an unmatched province candidate, and both modes return `:auto` for the ward. The hybrid parser already did so on the base branch. A fix needs a list of provincial cities, which the public mapping does not have.

## Proposer and verifier

The parsers above guess and decide in one step. As a result, each new punctuation form needed its own fix. The proposer and verifier split those two jobs. A proposer suggests a province, district and ward: the rules reader, the Python fallback, the hybrid reader, or a local model through ollama. Only the Clojure verifier (`ext.address-verify`) may answer `:sure`.

The verifier reads a canonical token sequence: NFC, lower case, punctuation as separators, and `Q7` split into a tag and a number. It is sure only when all of these hold:

- exactly one address of `mapping.csv` grounds its names in that sequence and explains every administrative mention;
- no tag stands in front of an unknown name;
- no landmark word appears;
- the proposer listed that address.

Separators, case, Unicode form and part order never reach the decision.

- **Boundary:** a proposer receives a `ProposalRequest` (text with phone numbers removed, canonical text) and returns a `ProposalResponse`. Both are Malli schemas. If a response fails the schema, the verifier abstains. A proposer's score is reported but never decides.
- **Rules as properties:** `mise exec -- bb test:engine last-minute.coding-challenge-4.ext-address-verify-test` runs test.check properties over addresses generated from the mapping. Every mapping address is sure in every clean rendering. A mention the address cannot explain is never sure. Rewrites never change the decision. Removing diacritics never promotes an address to sure. No proposer, including an adversarial one, makes the verifier sure of another address. A failing property prints its shrunk counterexample.
- **Contract at the bridge:** `mise exec -- bb test:address-proposer` checks the rules, Python and hybrid proposers against the schemas and the logging wrapper. To include the local model, set `CC4_OLLAMA_MODEL`, for example to `qwen2.5:1.5b`.
- **Held-out set and experiments:** `ext.address-heldout` builds a labelled set from the mapping with a seed. `mise exec -- bb ext:address-proposer-eval --ollama qwen2.5:1.5b` reports these results per proposer, with sample sizes:
  - wrong confident answers;
  - recall;
  - not-sure rate;
  - time per call.

  It also writes the bridge log and the list of inputs where the rules-only and hybrid readers disagree.
- **Limits:** the verifier confirms only addresses in `mapping.csv`. Demo wards outside the mapping, typos, `T.P` and zero-padded numbers return `:not-sure`. A street named after a province or ward also returns `:not-sure`. `ext:address-eval` and `parse-hybrid` are unchanged.

## Business requirement and metric to watch

Shops and buyers paste free-text Vietnamese addresses with `số nhà`, `ngõ`, `ngách`, `hẻm`, abbreviations (`P.`, `Q.`, `TP.`), missing diacritics, and mixed pre-merger and post-merger units. A future sampled human audit could check the **silent misparse rate** for all three address fields on auto-accepted results.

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

### Options considered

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

The hybrid parser uses `underthesea 9.5.0` (`word_tokenize`) and `rapidfuzz 3.14.7` (`process.extractOne`) through `libpython-clj 2.026` when deterministic confidence falls below `0.85` and the deterministic parser has identified no district–ward conflict. The Python parser caps confidence at `0.75` when the input has an explicit district prefix (`Q.`, `Quận`) and the district remains unmatched.

### Evaluation on labelled addresses

`mise exec -- bb ext:address-eval` ran at threshold `0.85` on the 42 cases in `data/ext/address-eval-set.json`. The set contains 28 baseline cases and 14 Hồ Chí Minh City alley and post-merger cases.

| Revision | Mode | Exact address matches | Correct auto-accepts | False auto-accepts | Abstentions |
| --- | --- | ---: | ---: | ---: | ---: |
| `c3b5643` (recorded on `ddc9bab`) | Deterministic | 33 | 32 | 0 | 10 |
| | Hybrid | 39 | 34 | 0 | 8 |
| `dba1724` (integrated branch) | Deterministic | 34 | 33 | 0 | 9 |
| | Hybrid | 39 | 34 | 0 | 8 |
| `08466b1` (submission corrections) | Deterministic | 34 | 33 | 0 | 9 |
| | Hybrid | 39 | 34 | 0 | 8 |

The province-selection run called Python for 10 cases and recovered 6 exact matches. Both the integrated and corrected runs called Python for 7 cases and recovered 5 exact matches. An exact candidate can still fall below the confidence threshold and count as an abstention. The alias keeps Python out of the mandatory batch loop. The evaluation prints the parse method, confidence and redacted preview, with phone numbers and street numbers masked.

</details>
