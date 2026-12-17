# Merger Day at Mini Delivery/works

## Launch

Open [index.html](index.html) in Chrome or Edge. Bring the HTML and the [PDF fallback](merger-day.pdf) to the presentation laptop. The artwork, notes and code are embedded. The PDF shows all reveals on one page per slide.

| Control | Action |
| --- | --- |
| →, ↓, Space, Page Down | Next reveal or next slide |
| ←, ↑, Shift + Space, Page Up | Undo the reveal or return to the previous slide |
| Shift + → / ← | Skip to the next / previous slide |
| O or G | Open the overview and jump to any slide |
| Home / End | First / last slide |
| F | Toggle full screen |
| P | Open private notes with a timer and remote controls |

The controls are at the bottom right. Open **Notes** before going full screen. Allow the pop-up if your browser asks, then move the notes window to the presenter’s screen. Share or project only the audience deck window. Use this guide as a fallback if the browser blocks the pop-up.

## Rehearsal flow

Lead with the acceptance criteria, then explain the technology, trace a parcel across the merger and inspect the code flow. Use 10–15 minutes for the talk and walkthrough. Keep the experiment details in private notes when time is tight. Slide 22 cues the judge’s separate live change. Slides 23–24 are appendix material.

| Slide | Say and do |
| --- | --- |
| 1–3 · Introduction | Introduce the team and the rule changes. The customer needs an accurate price and delivery date. |
| 4 · Address change | Reveal the merchant’s new address at the same physical pickup location. |
| 5 · Acceptance criteria | Establish both compatibility guarantees. Reveal how arrival order, replay, exact numbers and the time budget constrain the design. |
| 6 · Technology | Explain the actual Clojure/JVM learning goal, exact-number reader, date calls and pinned build. Reveal the measured alternatives and their costs. |
| 7 · Parcel timeline | A June 30 order retains its price. Reveal the July 1 pickup hub, then the July 2 delivery promise. Link pricing, dispatch and shared dated-board lookup to those decisions. |
| 8 · Module map | Locate the stream, dispatch owner, pricing and routing. Follow the labeled calls and distinguish loaded rules from mutable dispatch state. |
| 9 · Stream and dispatch | Follow one input line to a flushed quote. Show dispatch nested inside the stream loop. Reveal the new-ID branch and hub capacity accounting. |
| 10–11 · Rules and state | Explain rejection priority, run-local first results and booked grams. Distinguish independent pricing from arrival-order reservations. |
| 12 · June price | Reveal the rounding of 36,050 to 36,000 VND. Explain the three rounding steps if asked. |
| 13 · Address compatibility | Compare July old/new formats from equal capacity state. Contrast with a June order retaining its original pricing rules. |
| 14–15 · Capacity and routing | Reveal bookings one at a time, then the 110 km indirect route. Explain the difference between a capacity hub and an old-province routing depot. |
| 16 · One million orders | Start with AC-09’s 60 s limit. The [core prototype](../last_minute/docs/experiments/parallel-pricing-gain.md#result) took 4.88 s on uncompressed input. Reveal the [submitted engine](../last_minute/docs/reproduce.md#candidate-verification) at 11.02 s including decompression. Its million quotes matched the Python reference. The other acceptance criteria have separate checks. |
| 17 · Scaling up | Explain the proposed standby, parallel pricing and ordered hub owners. |
| 18–20 · AI and lessons | Show the scoped briefs and artifacts, the numeric stream regression, and how the experiments changed design decisions. |
| 21 · Demonstration | Return to the merchant’s questions and run the launcher walkthrough below, or use the expected outputs for a code walkthrough. |
| 22 · Live change | Rehearse the 35 to 34 km threshold. Apply the actual rule and scenario provided by the judge during the exercise. |
| 23–24 · Appendix | Discuss the independent extension demos or simulated promise calibration when asked. |

On slide 16, introduce the [checkout hold demo](../last_minute/docs/reproduce.md#step-4-verify-each-current-extension) as a separate experiment. Sixteen shops compete for the last slot and one gets it. Neither timed run includes the extensions. The prototype and submission used different code and input preparation, so the gap cannot tell us what an extension costs.

## Real CLI walkthrough for presentation day

Use the team’s submission branch. From the last_minute directory, prepare the launcher ahead of time with **./run.sh --setup-only**. A new installation may need network access to fetch tools and dependencies.

Paste the following in that same directory. It takes the public fixtures as input, gives each block fresh state, and demonstrates replay by sending a repeated ID with a changed weight in the same process.

```bash
python3 - <<'PY'
import json
import subprocess

with open("../examples/worked-examples.json", encoding="utf-8") as source:
    blocks = {block["name"]: block["orders"] for block in json.load(source)}

scenarios = [
    ("July 7, old address", blocks["order-0007"]),
    ("July 7, new address", blocks["order-0008"]),
    ("June order slips past the merger", blocks["order-0016 and 0017"]),
    ("Indirect route", blocks["order-0020"]),
]
first = blocks["order-0007"][0]
scenarios.append(("Same ID, changed weight", [first, dict(first, weight_g=0)]))

for title, orders in scenarios:
    print(f"\n{title}", flush=True)
    payload = "".join(json.dumps(order, ensure_ascii=False) + "\n" for order in orders)
    subprocess.run(["./run.sh", "../data"], input=payload, text=True,
                   encoding="utf-8", check=True)
PY
```

- **July formats.** Both produce 26,000 VND and promise 8 July. Start each run from equal hub state.
- **Slipping pickup.** Both are 138,000 VND. Order 0017 picks up on 1 July and promises 2 July. The hub comes from the scheduling rule. The wire quote exposes the pickup date and omits the hub field.
- **Shortest road.** Order 0020 returns 110 km.
- **Retry.** The changed input replays the first 26,000 VND quote with the duplicate flag. The dispatch regression separately verifies no added booking.

To practice a rule change, copy the seven data files and compare the same active 35 km order with the motorbike cutoff set to 35 and 34 km. Restart with the edited folder. The base stays 35,000 VND and total goes from 36,000 to 37,000 VND. During the exercise, follow the actual rule the judge gives you. [Submitted threshold test](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/blob/359029a/coding-challenge-4/last_minute/test/last_minute/coding_challenge_4/cli_and_flush_test.clj#L283)

## Mandatory challenge topics

| Official requirement | Deck coverage |
| --- | --- |
| Explain the business, system design and trade-offs (§3.2) | 3–17 and 20 cover the business, startup and runtime boundaries, pricing, dated rules, booking, routing, measured alternatives and proposed scaling. |
| Demonstrate the solution (§3.2) | 21 and the launcher walkthrough above. The slide can also guide a code walkthrough using expected outputs. |
| Show AI inputs, division of work, verification and one mistake (§§3.1–3.2) | 18–19 cover briefs, file ownership, artifacts, independent review, verification and the numeric stream regression. |
| Apply a live rule change (§3.1) | 22 prepares the 10-minute exercise. Apply and test the judge’s actual change live. |
| Answer the 20-million-order question (§3.1) | 17 covers parallel pricing, guarantees on arrival order, state ownership, replay and the proposed standby. |
| Cover both backward-compatibility rules, a full hub, replay and a shorter indirect route (§3.1) | 7, 13–15 and 21. Notes reference the cases and tests. 16 includes the million-order budget and oracle match. |

[Challenge README](../README.md#-3-deliverables-and-evaluation) · [Season Demo Day format](../../README.md#demo-day) · [Submission verification](https://github.com/tw-thomas-hoang/coding-challenges-twvn-2026/blob/359029a/coding-challenge-4/last_minute/docs/reproduce.md#candidate-verification) · [Detailed deck review and evidence](../coding-challenge-4-presentation-review.md)
