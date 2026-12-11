# Rule-representation prototypes (throwaway spike)

> **Not part of the submission.** These throwaway Clojure `1.12.7` prototypes compare three rule representations across five post-submission extensions (`capacity-hold`, `price-lock-window`, `pickup-cutoff`, `capacity-calendar`, and `late-board-correction`). See [docs/extensions/README.md](../../../docs/extensions/README.md) for the findings.

## What each directory contains

| Path | Policy scope | Representations included | Tests and benchmarks |
| --- | --- | --- | --- |
| `capacity-hold/` | Hold lifecycle state machine (`requested`, `held`, `booked`, `expired`, `released`) | `ch.rep-edn-tables`, `ch.rep-data-dsl`, `ch.rep-fulcro` (`com.fulcrologic/statecharts` `1.4.0`) | `test/ch/suite_test.clj` (4-level test suite + `test.check` properties), `src/ch/bench.clj` (100k slice atom / `dosync` / WAL replay benchmark) |
| `time-and-calendar/` | `price-lock-window`, `pickup-cutoff`, `capacity-calendar` decision tables | `proto.plain-edn`, `proto.data-dsl`, `proto.odoyle-engine` (`net.sekao/odoyle-rules` `1.3.1`), `proto.state` (atom / `dosync` / WAL) | `test/proto/test_suite.clj` (4-level suite + 100k slice benchmark), `test/proto/rehearse_rule_add.clj` (`vip-extended-lock` and `typhoon-50pct-cap` rehearsals) |
| `late-board/` | Retroactive fuel-board correction decision table + 2D `(valid, recorded)` index | `proto.bitemporal`, `proto.rep-edn-table`, `proto.rep-dsl-interp`, `proto.rep-odoyle` (`net.sekao/odoyle-rules` `1.3.1`) | `src/proto/test_suite.clj` (4-level suite, `small-delta-waiver` rehearsal, 100k slice benchmark) |
| `blind-read/` | Standalone EDN/DSL cold-read check | `inputs.edn` (specs + 30 inputs, no interpreter code), `answer-key.edn` (held-out expected outcomes) | Hand `inputs.edn` to an outside reader (Grace or a different vendor's model) and grade against `answer-key.edn` |
| `verify_1m_disabled.clj` | Full `1,000,000`-order disabled-policy SHA-256 check | Wires each disabled policy hook into `delivery.shell.stream` | Confirms SHA-256 `9d1266d67fe399666a6eece87ce9f75fa2e7f798c48bc49fab2f1d2e1ba1a012` on `../load/orders-1m.jsonl.gz` |

## Commands to rerun

These prototypes depend on the `delivery.*` namespaces from the first prototype, kept in Git history at commit `8179b68` (which provides `mise.toml` with OpenJDK `21` and Clojure `1.12.7`, plus `deps.edn` and `src/delivery/`). Run the setup below from `coding-challenge-4/last_minute/` to check out commit `8179b68` into a temporary Git worktree, locate its prototype directory, and combine it with the current spike files:

```bash
SPIKE_ROOT="$PWD/dev/spikes/rule-representation"
LOAD_DIR="$(cd ../load && pwd)"
PROTO_WT=$(mktemp -d "${TMPDIR:-/tmp}/cc4-proto-8179b68.XXXXXX")
git worktree add --detach "$PROTO_WT" 8179b68
PROTO_DIR=$(dirname "$(find "$PROTO_WT/coding-challenge-4" -maxdepth 2 -name deps.edn | head -n 1)")
cd "$PROTO_DIR"
```

Override `CC4_LOAD_DATA` or `CC4_ORDERS_GZ` if your `load/` folder lives elsewhere. When finished, remove the temporary worktree from the repository root with `git worktree remove --force "$PROTO_WT"`.

### 1. Capacity hold: 4-level test suite and 100k slice benchmark

```bash
SPIKE="$SPIKE_ROOT/capacity-hold"
DEPS="{:paths [\"src\" \"$SPIKE/src\" \"$SPIKE/test\"] :deps {com.fulcrologic/statecharts {:mvn/version \"1.4.0\"} org.clojure/test.check {:mvn/version \"1.1.1\"}}}"

mise exec -- clojure -Sdeps "$DEPS" -M -e "(require 'clojure.test 'ch.suite-test) (clojure.test/run-tests 'ch.suite-test)"
mise exec -- clojure -Sdeps "$DEPS" -M -e "(require 'ch.bench) (ch.bench/run-all!)"
```

### 2. Price lock, pickup cut-off, and capacity calendar: test suite, 100k benchmark, and rule-add rehearsal

```bash
SPIKE="$SPIKE_ROOT/time-and-calendar"
DEPS="{:paths [\"src\" \"$SPIKE/src\" \"$SPIKE/test\"] :deps {net.sekao/odoyle-rules {:mvn/version \"1.3.1\"}}}"

mise exec -- clojure -Sdeps "$DEPS" -M -m proto.test-suite "$SPIKE/src" "$LOAD_DIR/orders-1m.jsonl.gz"
mise exec -- clojure -Sdeps "$DEPS" -M -m proto.rehearse-rule-add
```

### 3. Late fuel-board correction: 4-level test suite and 100k slice benchmark

```bash
SPIKE="$SPIKE_ROOT/late-board"
DEPS="{:paths [\"src\" \"$SPIKE/src\"] :deps {net.sekao/odoyle-rules {:mvn/version \"1.3.1\"}}}"

mise exec -- clojure -Sdeps "$DEPS" -M -m proto.test-suite "$LOAD_DIR/data" "$LOAD_DIR/orders-1m.jsonl.gz" "$SPIKE/src/proto"
```

### 4. Disabled-policy 1,000,000-order SHA-256 verification

```bash
CC4_LOAD_DATA="$LOAD_DIR/data" CC4_ORDERS_GZ="$LOAD_DIR/orders-1m.jsonl.gz" \
  mise exec -- clojure -Sdeps "{:paths [\"src\" \"$SPIKE_ROOT/time-and-calendar/src\"]}" -M "$SPIKE_ROOT/verify_1m_disabled.clj"
```
