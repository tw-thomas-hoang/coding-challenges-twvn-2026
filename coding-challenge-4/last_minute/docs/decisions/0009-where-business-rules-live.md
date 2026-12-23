# 0009: Where the business rules live

- Status: Proposed, 2026-12-08
- Drivers: `live-rule-change`, `data-folder-is-truth`, `load-budget`, `ai-edits-code` ([drivers](../drivers.md))

## Decision

We propose plain Extensible Data Notation (EDN) tables, stored with the code, for developer-owned extension policies. The judge's input files still supply the challenge data. Changing a policy table needs a new release.

The five policies below are extension experiments, not submission features. This record says how to represent them if the team adopts them. It does not change which files the judge supplies ([ADR 0003](0003-dated-data-and-board-lookup.md) lists them).

## Context

Once a quoting engine is running, the next requests from operations, finance, and commercial teams are rarely another petrol price row. They are behavioral policies: holding hub capacity during checkout (`capacity-hold`), freezing a quote while a shopper pays (`price-lock-window`), rolling orders past a daily hub cut-off or storm closure (`pickup-cutoff` and `capacity-calendar`), and reconciling backdated fuel boards (`late-board-correction`, [extension proposals](../extensions/README.md)). Holds and late corrections also carry state and replay rules, so they are more than flat lookups.

