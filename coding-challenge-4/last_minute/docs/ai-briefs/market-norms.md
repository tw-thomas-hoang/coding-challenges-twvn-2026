# Brief: Market norms and rule-representation spike copy

<!-- Scrubbed public copy of the brief given to the research and prototyping agent. -->

New task from Thomas: before he decides the business policies, find out what real products do. Use web search; open primary pages (product terms, help centres, API docs, rate sheets); label each claim 'opened' with its URL, or 'reported' if only a secondary source says it. Never invent a number.

Questions (the open policy questions in `docs/extensions/`):
1. Capacity hold: how long do real slot or capacity holds last, are they free or paid, do operators oversell on purpose, and what happens to released room? Look at delivery-slot booking (grocery and e-commerce slot reservations), freight and courier pickup booking, and the travel analogue (airline or hotel holds) for contrast.
2. Price lock: how long does a quoted shipping price stay valid; does it reserve capacity or only the price; on expiry, re-quote or refuse? Look at courier and freight quote APIs.
3. Cut-off: what does a late order count as (order day or pickup day), which day's surcharge applies, and how do carriers handle long holiday closures such as Tết?
4. Late fuel-surcharge correction: how do carriers publish fuel surcharges (weekly or monthly tables, an index such as a diesel price), and do they honour the quoted amount or bill or credit differences? Is there a small-difference waiver?
5. Maps and addresses in Vietnam: what do Vietnamese and regional couriers use (commercial maps, open data, in-house address normalisation, people checking addresses)? Include the post-2025 two-level administrative change where sources cover it.

Cover Vietnamese carriers (for example GHN, GHTK, Viettel Post, J&T Express Vietnam, Ninja Van, Ahamove, Grab Express, Lalamove) and at least two global ones (for example UPS, FedEx, DHL) where public pages exist.

For each question: what is the norm, the range seen, and the outliers, with sources. Then one question for Thomas or Grace to decide. Do not suggest a default.

Write the result into a 'What real products do' section of each matching `docs/extensions/` file, one screen at most, sources as links. Public-safe rules and `w-thomas-score --reader team-in-public` apply. No commits.

Second task, after the first: copy the rule-representation prototypes you ran (plain EDN tables, the data-DSL interpreter, the library candidates, the test lists, the benchmark scripts and the blind-read inputs) from `$TMPDIR` into `last_minute/dev/spikes/rule-representation/`, with a README listing what each part is and the command to rerun it. Rewrite home and temp paths; run `scripts/check-public-safe.sh --generic-only` and report zero hits. You own only that folder and `docs/extensions/`. Another tab writes the experiment file and the ADR from it.
