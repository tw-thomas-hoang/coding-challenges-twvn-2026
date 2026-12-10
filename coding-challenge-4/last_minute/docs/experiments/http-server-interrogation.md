---
aliases:
  - HTTP server interrogation at 46cb165
category: experiment
---

# HTTP server interrogation at 46cb165

The historical HTTP demo can acknowledge twice a hub-day's capacity when request timestamps arrive out of order. A five-request sequence reproduces the failure without load or a probabilistic race. The [repository-local spike](../../dev/spikes/http-server-interrogation/README.md) pins the source, dependencies, and sibling dataset to commit `46cb165` and gives the runnable commands.

## Pre-registration


Registered after the run. The integration reruns and complete output logs are recorded in [the reproduction guide](../reproduce.md).
- Question: At historical commit `46cb165`, does the loopback HTTP adapter preserve capacity and give an explicit JSON response under bad input, lifecycle changes, and concurrent requests?
- Hypothesis: The adapter preserves its documented trusted-demo happy path, but caller clocks, duplicate hold IDs, and unhandled HTTP errors can break the broader intended guarantees. This hypothesis is reconstructed after the runs, not registered before them.
- Metric: Acknowledged and recorded grams versus effective hub-day capacity; HTTP status/body or absence of response; state before and after release/stop/restart; unanswered requests classified by whether state was applied. Historical latency and connection counts are workload- and runtime-specific observations.
- Decision rule: One reproducible sequence exceeding capacity or acknowledging a different reservation rejects an unconditional capacity claim. A request with no response or a non-JSON response rejects an unconditional JSON-response claim. Keep transport failures separate from domain-state failures.
- What would falsify it: A fresh `46cb165` server on the documented dataset rejects the late booking or keeps confirmed grams within capacity, binds duplicate acknowledgements to matching reservations, and consistently returns bounded JSON errors for the reported malformed requests. A race run with zero failures alone does not falsify the deterministic counterexample.
- Verdict: Historical evidence rejects the unconditional claims. The integration rerun also observed `confirmed_g=160000` on `capacity_g=80000`. Additional request, path, and occupied-port probes ran during integration. The reproduction guide distinguishes those observations from unverified reconstruction modes.

## Evidence and provenance

The [full coordinator-verified report](../../dev/spikes/http-server-interrogation/evidence/interrogation-46cb165.md) is preserved in full, including all input findings F1–F12, lifecycle findings 1–9, concurrency findings F1–F6, controls, and the stack comparison. Only absolute paths were scrubbed. Historical temporary paths in the report identify the original working artifacts; the portable commands do not require those paths.

The original [input probe](../../dev/spikes/http-server-interrogation/inputs/repro.sh) and its [curl helper](../../dev/spikes/http-server-interrogation/inputs/lib.sh) cover representative F1–F7 cases. The original [575-line concurrency file](../../dev/spikes/http-server-interrogation/harness/ac_harness.clj) is preserved unchanged, including its original `ac-harness` namespace.

The remaining original input and lifecycle scripts were unavailable. The [additional input probes](../../dev/spikes/http-server-interrogation/inputs/reconstructed.sh), [bounded socket probes](../../dev/spikes/http-server-interrogation/inputs/lifecycle_reconstructed.py), and [in-process lifecycle probes](../../dev/spikes/http-server-interrogation/harness/lifecycle_reconstructed.clj) are labelled reconstructions. The reproduction guide identifies which modes were executed.

No diagram is needed because the reproduction guide gives a linear checkout, launch, request sequence, and cleanup procedure without a separate deployment topology.

## What the historical results establish

| Boundary | Historical evidence | Limit |
|---|---|---|
| Capacity with distinct IDs | Last-room races recorded zero over-allocation | Does not cover caller-clock ordering or duplicate IDs |
| Expiry and request ordering | Two 80 kg bookings recorded on an 80 kg hub-day | Deterministic sequence is stronger evidence than any fixed race count |
| Identity and release | Duplicate IDs acknowledge other reservations; release can acknowledge an unknown ID before a hold arrives | Counts depend on scheduling and state contamination |
| Request handling | Missing order ID hangs; malformed JSON closes without status; unknown paths can return HTML | Historical JDK behavior, not a measurement of today's adapter |
| Lifecycle | Stop can precede a handler's mutation; restart loses booking state | Volatility was documented; no durability guarantee existed |
| Transport under load | Idle-limit and listen-queue failures can leave applied requests unanswered | Depends on macOS/JDK settings, warm-up, and concurrency |

The coordinator's report distinguishes its own reruns from the original investigators' results. Stop-in-flight and wildcard port reuse were not coordinator-rerun. The 2 MiB accepted-body check and short stalled-body observation were rerun; the original 200 MB OOM and 75-second stall are preserved historical evidence only. The new safe commands cap bodies at roughly 2 MiB and individual stalled-socket observations at two seconds.

The full report retains the red/green stack comparison: JDK 10/18 contract cases, Ring/reitit/Muuntaja with Jetty 18/18, and the http-kit alternative 18/18. Those are historical prototype outcomes, not a new contract-suite result or approval to change the production path. HTTP stack changes cannot by themselves fix caller timestamps, raw date identity, or duplicate reservation identity.

## Rerun and interpret

From `coding-challenge-4/last_minute/`, after `mise install`, run:

```bash
HTTP_PORT=18080 bash dev/spikes/http-server-interrogation/rerun.sh expiry-seq
```

The wrapper pins Java `25.0.2`, Clojure CLI `1.12.7.1681`, the historical source/dependencies, and `../data` to `46cb165`. No random seed is used. It creates a fresh server and cleans up on exit. Use a free `HTTP_PORT`; first-time dependency downloads require network access.

Use the [historical checkout instructions and shortest `expiry-seq` command](../../dev/spikes/http-server-interrogation/README.md). The guide includes separate commands for every finding group and labels all reconstructed scripts. Expected warm-cache runtime for the deterministic probe is a few seconds [INFERENCE]; no timing for that exact command was recorded. Its expected failure is `remaining_g=-80000`, not a nonzero process exit.

Use a fresh server for each scenario. Several probes reuse fixed IDs and dates. Keep new stdout and the historical server log together, and record the actual OS/JDK. Race counts and latency percentiles are not golden outputs. Do not run the 200 MB OOM, the 75-second stall, or thousands of sockets as a smoke check.

The portable archive deliberately loads `coding-challenge-4/data` and `coding-challenge-4/last_minute` from `46cb165`. Running the same probes against the current working tree is a separate current-state experiment. No claim about current behavior follows from this historical report.

## Decision relationship

The nearest existing decision is ADR 0009, `docs/decisions/0009-where-business-rules-live.md`. The domain/transport split matters here: JSON errors belong at the HTTP boundary, while timestamp and reservation identity semantics belong in the domain contract.

There is no reciprocal ADR link today. Required owner edit before adding a Markdown ADR link here: ADR 0009 must link to `../experiments/http-server-interrogation.md`; this experiment can then link back to `../decisions/0009-where-business-rules-live.md` in the same change. The ADR is outside this import's ownership, so the relationship is named in plain text rather than adding a one-way link.