That leaves the team with a practical ownership question. Right now, developers own every extension policy and can ship releases at least as fast as those policies change (working assumption; the judge's seven-file data folder stays separate under [ADR 0003](0003-dated-data-and-board-lookup.md)). Keeping policy tables in Git alongside the engine puts a rule edit, its matcher, and its tests into one review, at the price of a release per change. Moving rules into an external table or a rule engine promises edits without a deploy, yet brings publishing workflows, version compatibility, and runtime overhead that the team has to carry.

## Code, configuration and publication are separate choices

When teams debate "code versus configuration," they usually collapse three distinct choices into one word. Gregor Hohpe separates them in *The Software Architect Elevator* (O'Reilly, first edition), “Code Fear Not!”: how a rule is written, whether it supplies parameters or executable logic, and whether changes ship before or after deployment. Splitting those three keeps us honest here: an EDN table in Git can still configure an evaluator, and a table stored outside the engine can still behave like a program.

| Question | Choices in this engine | What the choice does not settle |
| --- | --- | --- |
| Representation | Clojure functions, EDN rows, a small rule language, or a visual editor | A friendlier display does not remove ordering, fallback or state-transition semantics |
| Meaning | Parameters for an existing algorithm, or predicates and actions that determine behavior | A JSON or EDN encoding does not make instructions harmless data |
| Publication | Release policy with the engine, or publish a compatible versioned snapshot separately | Separate publication does not require a live database lookup for each order |

Hohpe's chapter also pushes back on the habit of treating code changes as automatically slower or riskier than configuration. With a tested, repeatable release pipeline, shipping code can be practical, and configuration outages show that externalizing rules is not automatically safer either (even if those stories do not measure the risk of our own store). Hohpe still leaves room for configuration when it is designed, tested, and versioned. For us, the takeaway is conditional: while developers own these policies and can release them on pace, building a separate publishing system buys little immediate value (though we have not measured that release cadence or tested an external store).

Note that the challenge's own data folder sits outside this choice. Fees, boards, mappings, and roads belong to the judge-supplied files by brief contract, so bundled extension tables must never override or copy those values.

## Change coupling matters more than the storage label

Asking "code or data?" in the abstract hides what actually breaks when a policy changes. In *Software Architecture: The Hard Parts* (O'Reilly, first edition), “Build Your Own Trade-Off Analysis,” Neal Ford, Mark Richards, Pramod Sadalage, and Zhamak Dehghani trace entangled dimensions and ask what a change in one forces elsewhere. Applied to our five extension policies, four concrete coupling points show up (our own analysis, not book cases):

- Changing an existing threshold can stay a row edit when the evaluator already understands the field, though boundary and priority tests still move with it.
- Adding a new predicate changes both the evaluator and the accepted table shape; putting that row in a database removes none of that semantic coupling.
- Publishing a newer policy while an older evaluator is running creates compatibility risk: a row can pass a structural schema and still ask for an action the older evaluator cannot run.
- Changing a stateful policy touches retained state and replay, so rolling back code does not automatically undo reservations or decisions made under the newer rule.

That is why a quick matcher edit in one rehearsal tells us about that change, not that every future policy will fit the same table untouched.

Neal Ford, Rebecca Parsons, Patrick Kua, and Pramod Sadalage trace the same coupling at the schema edge in *Building Evolutionary Architectures* (O'Reilly, second edition), “Evolutionary Data”: schemas should evolve incrementally with tests and versioning beside their consumers, because a shared database table lets one schema edit ripple across multiple services. That points to a real alternative if we ever need independent publishing: a reviewed, immutable external snapshot that each engine loads at startup (avoiding per-order network calls). Choosing that path means taking on publication ownership, compatibility checks, failure handling, and rollback, and if two consumers need different semantics, sharing one table can add coordination rather than remove it. (A single publishing owner is one remedy, not a rule prescribed by the book.)

## Options

Timings come from throwaway prototypes of the extension policies on OpenJDK 21, not from the submitted engine. They are medians of three warmed runs on a 100,000-order slice (observed). The per-1,000,000 column is a linear projection (inferred). Rule-add times are single rehearsals by one developer.

| Option | Where rules live | Per order | Per 1,000,000 | Rehearsed rule add | Notes |
| --- | --- | --- | --- | --- | --- |
| `plain-edn-tables` | EDN tables in the repository, read once at startup | `192.1 ns` to `2.87 µs` | `0.2 s` to `2.9 s` | `2` to `5` min | A new predicate column needs a small matcher edit |
| `external-policy-snapshot` | A validated, versioned and reviewed snapshot published outside the engine and loaded at startup | Not measured | Not measured | Not measured | Releases independent of the engine. Adds a publishing workflow, an owner and rollback work. Live database speed is unverified |
| `small-policy-interpreter` | EDN rules in the repository, run by a small pure interpreter | `459.0 ns` to `4.24 µs` (`1.5x` to `2.4x` plain tables) | `0.5 s` to `4.2 s` | `1` to `4` min, no code edits when the existing interpreter operations are enough | A new operator changes the interpreter. An over-broad `:when true` catch-all mapped zero weight to `:over-capacity` |
| `rule-engine-library` (`odoyle-rules` `1.3.1`) | A library keeps the rules | `18.25 µs` to `93.27 µs` (`73x` to `95x`) | `18 s` to `93 s` | `4` to `15` min | New exception rules fired overlapping rules until sibling rules gained negative guards |
| `statechart-library` (`fulcrologic/statecharts` `1.4.0`) | A library keeps the rules | `178.82 µs` (`62x`) | `179 s` | about `12` min | Working memory kept stale outputs after unhandled duplicate requests |

Evidence limits:

- A same-model reader scored `19/20` on EDN cases and `10/10` on ten different interpreter cases. That is not a matched comparison, and it says little about human readability. No independent reader has scored it ([rule-representation comparison](../experiments/rule-representation-comparison.md)).
- The full-length 1,000,000-order checks ran with all policies disabled. They matched the stored output checksum. Enabled-policy timing for 1,000,000 orders is unverified.
- Libraries took `62` to `95` times as long as the plain tables. Projected over 1,000,000 orders, one library run (`18 s`) fits inside the 60-second budget, and the other two (`93 s` and `179 s`) do not.

## What the small rule language buys

The interpreter is more than a different spelling for a Clojure map. It gives rules a vocabulary of allowed facts, predicates and actions. A new row can combine operations the interpreter already knows without a matcher edit. The rehearsals demonstrate that benefit for the changes tried.

The same boundary creates work for the team. Someone must define what happens when predicates overlap, when no row matches, when a field is missing, and when an older evaluator sees a new operation. Error messages need to identify the row and the unsupported operation. A stateful policy must also define its transition and replay behavior. Encoding those choices in data does not remove them.

Hohpe's *The Software Architect Elevator* (O'Reilly, first edition), “Code Fear Not!”, warns that a configuration language can retain the complexity of programming while losing familiar tooling. The lesson is not to reject a small language automatically. It is to ask whether the language removes repeated evaluator work while preserving understandable diagnostics, tests and change history. A domain-specific language (DSL) with a narrow, documented vocabulary can do that; an ever-growing set of special operators may not.

Plain tables make the trade-off differently. Clojure implements a new condition directly, and developers can inspect that function with their normal tools. The table and matcher then change together. The interpreter moves some of that work into reusable operations and its own semantics. The unmatched reading scores cannot tell us which arrangement people will understand faster.

Clojure books reinforce keeping rules as plain data first and resisting unnecessary language machinery. Michael Fogus and Chris Houser (*The Joy of Clojure*, Second Edition, Manning Publications, 2014, chapters “Data-oriented programming”, “Macros”, and “Clojure changes the way you think”, reported, chapter not verified) describe “data-programmable engines” that separate declarative specifications from interpreting functions so rules can be inspected, replayed, and simulated. When teams consider macros or an internal DSL, their rule of thumb is blunt: do not write a macro if a function will do, and “just because you can create a DSL, doesn't mean you should.” Macros give up first-class function composability (`apply`, higher-order functions), and every DSL adds new syntax and semantic hazards. They also note the main counterargument for a compile-time macro DSL: compiling a declarative specification down to primitives (as in their `defunits-of` example) can avoid runtime interpretation overhead. We did not benchmark a compile-time macro against the `1.5x` to `2.4x` interpreter cost.

Ben Vandgrift and Alex Miller (*Clojure Applied: From Practice to Practitioner*, The Pragmatic Bookshelf, 2015, chapters “Creating Components” and “Formatting Data”, reported, chapter not verified) similarly store immutable rule sets inside components and recommend EDN for structured configuration. They add two operational guards: always parse EDN with `clojure.edn/read-string` rather than Clojure's `read-string` (which evaluates `#=(...)` forms), and remember that EDN is slower than binary formats and has weaker cross-language tooling than JSON if non-Clojure services later consume these policy tables.

A rule engine adds another capability: it can manage rule activation and chains of consequences. A statechart library makes permitted transitions explicit. Those capabilities may matter for a future policy, but they are not interchangeable with a small predicate interpreter. The prototype defects show where the tested integrations needed care; they do not establish that every rule engine has overlapping guards or that every statechart leaks state.

## Policy boundaries and reversible changes

In *The Software Architect Elevator* (O'Reilly, first edition), “Architecture Is Selling Options,” Gregor Hohpe explains that a design can preserve a later choice, but the option costs something now and still costs something to exercise. Here the later choice is whether a concrete policy needs an interpreter, a library or independent publication. We preserve that choice by keeping policy evaluation separate from file access and state mutation. We are not proposing an adapter for every possible rule product.

Neal Ford, Rebecca Parsons, Patrick Kua and Pramod Sadalage make a related distinction in *Building Evolutionary Architectures* (O'Reilly, second edition), “Building Evolvable Architectures.” “Last Responsible Moment” cautions against both premature generality and delaying a decision until it blocks delivery. “Build Anticorruption Layers” describes isolating the semantics a system needs from a library API, while warning against abstracting everything in advance.

Our boundary should therefore follow an actual policy. Stateless evaluation takes facts and returns an outcome. A hold policy also needs prior state, an explicit event and a date, then returns a result and next state. A library that owns state internally may require a different integration. One universal `fact -> outcome` signature would conceal that difference rather than make migration cheap.

The same chapter's “Make Decisions Reversible” section discusses mechanisms such as blue/green deployment and feature toggles. Our application needs a further distinction: returning to an earlier code version is different from reversing business effects. Before a policy changes a long-lived stream, replay must identify the policy version and retained state it needs. The capacity-hold migration estimate below does not establish that work for every policy.

## Fitness functions protect named characteristics

Architectural fitness functions objectively assess architectural characteristics. Neal Ford, Rebecca Parsons, Patrick Kua and Pramod Sadalage explain this definition in *Building Evolutionary Architectures* (O'Reilly, second edition), “Fitness Functions.” The chapter allows automated and manual assessments, distinguishes them from ordinary domain tests, and notes that monitoring needs an objective outcome to become a fitness function.

For this engine, clock-free evaluation and the load budget are architectural concerns. Trigger, boundary, priority and replay cases check domain behavior. Both kinds of evidence matter, but calling every rule-row test a fitness function would not increase its coverage. Nor does exercising every row prove all interactions or fallback orders correct.

The proposed checks in [ADR 0004](0004-contracts-for-agent-edited-code.md) make those concerns concrete without inventing a new gate here. A profile can explain a cost; an agreed acceptance run can fail a performance requirement. The enabled-policy full-load check is still missing, so the microbenchmarks cannot prove that a representation change preserves the complete engine's latency.

Keeping the choice and its rationale together also matters. [ADR 0008](0008-linking-decisions-experiments-and-scratchpads.md) explains the decision-record argument from Richards and Ford's “Architecture Decisions”: a future team needs the ownership and release assumptions, not only the chosen format. If those assumptions change, the external-snapshot alternative deserves a fresh comparison.

## Rules

1. Always read the challenge inputs from the judge's folder. That includes any threshold the brief puts in a data file. Keep only extension conditions and actions with the engine. Do not bundle defaults that override judge-supplied values.
2. Keep policy tables in the repository and load them once at startup.
3. Keep policy evaluation separate from file access and state changes. A stateless policy takes facts and returns an outcome. A stateful policy also takes prior state and an explicit event and date, and returns a result and the next state. This is a sketch; the extension proposals fix the exact signatures.
4. Keep plain tables until matched readability cases justify adopting the interpreter. The rehearsed changes needed no interpreter edits. The prototypes took `1.5x` to `2.4x` as long to evaluate, and the interpreter adds code to maintain.
5. Do not adopt a rule-engine or statechart library for these policies. None needs multi-step chaining. Reconsider if a concrete policy needs chaining or state tooling.
6. Validate table structure at startup. For each changed rule, test at least one trigger and one boundary, the rule priority and fallback, and, for stateful policies, replay. The full load check stays a separate command ([ADR 0004](0004-contracts-for-agent-edited-code.md)).
7. Store the rule version that replay needs before the team enables policy changes on a long-lived stream. Retained-state and replay cost are unverified.

## Consequences

- A policy change needs a commit and a release. A new predicate column edits the matcher and the tests as well as the table.
- A stable evaluator interface limits changes to pricing code.
- Table loading is startup I/O. Pure matching needs no external read after loading. Stateful holds and replay still need state and may write a log.

## How to undo

A swap to the interpreter or to an external snapshot must migrate existing rules and replay old state, with parity checks. The capacity-hold proposal estimates under half a day for its own interpreter swap ([capacity-hold](../extensions/capacity-hold.md)). Migration time for all policies is unverified.

## Revisit when

- Rule storage: a non-developer must publish a rule without a release, rule changes outpace the release cadence, or independent services must evaluate the same live policy.
- Rule representation: flat tables can no longer express a required chain of rules clearly.

A trigger starts a review. Supersede this record only after the team accepts an alternative ([ADR 0008](0008-linking-decisions-experiments-and-scratchpads.md)).

## Open questions

- A reviewer who did not write the prototypes should score matched examples for both formats. The team has not yet named that reviewer. The scores decide whether the interpreter's readability is worth its `1.5x` to `2.4x` evaluation time.
- Should every table row need an explicit `:action`, checked at startup? A missing `:action :scaled-cap` caused the one blind-read miss. This is proposed, not decided.

## Scratchpads

- [02a_capacity_hold.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02a_capacity_hold.clj)
- [02b_vehicle_fit.clj](../../dev/last_minute/coding_challenge_4/dev/demo/scratch/02b_vehicle_fit.clj)
