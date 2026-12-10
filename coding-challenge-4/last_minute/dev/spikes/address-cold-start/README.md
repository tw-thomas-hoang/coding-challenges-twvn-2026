# Isolated address cold start

This new wrapper reproduces the current address entry path. It is not an original agent script or a historical timing experiment. See [the reproduction guide](../../../docs/reproduce.md).

From `coding-challenge-4/last_minute/`:

```bash
bash dev/spikes/address-cold-start/rerun.sh
```

Install mise and the root tools first with `mise install`. The root manifest pins uv `0.12.21` and Python `3.14.7`. The wrapper calls `bb ext:setup-address-nlp --venv` with a new temporary directory. That task resolves the mise interpreter explicitly, forbids alternate Python downloads, installs hashed packages, and verifies the actual interpreter is `3.14.7`. The wrapper prints its version again, exports `CC4_PYTHON_EXE`, and runs `bb test:address` and `bb ext:address-eval`. It never replaces the author's `.venv-address-nlp`. The temporary environment is removed on exit.

First use requires network for uv, Python, Maven dependencies, and Python wheels. Allow several minutes on a cold machine. With cached wheels and Maven artifacts, the recorded integration run took `12.79 s` ([log](../../journals/reproduction-verification/address-cold-path.log)). Native wheels and libpython must support the OS and architecture. The original recorded environment was macOS arm64. Unsupported wheels or a native-library load error are failures, not permission to use a different Python silently.

Inputs are `../data/`, `data/ext/wards.csv`, `data/ext/address-aliases.json`, and the 42 labelled cases in `data/ext/address-eval-set.json`. No random generation is involved. The historical expected evaluation is 39/42 hybrid full matches and 34/42 automatically accepted at 100% precision; throughput varies by machine. The test command must exit zero with zero failures and errors. The application evaluation prints results but does not itself assert an accuracy threshold, so compare the summary explicitly.

Provenance was inspected in `bb.edn`, `mise.toml`, `address_nlp_python.clj`, and the existing virtual environment metadata. The first recovery found an unpinned uv task selecting only Python `3.14`. The extension owner then pinned uv and hardened the root setup task, with a fresh-environment proof before freezing application edits. This wrapper delegates to that repaired task rather than retaining a second installer. Historical model and speed results are not upgraded by the new setup recipe.
