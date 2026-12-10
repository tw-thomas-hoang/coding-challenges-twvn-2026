# Brief: Routing extension build, test-first, with scope corrections

<!-- Scrubbed public copy of the brief given to the routing agent. The scope correction at the end was sent after launch. -->

/poteto-mode Read <workspace>/.agents/skills/poteto-mode/SKILL.md in full first.

Task from Thomas: deepen the routing extension of the coding challenge 4 engine in coding-challenges-twvn-2026/coding-challenge-4/last_minute/ (git branch coding-challenge-4/last_minute). The research is done: read docs/extensions/geography.md and vehicle-fit.md in full, plus address-nlp.md, promise-accuracy.md, capacity-hold.md, README.md, AGENTS.md, GLOSSARY.md, and the code in src/ and test/. Deepening means turning the strongest findings into a working, tested extension slice, the way capacity-hold was built, and measuring what the research could only project.

Build, test-first, behind its own command (like bb ext:demo), never in the judged path:
1. Vehicle-fit gate as data: an EDN decision table over chargeable weight, dimensions, road access and departure hour that returns motorbike, van (only if the table enables it) or truck, or a split into truck linehaul plus motorbike last mile. Defaults come from the carrier and law figures in vehicle-fit.md; mark every policy value "delegated default, Thomas to confirm" in the journal.
2. Last-mile routing in-process from Clojure: embed GraphHopper as a Java library (the research measured it over localhost HTTP; measure in-process), with motorbike and truck profiles, turn costs on, and a time-window truck-ban area from the Hanoi decision cited in geography.md. Include the silent-snap guard the research found: reject or flag a route whose snapped endpoint is more than a set distance from the requested point.
3. A route cache keyed so repeated pairs never hit the router; measure hit rate and p99 latency on a seeded hub-day.
4. Address to point: the brief stops at ward level. Use the simplest honest bridge (ward centroid or a seeded point inside the ward) and say what it cannot know; if address-nlp.md's parser exists in code, reuse it, otherwise do not build it here.
5. A promise for the last mile at the percentile the research measured (p90 vs p50), computed from the route time, reported beside the brief's promised_date, never replacing it.

Rules:
- The judged ./run.sh output must not change: the 1M SHA-256 320e51cf... stays identical. Put GraphHopper in a deps.edn alias used only by the extension command, so the judged uberjar does not grow. Run the 1M bench once at the end to prove it.
- Real TDD: each slice starts with a failing test you actually run. Keep a journal at $TMPDIR/cc4-routing-journal.md (slice, red command and output line, green command and output line, files). Property tests from geography.md: no route uses a road forbidden for its vehicle; same input gives the same route; route cost never beats the reference.
- Map data: never commit the OpenStreetMap extract or GraphHopper's graph cache. Add a bb task that downloads a pinned extract and checks its SHA-256, and add the data and cache folders to last_minute/.gitignore. Respect .gitignore everywhere.
- Prototype any choice an experiment can settle and recommend from what you observe (for example in-process vs HTTP, cache key design, snap threshold). Leave policy to Thomas and Grace as questions with evidence: reject, slip or split when a truck hits a ban; p50 or p90; van tier; paid map data.
- You own: src/last_minute/coding_challenge_4/ext/routing*.clj and ext/vehicle_fit*.clj (or similar names under ext/), their tests, new bb tasks in bb.edn (keep per-task :requires), deps.edn aliases, .gitignore additions, docs/extensions/geography.md and vehicle-fit.md updates, and one spike folder under dev/spikes/ for throwaway measurements. Do not edit ADRs, other extension pages or core/ and shell/ code; if core needs a seam, describe it in the journal for Thomas.
- No git add, no commits, no pushes; the coordinator commits from your journal. Public-safe docs: no local paths, account details or private remarks. Write docs with w-thomas, reader team-in-public.

After the last edit run once from last_minute/: mise exec -- bb check:engine, the new extension tests and demo, mise exec -- bb bench:load (SHA must match), mise exec -- bb check:docs, mise exec -- bb check:public-safe-generic, w-thomas-score on changed docs. Report: what works, measurements with labels, delegated defaults, open questions, suggested commit order from the journal. Then stop.

Scope correction from Thomas (sent after launch; supersedes the parts above it contradicts):
1. Last mile is far too big for this challenge's scope. It is a minimal viable demo showing how the seed dataset was extended to enrich the problem space within an 8-hour box: one city sample, one seeded hub-day, motorbike and truck profiles, one ban window, the snap guard, the cache. No van tier build-out, no tours, no address parser. The docs say how the seed data was extended and how long it took.
2. Free options only: OpenStreetMap and open-source GraphHopper. No paid map data or paid APIs; that open question is closed.
3. The promise percentile is the main drill: define the service level indicator (share of parcels delivered by the promised time), SLO candidates (p50, p90, p95) with late rate, promise length and error budget per hub-day, and an internal SLO kept separate from a customer-facing SLA. Measure on seeded synthetic trips with stated assumptions, show sensitivity to rush hour, rain and ban windows, connect to promise-accuracy.md, and recommend from the measurements. The percentile and any SLA terms stay Thomas's and Grace's call.
