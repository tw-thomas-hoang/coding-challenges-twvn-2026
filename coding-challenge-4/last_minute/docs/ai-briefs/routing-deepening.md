# Brief: Routing and vehicle-fit deepening

<!-- Scrubbed public copy of the brief given to the routing research agent. -->

Deepen the geography and vehicle-fit extensions for the coding challenge 4 quote engine in `coding-challenges-twvn-2026/coding-challenge-4/last_minute/`. This is research and prototyping, not a change to the judged `./run.sh` output: the 1M SHA-256 (`320e51cf...`) must stay identical with extensions off.

Ownership: you own only `docs/extensions/geography.md` and a new `docs/extensions/vehicle-fit.md`. Another tab (the ADR writer) owns the rest of `docs/`, and the build agent owns `src/`, `test/`, `scripts/`, `README.md`, `AGENTS.md`, `GLOSSARY.md`. Do not edit those. When you finish, send the ADR writer one note asking it to link `vehicle-fit.md` from `docs/extensions/README.md`, and confirm delivery (a busy tab queues prompts; check its transcript). No `git add`, no commits, no posting.

Context: the brief (`../README.md`) models only the pickup side: origin hub capacity, pickup day, and `promised_date = pickup_day + lane transit_days (+ extra days per extra_day_km after the roads date)`. Delivery to the door is not simulated; parcels are not routed hub to hub; addresses stop at ward level. Thomas's concerns: trucks cannot enter `ngách`; a motorbike should not carry 200 kg across a bridge or busy road. Both are real and outside the acceptance criteria; the brief's creative bonus list includes "an LLM that turns a messy address into the structured input" and "a third vehicle type". Read `docs/extensions/README.md`, `geography.md`, `address-nlp.md` and `promise-accuracy.md` first.

Question: what do production routing systems (map and navigation apps, ride-hailing and courier dispatch) handle that our design does not, and which of those matter for parcel pickup and last-mile delivery in Vietnamese cities with `ngõ`, `ngách` and `hẻm`?

Start from raw material, not summaries:
- OpenStreetMap extract for Vietnam (or Hà Nội and Hồ Chí Minh City), with raw tags for road type, access per vehicle (motorcar, motorcycle, heavy goods vehicle), `maxweight`, `maxwidth`, `oneway`, and conditional restrictions such as truck bans by hour.
- Official truck-ban decisions from Hà Nội and Hồ Chí Minh City, as primary documents.
- Carriers' published weight limits for bike delivery (GHN, GHTK, Ahamove, Grab Express, Lalamove), from their own pages.
- The brief's `roads.json` and `mapping.csv`, to mark where the brief's abstraction stops.
- Primary engineering sources on how production systems compute routes and arrival times: engine docs (GraphHopper, Valhalla, OSRM) and companies' engineering blogs. Label each claim opened with its URL; never cite from memory.

Prototype every choice an experiment can settle, in `$TMPDIR` only, and recommend from what you observe:
1. Tag coverage: what share of alleys in a city sample carry width or access tags? If coverage is thin, say what the router can and cannot know.
2. Linehaul vs last mile: precompute all depot pairs from `roads.json` (time and memory) vs an embedded street router for the last mile. Measure both.
3. Vehicle profiles: motorbike vs truck on the same city sample pairs. Count routes that change, and routes a truck cannot complete at all.
4. Time dependence: apply one truck-ban window and measure how many truck routes become invalid or slower at different departure hours.
5. Engine agreement: GraphHopper vs Valhalla (or OSRM) on the same sample pairs; explain every disagreement above a stated threshold.
6. Tours: one hub-day of seeded parcels through `jsprit` or OR-Tools with a bike carry limit and time windows, against one-parcel-per-trip. Report distance, vehicles needed, and how many parcels need a truck or a split.
7. Arrival-time honesty: on seeded synthetic trips with known truth, compare a shortest-path time with a percentile-based promise, and show what that does to late deliveries.

Use property tests: no route uses a road forbidden for its vehicle; route cost never beats the best the reference graph allows; the same input gives the same route. Count a check as outside evidence only if it comes from the rules (tags, ban texts), a second engine, or a spot check against public directions labelled as such.

Write the findings into `docs/extensions/geography.md` and the new `docs/extensions/vehicle-fit.md`, cross-linked with `address-nlp.md` and `promise-accuracy.md`. For each: the requirement, what production systems do (with sources), the measured prototype results, a recommendation from the evidence, the day-one seam for the rebuild (check the built code in `src/` to name it accurately), and its cost estimate (labelled). Copy prototypes worth rerunning into `dev/spikes/<claim-name>/` only if Thomas approves later; for now keep them in `$TMPDIR` and describe them.

Leave these to Thomas and Grace as questions, with the evidence that bears on each: the motorbike carry limit as policy; whether to build last mile at all; paid map data vs open data plus human review; whether promised dates use p50 or p90; whether to split a parcel's trip into truck linehaul plus motorbike last mile.

Rules: evidence labels observed, opened, reported, inferred; never upgrade. Public-safe: no local paths, notebook or source IDs, private conversations, criticism of other teams. Write in `w-thomas`, reader `team-in-public`. After the last edit run once from `last_minute/`: `mise exec -- bb check:docs`, `mise exec -- bb check:public-safe-generic`, `w-thomas-score --reader team-in-public` on both files. Report results, recommendations and the open questions, then stop.
