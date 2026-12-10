# ADR review: not ready to publish

Nine ADRs scored and reviewed against 14 linked experiments. 150 findings, 4 blockers. No revisions appeared during review.

## Fix first
1. ADR 0006:45,51. **Output can stall.** `ready()` does not mean a full line is ready. Choose and test the flush policy.
2. ADR 0007:16. **Standby recovery is undefined.** A local log alone cannot recover acknowledged orders after host loss.
3. ADR 0007:28–41. **The diagram leaves global order undefined.** The duplicate handlers have no way to merge results in arrival order.
4. ADR 0001:16,31. **Cold timing is unresolved.** The 81.6 s setup used Java Development Kit (JDK) 21, not JDK 25. Confirm what judges time.
5. ADR 0009:6,18–23. **Prototype results read as delivery evidence.** Full-load checks ran with policies disabled. The reading trials used different cases.

## Verdict by ADR
- 0001, **needs rewrite:** Lead with the language choice and separate it from the cold-run risk.
- 0002, **needs work:** Fix the unit-mix-up example. The experiment did not isolate the remaining 1.58 s.
- 0003, **needs work:** State the result when no board applies. Separate lookup timings from full-run estimates.
- 0004, **needs work:** Name the default checks and what each one can catch.
- 0005, **needs work:** Compare validators, explain the CSV dependency, and add a reason to revisit.
- 0006, **needs rewrite:** Distinguish line order, JSON member order and when a line becomes visible.
- 0007, **needs rewrite:** Separate today’s command from the unbuilt plan. State its ordering and recovery obligations.
- 0008, **needs work:** Link checks cannot verify claims or prove that the team set criteria before the run.
- 0009, **needs rewrite:** Separate challenge inputs from proposed policies. Cut unverified book attributions.

**Across ADRs:** State the choice first. Label the build, workload and evidence for each number. Keep the seven real hubs distinct from the 37 generated hubs. Put raw runs in experiments; give each decision a reason to revisit.
