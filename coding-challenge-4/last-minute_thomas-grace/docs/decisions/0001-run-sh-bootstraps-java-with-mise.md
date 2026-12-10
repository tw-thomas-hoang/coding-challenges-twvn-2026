# 0001: `run.sh` installs a pinned Java with mise, isolated in the team folder

- Status: accepted, 2026-11-27
- Decided by: Thomas

## Context

The judges run `./run.sh` on their own machine, and the brief does not say what that machine has installed. Past reviews show what happens when a submission needs a toolchain that the reviewer does not have:

- In challenge 3, the reviewer could not run one submission that needed Java Development Kit (JDK) 25 and Docker. The score became static and provisional, and the concurrency row lost a point because "static inspection does not prove concurrency behaviour" ([review, line 158](../../../../coding-challenge-3/thiennguyen-2026-11-13.md)).
- Another challenge 3 reviewer downloaded a missing Go toolchain and ran everything ([review, line 17](../../../../coding-challenge-3/jameslu-2026-11-12.md)).

So the engine must run even when the judge has no Java, no Clojure and no Docker.

## Decision

We ship the runtime with the script:

1. We pin exact versions of Java and the Clojure command-line tools in a `mise.toml` in the team folder. We keep only `[tools]` entries with plain version strings in that file, so mise reads it without a trust prompt.
2. We point every mise directory into `.mise/` inside the team folder: `MISE_DATA_DIR`, `MISE_CACHE_DIR`, `MISE_CONFIG_DIR` and `MISE_STATE_DIR`. We always install our pinned mise version into `.mise/bin` with the official installer, using `MISE_INSTALL_PATH` and `MISE_VERSION`, and call it by that path. A mise already on the judge's `PATH` is ignored.
3. We never rely on a Java, Clojure or mise that the judge already has. We never edit shell profiles or install anything globally.
4. Stdin is the order stream. Every install and build step reads from `/dev/null` and runs with `MISE_YES=1`, so no prompt can consume an order line or wait for input.
5. Stdout is the quote stream. All bootstrap and mise output goes to stderr.
6. Judges do not need Docker to run the engine.

The team folder's `.gitignore` must list `.mise/`. That file does not exist yet.

## Consequences

- The first run needs network access and time to download the JDK. Later runs need neither.
- Every machine runs the same Java build, so a judge cannot hit a version we never tested.
- We accept one exception to the isolation: temporary files from mise still land under `$TMPDIR/mise`, outside the team folder.

## Open questions

All four belong to Thomas and Grace.

- `first-run-budget`: the load run must finish in under 60 seconds. How do we keep the one-time download and the jar build out of that time?
- `maven-cache`: by default, Clojure caches dependencies in `~/.m2`, outside the team folder. Where does that cache live?
- `installer-integrity`: how do we verify the mise binary that the script downloads?
- `platforms`: which operating systems and processor architectures do we support, and do we ship `run.cmd`?

## How to undo

Replace the bootstrap block in `run.sh` with a plain `java -jar` call, and state the required Java version in the README. The change touches one script, so the decision is cheap to reverse.
