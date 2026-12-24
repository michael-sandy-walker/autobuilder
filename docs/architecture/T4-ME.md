# T4-ME design: a capability catalogue the engine works from

Written 2026-12-15 at `8e39fd16` under M-J. Requirements R3, R13 of [the reconciliation](../architecture-reconciliation.md).
Review sections 2.B, 3.C; proposal section 3.

## What is there now

Contracts in `capability/api`: `CandidateCapability` (evolution), `PlanningCapability`, `EvaluationCapability`,
`MergeCapability`, `InterpretationCapability`, the generic `Capability<I, O>`, `ExecutionContext`, `ResourceBudget`.
One built-in each (`agent/*/BuiltIn*`), evolution also `ReasoningEvolution`. The kernel's `CapabilityDescriptor`
has reference, description, provides, requires, input/output contracts and permissions. The engine
(`ExecutionEngine`) dispatches four `ExecutionAgent` roles (`roles/*Agent`, 4,008 lines) over the shared
`CycleContextData`; the roles call the capabilities inside, together with much else (gates, probes, adoption,
heuristics, investigation) that is no capability at all. Substitution is shown for evolution only.

## Target design

- **Inventory first** (`docs/architecture/capability-inventory.md`): every agent and specialised operation
  classified as one of: capability (replaceable, contract-bound), strategy (T4-MF), coordinator (T4-MC), host
  service (model channel, file staging, attempt runner), deterministic infrastructure (build execution, parsing,
  hashing). Expected capabilities beyond the five: verification (compile, package, boot, test gates as measurements;
  shared with T4-MG), goal adoption (equivalence), coverage analysis, log and file investigation, derived-test writing,
  project understanding (cold read). Each heuristic is evidence inside the evaluation capability, not a capability of
  its own (decision D1).
- **Catalogue:** `CapabilityDescriptor` gains what the review lists and the descriptor lacks: resource limits,
  isolation mode (T4-MM), evidence it must return, verification procedure (how certification checks it: the T4-MO
  task replay or a contract test), lifecycle state (from the journal). The catalogue is the journal's registered
  capabilities plus the built-ins registered at bootstrap, so one list answers "what can run".
- **The engine works from the catalogue:** a strategy step (T4-MF) names a capability and its typed input; the
  engine resolves the promoted version and runs it through `AttemptRunner` (T4-MC) and `ProviderHost` (T4-MM). The
  four role classes stop being dispatch units: what they coordinate today (staging, gates, publication handoff)
  moves to coordinators named in the inventory; the `ExecutionAgent` interface and `AgentCapabilityExecutor` go.
- **Every capability has a second implementation exercised in a test** (a scripted one is enough), proving the
  contract alone carries it.

## Migration steps

1. Write the inventory (a document, reviewed by the user before code).
2. Extend `CapabilityDescriptor`; register built-ins with full descriptors at bootstrap.
3. One capability at a time, in the inventory's order: contract (if new), built-in provider, scripted substitute,
   caller moved off the role class. Verification first (T4-MG needs it), then adoption, investigation, coverage,
   derived tests, project understanding.
4. Engine dispatch by catalogue (with T4-MF step 1); role classes reduced to their coordinators, then deleted.
5. Wrappers kept during the move are registered in T4-MT's adapter register with their removal step.

## The verification contract (2026-12-23, accepted by the user: "yes" to all three)

One question: does this tree pass this check? `VerificationCapability` takes a tree, one check (compile, package,
tests, start) and what the check needs from the specification. It answers **passed**, **failed** with the reason, or
**not measured** with why. "Not measured" is never read as a failure.

- **It only measures.** What today's gates repair before or after a build (a missing entry point, a missing test
  dependency, tests that do not compile) stays with the host that asked, which decides on the repair and asks again.
- **One contract for all four checks.** They measure the same thing, a tree, and a project of another kind replaces
  them together. A check is added to the contract when it moves onto it, so the contract never lists one nobody answers.
- **A failure says what was asked** (the user, 2026-12-23): its reason names the request or command as it was sent, and
  what that left out of what the specification writes. A verifier may ask something simpler than is written; then it has
  to say so (T2-FX: "GET /loans answers 500", asked without its query, sent the loop looking in the wrong place).
- **An attempt only where it decides something:** the acceptance of a candidate, its merge, and the closure of a goal. A look
  taken to choose the next step (the self-check, the check before a halt, the trial of a staged repair) is asked
  without one.

The gate classes stay as the hosts: they decide whether to ask, repair, keep the last result and turn the answer into
what their callers read. Order: packaging, start, tests, compile.

## The criteria judgement contract (2026-12-23, C1-C4 accepted by the user, built)

One question: which of these criteria do these files meet? Asked until then through `CriteriaVerificationService`
(1,121 lines), which also decided who answers, remembered, and said what an answer means.

**How it is used** (61 archived runs since 2026-12-07, 845 cycles, nearly all of them firestarter): 539 model readings
for a closure or a work item of the criteria check, 232 readings recorded for a subgoal; 17 readings needed several
prompts, 12 were thrown away because a file had been cut. No reading came back empty or unreadable.

**The request:** what the work is for, the criteria, the files, and what the loop observed of them (the wiring facts, the
test run), as named sections like the evaluation's.

**The answer:** one verdict per criterion, in the order asked, or "unusable" with why.

| Verdict | Means | What the host does with it today |
|---|---|---|
| met | It holds, judged on whole files; a verdict on a cut file may never be this one | Counts toward closing |
| not met | The files shown contradict it or lack it; a part of the files is enough for this | Work item, or the closure is refused |
| not judged, and why | It could not be settled | The closure is put off |
| not about this tree, naming the files it asks for | No reading of these files can settle it | Closes only when the objective is met by the project's tests |

**What stays with the host:** answering a criterion from a record before any model is asked (the test run, the changes
since adoption, the declarations), remembering answers for an unchanged tree, asking afresh, which files are left out
(the accepted derived tests), and what a verdict does to a goal.

**What moves behind the contract:** the prompts, fitting the files into the model's window (one prompt, or several with
the rest outlined), locating the files a criterion is about, and reading the reply.

**An attempt** where a goal closes on the answer: the root's closure, the closing of a goal in the journal, the work item
of the criteria check, and an "already implemented" answer. A look: the check before a pause, before an exhausted
subgoal is given up or a goal is pruned, and a project merge. The journal's closing asks outside its write lock, so an
attempt can be recorded there.

### Decisions

- **C1: a criterion the reply leaves out.** Today it depends on the size of the tree: in one prompt it counts as not met
  and becomes work on code nobody judged; in several prompts it counts as not judged. *Recommended:* not judged, always,
  and asked once more by itself before the closure is put off. How often it happens is not known; the build counts it.
- **C2: who fits the files into the window.** *Recommended:* the provider, because the window is its model's. Then a
  provider that reads files by itself needs no change of the contract. The other way, the host cutting the files, keeps
  one more rule in one place and rules such a provider out.
- **C3: a reason beside each verdict.** *Recommended:* the contract has room for one and the built-in leaves it empty.
  Asking the model for reasons changes the prompt, and with it the verdicts, so it needs its own measurement.
- **C4: one contract with criteria grounding** ("does the specification state this criterion?", `CriteriaGroundingService`).
  *Recommended:* no. It judges a sentence against the specification, not files; the inventory lists it apart.

### Steps

1. The contract; the built-in behind it with today's prompts, compared text for text with the old ones on recorded trees.
2. `CriteriaVerificationService` becomes the host, C1 with it.
3. A scripted judge in its place in a test: closure, work item and journal closing carried by its verdicts alone.
4. The suite, and a field run that reaches closure.

## The scope review contract (2026-12-23, decided by the user, built)

One question: does this change belong to the goal it was made for? Asked today by `LLMSubgoalScopeReviewer`, once per
cycle that changed something, after the engine has run and usually after the merge.

**What an "outside" verdict does today:** the cycle's evidence does not move the goal, and the planner may move the work
to the goal the review names. It takes back no merge. In 62 archived runs since 2026-12-07 (856 cycles): 114 such verdicts.
Of the 112 whose cycle ended, the evaluation had accepted the change in 60 and called the goal fulfilled in 26. No review
failed. Whether holding those goals back was right has not been measured.

**The request:** the goal the change was made for, in its own words; the other open goals and the finished ones, each with
an identifier the reviewer only hands back; and the change -- the files changed and deleted, and what changed in their
declarations.

**The answer:** within, partly, or outside the goal, with a sentence why and, for "outside", the open goal it fits better
if there is one; or "unusable" with why, which holds nothing back.

**What stays with the host:** whether to ask (nothing changed: no question), what a verdict does, and that it never holds
back the repair of a gap a check found (T2-EM). **What moves behind the contract:** the prompt, the summary of the change,
reading the reply.

### What the refused proposals showed (found 2026-12-23)

The project journal refused seven proposals the evaluation had accepted, in five of those runs, as `CANDIDATE_UNMATCHED`. In
all seven the planner ran between the proposal and its evaluation. A guard (T1-DC) kept it from removing the subgoal the
proposal was made for, but the first subgoal it added became the current one all the same. Two things followed: the
evaluator judged the proposal against the added subgoal, and the journal, which holds the proposal under the subgoal it was
made for, no longer recognised it. Reproduced in a throwaway test: same subgoal, recognised; another one current, not. In
the other cycles that reached an evaluation, about 440, it never happened. It is not T2-FY: there the planner ran before the
proposal was made.

### Decisions

- **S1, decided by the user against the recommendation** (which was: the current subgoal stays while a proposal waits): "The
  subgoals of the proposal and evaluation should be identified by their subgoal id's (or something like that) instead of
  having a 'current' subgoal. This would also provide future potential support for multi-environments." Built: a
  proposal carries the id of the subgoal it was made for (`proposalSubGoalId`), and evaluation, scope review, merge, banked
  criteria, progress and closing read the cycle about that subgoal (`goal.ProposalGoal`). "Current" is left with choosing
  what is worked on next. **What several environments would still need:** that choice is one pointer in the goal tree, and
  the cycle's context holds one proposal.
- **S2: the confidence number is dropped.** The user: make it finer, else drop it if it is noise. Asked on 30 recorded
  reviews with the run's model: as today 28 said 0.95; "how many of ten reviewers would agree" 29 said 0.90 or 0.95; "what
  share of the change supports the choice" 24 said 0.95 or 1.00. No answer came under 0.80, the only place it had an effect,
  and no verdict changed. The prompt still asks for it (the prompt stays as it was); an "outside" under 0.80 is "partly".
- **S3: an attempt**, as recommended.
- **S4: whether the review earns its place: not decided** (the user). The 26 goals held back though called fulfilled are the
  cases to read when it is.

### Steps

1. S1, with a test on the recorded shape and a field run.
2. The contract and the built-in, its prompts compared text for text with today's.
3. The guard as the host; a scripted reviewer in a test; the suite and a field run.

## The goal equivalence contract (2026-12-23, G1-G4 accepted by the user, built)

One question: which of these work items, if any, is this one? Asked in two places with two prompts: `GoalAdoptionService`
within a project's plan, and `InputComparison.sameGoal` when another project's goals are brought in.

**How often** (64 archived runs since 2026-12-07): five consolidation passes, two folds, both confirmed with the items
swapped; no goal whose parent was given up went to a new parent by it. The use at an input is the operator's, not counted here.

**The request:** the work item with its criteria; the others, each with its id, text and criteria; what the project is for,
where the items come from two projects; and which of two relations is asked for: *the same work* (finishing one makes the
other redundant) or *belongs to* (the same work or a direct part of it, for a goal whose parent was given up).

**The answer:** the id of the one that matches, or none, with a sentence why; or "unusable" with why, which is read as none.
Items are named by id in both directions, as proposals now are.

**What stays with the host:** which items are compared at all, the order they are listed in, asking again with the two
swapped before a fold, remembering a pair refused that way, the calls allowed per pass, and the fold.

### Decisions

- **G1: when.** *Recommended:* after investigation. Investigation is asked in most runs (evolution alone consulted the
  logs or files 115 times in these 64), equivalence folded two goals. The accepted order has equivalence first.
- **G2: one contract for both places.** *Recommended:* yes, each keeping its own wording at first. One wording for both
  changes what is asked, and there are too few recorded cases to show that the answers stay the same.
- **G3: the confidence number.** Dropped as in scope review: the four recorded matches said 0.95 or 1.0. The built-in
  still reads it and gives no match under today's limit of 0.7.
- **G4: an attempt or a look.** *Recommended:* an attempt inside a run, because a fold retires a goal; a look at an input,
  which has its own record and the operator's review.

## The investigation contract (2026-12-23, I1-I3 accepted by the user, built)

One question: what do these logs or files say about this? Answered today by `LogInvestigator`: a model sees neither
whole, it looks with one probe at a time (search, read, count in a log; list, find, open in a project) until it answers
or its probes run out. Seven callers: evolution's one question on a retry (`LogConsultation`), the lines a returning
refusal is about (`EvidenceReader`), another project read for reference (`ReferenceConsultation`) or for what to bring
over (`CapabilityDiscovery`), reverse engineering (`ClaimProposer`), and Autobuilder's own tickets (`DraftChecker`,
`TicketInvestigator`).

**How it is used** (64 archived runs since 2026-12-07): evolution asked 115 questions, in 36 of the runs, every one
answered; median 21 seconds, 44 minutes in all. A returning refusal had its lines read 8 times.

- **72 of the 115 ask only what named files contain now**, 33 that and what happened, 10 only what happened (sorted by their
  words). The evolution prompt shows whole only the files its subgoal names; the questions are for the others.
- **66 used all eight probes.** An open shows 60 lines, and one question often names several files.
- What comes back is the file as the model typed it again. Whether it is typed right has not been measured: the results
  of the probes are not kept, only the probes.

**The request:** the question; the sources, each a named log with its lines or a project's folder, to be read and never
written; how many probes; and, when an earlier answer was objected to, that investigation and the objection.

**The answer:** the answer in words, the places it rests on (a source and its lines) as data, every probe with its result, and
what was read; or "no answer" with why and the probes made.

**What stays with the host:** the offer to ask and the one question allowed, which sources there are, checking an answer
against them, and what the answer is used for. **What moves behind the contract:** the instructions, the probes and the
conversation.

**Attempts**, as decided for the inventory: evolution's question is part of evolution's attempt; the reading for a returning
refusal, which the host starts, is one of its own. The callers outside a cycle ask through the contract unrecorded, until
their own ticket moves them.

### Decisions

- **I1: an answer that is objected to.** The ticket checks today object inside the running conversation, through a function
  handed to the investigator. *Recommended:* the host asks again, with the earlier investigation and the objection in the
  request. A contract is then data in both directions, and any investigator can go on from it.
- **I2: the places as data.** Today a caller that wants them reads them out of the answer's prose (`EvidenceReader`).
  *Recommended:* the contract has them; the built-in fills them from the prose the same way at first.
- **I3: files typed again by a model.** *Recommended:* a step of its own after the contract, measured first: keep the probe
  results, compare what the answer says a file contains with the file. If it differs, or for the time alone, the host puts
  the exact text of the named files into the answer and the model answers the rest. It changes what evolution reads, so
  not together with a move that is to change nothing.

**The user with the acceptance:** "I think that it's about file search/parse capabilities." Taken so: searching and reading
logs and files is a part of its own (`investigate.FileSearch`) that needs no model and that the host uses directly; the
investigator is the model conversation on top of it. Parsing beyond lines (a class's members, a method's body) is not in
it yet; `structure` and `SubgoalSourcePromptBlock` have that for their own uses.

**I3, measured** (twelve recorded questions asked again with the run's model over the firestarter tree): what the model
typed was right -- of 1,254 lines of code, four are in no file, and those are methods written on one line. But of the 50
files asked for, 33 came whole, 14 in part and 3 not: with several files in one question the probes run out. So the host
gives the files a question names as they are, up to 24,000 characters, and asks the investigator for the rest: all 50
whole, 1 to 10 seconds instead of 7 to 36.

### Steps

1. The contract; the built-in behind it, its conversations compared text for text on recorded questions.
2. The seven callers on it; a scripted investigator in a test.
3. The suite and a field run in which evolution asks. Then I3.

## The derived-test contracts (2026-12-24, W1-W5 accepted by the user, built)

Where the project's own tests are withheld, `DerivedTests` (1,356 lines) writes tests from the wording of each requirement
marked `gate: derived-test`, before the code changes. It splits a requirement into claims, writes one test per claim, has a
throwaway implementation of the change written that never sees the tests, and keeps the tests that pass on it. The kept
tests are frozen, and closure needs them.

**How it is used** (the run archive): 66 runs, on four cases, the last on 2026-11-26; none in the runs since 2026-12-07,
because firestarter marks no requirement. In 31 of the 66 the model was asked; 40 took a kept writing over, some both.

| Asked for | Calls | Model time |
|---|---|---|
| the claims of a requirement | 385 | 108 min |
| a test for a claim | 2,733 | 534 min |
| the same test once more, from the runner's report | 589 | 84 min |
| a throwaway implementation | 95 | 58 min |
| a repaired implementation, told the claims missed so far | 152 | 69 min |
| whether a changed text of a frozen test still checks the claim | 64 | 6 min |

The rewriting saved at least one test in each of the 10 runs that did it. The repaired implementations recovered a test in 2 of 13.

**Three questions, so three contracts** (one per judgement, as decided for the inventory):

1. **Test writing.** Two requests. *Claims:* a requirement, the specification, the project's declarations and existing
   tests; the answer is the claims, each with where its outcome comes from (stated, or a fact of the runtime) and the
   words that give it. *A test:* one claim, the same material, the name the test must have and, the second time, the
   earlier test with the runner's report; the answer is one file, or "unusable" with why.
2. **Trial implementation.** The specification, the sources and existing tests, optionally the claims missed so far, the
   earlier change and what the compiler or the runner said; the answer is files, or "unusable". **The request has no place
   for a derived test**, so an implementation cannot be written towards one.
3. **Test review.** A claim, the specification and a test's text; the answer is whether the test checks the claim as
   worded, and why. The code is not in the request.

**What stays with the host:** which requirements are marked; writing a claim stated twice only once; the trees, the builds
and the runs; which test is accepted and why; the quoted words a test must use; the frozen file, restoring it, a writer's
proposed text; the kept writings; closure. The builds and runs (`BuildBench`, also used by the cold read) become a class of
their own. **What moves behind the contracts:** the prompts, fitting files into the window, reading the replies.

A kept writing is found by a digest that holds the prompts today; it will hold the providers' versions instead, so
another writer never takes over what this one wrote. The eleven kept writings are therefore not found again, and each case
is written once more (20 to 50 minutes).

### Decisions

- **W1: three contracts, or one for the whole of it.** *Recommended:* three. One contract would let the writer of the tests
  also write the implementation they are checked on, and that independence is all the check rests on. One contract would be
  simpler, and leave the check to the provider.
- **W2: claims and tests as two requests, or a requirement in and its tests out.** *Recommended:* two. The host sees the
  claims before any test is paid for: in edit-hunks 206 claims were 143 different ones. The price: a provider that does not
  work claim by claim does not fit.
- **W3: attempts or looks.** *Recommended:* an attempt for the claims of a requirement, for each implementation and for a
  review; the single tests are looks. A writing of edit-hunks would otherwise add about 150 attempts to the journal. What
  became of each test is already kept in `meta/derived-tests.json` and `meta/derived-tests-attempts.ndjson`.
- **W4: a withdrawn provider.** *Recommended:* the requirements stay open and the run pauses with that reason, as for the
  verifier and the criteria judge; but only where a marked requirement still needs that provider.
- **W5: the repaired implementations** (2 of 13 runs helped, 69 minutes). *Recommended:* move them unchanged and decide
  about them afterwards, on their own numbers. Removing them in the same step would hide what the move changed.
  **Decided 2026-12-24 (the user):** they stay.

### Steps

1. `BuildBench` on its own, nothing else changed.
2. The three contracts and their built-ins; prompts, claims and accepted tests compared with today's on the kept writings,
   with scripted replies.
3. `DerivedTests` as the host; a scripted writer, implementer and reviewer in a test, one of them withdrawn.
4. The suite, and a field run on `receiver-questions-withheld` (6 requirements, 40 claims, the smallest case): firestarter
   would not reach this code.

## The criteria grounding contract (2026-12-24, R1-R6 accepted by the user, built)

One question: does the specification state this criterion, or did the loop add it? Asked by `CriteriaGroundingService` when
a goal gets its criteria, before any work on it. The answer is stored on the goal, per criterion, and is not asked again
when the goal is divided or narrowed.

**What the answer does.** A criterion the loop added stays visible as guidance, but it blocks no closure, earns no retries
and is not held against the running application. A goal with only such criteria is optional, unless a check raised it.

**How it is used** (69 archived runs since 2026-12-07; 439 goals with criteria):

| Criteria of | Goals | Criteria | Called added | Who said so |
|---|---|---|---|---|
| the planner's goals | 355 | 1,532 | 148 | the model |
| goals a check raised | 68 | 68 | 68 | the model |
| goals of an import | 6 | 42 | 42 | the model |
| build repairs | 10 | 34 | 18 | a rule; the model for the ones quoting the specification |

Every goal was answered for and no reply was unreadable. No text was judged both ways. A call takes about two seconds; most
are made in the planner's turn and booked under its name, so the inventory's rate (0.09 a cycle) is too low.

Most of the 148 are what the loop should not hold itself to: "Create ConcurrentHashMap.java", "The project compiles without
errors". Whether each of the 148 is right has not been checked.

**The request:** the specification; the criteria, in order.

**The answer:** one verdict per criterion, in the order asked: *stated* (or directly implied), *added*, or *not judged* with
why; each with room for a reason and for the part that is not stated. Or "unusable" with why.

**What stays with the host:** what is never asked (build repairs), carrying an answer over to a goal made from another,
remembering answers for an unchanged specification, and what an answer does. **What moves behind the contract:** the
prompt and reading the reply.

### Found while reading: an import's own requirements count as added

`ProjectInputService.keep` puts the import's goals into the tree first and records it as kept afterwards. The specification
holds kept inputs only, so the import's criteria are judged against a specification without it: in run
`2026-12-08_21-56-29` all 23 criteria of what the operator had asked for, and the 19 of the goals brought along, were
called added. By today's rules that makes the operator's request optional: the project can close without it. Seen in the
one run of these 69 that kept an import; the order is still so in the code.

### Decisions

- **R1: the import defect.** *Recommended:* fix it first, as a ticket of its own (T1): the criteria are judged against the
  specification with that input in it. A test on the recorded shape. Moving first would carry the fault along.
- **R2: a criterion half stated.** At least four of the 148 name a status the specification states and add a message text it
  does not ("returns HTTP 404 with body {"message": "book not found"}"). The whole criterion then binds nothing, the stated
  404 included; the obligations still hold it at the root. *Recommended:* the contract has room for the part not stated,
  the built-in leaves it empty, and nothing else changes in the move. Using it is a step of its own, measured first.
- **R3: goals a check raised.** All 68 were called added, 65 of them for the same sentence, which Autobuilder wrote itself
  ("A class in the application sources declares a 'static void main' method"). *Recommended:* no model for these: the host
  answers "added", as for build repairs. Not for the criteria check, whose goals quote the specification.
  **Built narrower:** only that one sentence is not asked. A goal another check raises may carry refuted criteria, which
  can be the specification's own words.
- **R4: a criterion the reply leaves out.** Not seen in these runs. *Recommended:* as in criteria judgement: asked once more
  by itself, then not judged, which counts as stated, as today.
- **R5: an attempt or a look.** *Recommended:* an attempt, because the answer decides what a closure needs. With R3 that
  is about five a run.
- **R6: withdrawn in the journal.** *Recommended:* no pause. Everything then counts as stated, as when no answer comes
  today: the loop holds itself to more, never to less. The log says so.

### Steps

1. R1, with its test.
2. The contract and the built-in, the prompts compared text for text with today's on the recorded goals.
3. `CriteriaGroundingService` as the host, with R3 and R4; a scripted judge in a test.
4. The suite, and a field run on firestarter, which asks in every run.

## Dependencies

- T4-MF (steps name capabilities) and T4-MC (`AttemptRunner`) for step 4.
- T4-MM for isolation modes in the descriptor (field present early, enforcement with T4-MM).

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| For each catalogue entry, a scripted implementation substitutes in a test without changing the engine, the strategy or another capability | Contracts carry substitution | Yes (evolution only) |
| The engine has no reference to a role class or to `CycleContextData` (bytecode) | Engine works from contracts | Yes |
| The catalogue lists every inventory entry classed "capability", each with a full descriptor | Inventory and catalogue agree | Yes |
| A capability without a declared verification procedure cannot be certified (kernel) | Verification is part of the contract | Yes |
| Frozen-state sweep, T4-MA drivers, a field run | Behaviour preserved | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** heuristics as evidence inside evaluation (recommended: they vote together and are meaningless alone) or
  each as its own capability.
- **D2:** whether the inventory goes to the user for review before step 2 (recommended: yes, it fixes the shape of
  everything after).

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
- 2026-12-22: step 1, the inventory, written and reviewed: the user accepted all five recommendations ("yes") --
  the rule for a capability, no attempt of its own for a capability asked by another, the capabilities outside a cycle
  registered when their own ticket moves them, one contract per judgement, `GoalKindClassifier` deleted (`40547a97`).
- 2026-12-22: step 2 built. `BuiltInCapabilities` records all five capabilities that have a contract (planner,
  evolution, evaluation, merge, interpretation) in the project journal when it is opened: registered, certified for the
  build and promoted. Each one's version is the digest of its class. The descriptor names a `VerificationProcedure`
  (task replay or contract test), and the kernel refuses to certify a capability that names none; event schema 3.
  **Three descriptor fields of the target design are not added yet, because nothing reads them:** isolation mode comes
  with T4-MM (the host should decide it from where a provider came from, not from what the provider says), required
  evidence with T4-MG, and resource limits with T4-MC step 6. Limits need care: the descriptor's digest is
  stored in the journal and a mismatch refuses the capability, so a limit that follows from configuration (a model
  timeout) must stay outside it, as `longestInvocation` does.
  Registration records the four new ones; it does not select them yet. Revoking the planner in the journal changes
  nothing until T4-MC step 6 or step 4 here.
- 2026-12-23: step 2 in the field, firestarter run `2026-12-22_23-56-02` (build `cb939b3f`): all five capabilities
  registered, certified and active before the first cycle, one installation in the whole run, every event schema 3;
  16 evolution attempts started and finished, 9 integrations verified. The operator stopped the run after 15 cycles
  because it was thrashing (T2-FY, T1-II, neither from this step), so it does not show a fulfilled goal on this build;
  the next field run does.
- 2026-12-23: the fulfilled field run owed for step 2: `2026-12-23_01-48-46`, GOAL_FULFILLED, 23/23. Every built-in is attempted
  through the journal now (T4-MC step 6), so revoking one takes effect.
- 2026-12-23: step 3, packaging, on the verification contract (`10066548`). Field run `2026-12-23_09-52-23`: 23/23,
  ended by a known defect of the start check (T2-FX), one packaging check recorded as an attempt, closure not reached.
- 2026-12-23: step 3, the start check, on the contract (`1c29e2bd`); T2-FX with it. Field run `2026-12-23_10-44-20`: GOAL_FULFILLED,
  23/23, 16 verification attempts. A verifier withdrawn in the project journal refuses the root's closure as
  unanswerable, which pauses the run; "not measured" still refuses nothing.
- 2026-12-23: step 3, the tests check, on the contract (`084ab23e`, version 3; suite 5,159). `SuiteRunner` runs the project's test command and
  reads its reports; the answer says how the suite ran (not run, unfinished, unreported, reported) and every test with
  its outcome. `TestRunGate` keeps what is not measuring: which tests are placed in the tree, the services beside it,
  the tree's last result and the comparison with a candidate. The closure's run and a candidate's runs are attempts.
  A withdrawn verifier refuses the closure here too. A tree with no tests passes and says that none was seen, so a
  candidate is never accepted on it as a measured pass.
  Field run `2026-12-23_11-47-18`: GOAL_FULFILLED, 23/23, 9 cycles; the closure's test run is an attempt in the project journal and passed.
- 2026-12-23: step 3, the compile check, on the contract (`0dbce9d2`, version 4), so all four checks are. **A failed
  compile answers with the tool's whole output beside the reason** (the user: "Yes, please"; the other way, errors as
  structured entries, would rewrite every repair rule): the repairs, the classifier and the prompts parse it. Two
  checks, with and without the tests. A check stopped at its time limit is told from one not made. `TreeCompiler`
  asks for the compile probe (a look, each pass of the fix chain included) and for the merge (the staged merge and its
  structural repair: attempts). Field run `2026-12-23_12-20-32`: GOAL_FULFILLED, 23/23, 19 cycles, 20 min; fix chains
  repaired from the new answer, every merge build is an attempt.
  Not on the contract: the builds of `StagedLineageRepair`, `DerivedTests`, `CapabilityCertifier` and the cold read's
  adapters.
- 2026-12-23: a verifier withdrawn in the journal pauses the run at the end of the cycle (`verifier-withdrawn`,
  `1a6ab767`; suite 5,167), instead of leaving every merge for a retry. `StopPolicy` reads the journal each time, so the run
  goes on once it is lifted; the closure's own mark, kept until new input came, would have stopped it again every cycle. An
  operator could withdraw a built-in capability but not put it back (its jar was looked for); now they can. Tried on a
  scratch project: withdrawn, paused within the cycle, put back, resumed, the next change merged.
- 2026-12-23: step 3, criteria judgement, on its contract (`b205711d`; C1-C4 as recommended). `BuiltInCriteriaJudge` holds
  the prompts, the fitting and the parsing; `CriteriaVerificationService` is the host. Old and new compared on the
  recorded trees with scripted replies: 1,581 prompts, 157 judgements in several prompts, text and verdicts the same. A
  criterion left out of a reply is asked once more, then not judged; a subgoal with one not judged is answered only when
  another is not met, because callers read an answer without a "not met" as all met. A judge withdrawn in the journal pauses
  the run (`criteria-judge-withdrawn`). Suite 5,173 (two stubs corrected after it, their classes rerun). Field run
  `2026-12-23_14-32-39`: GOAL_FULFILLED, 23/23, 11 cycles; 8 judgements a goal could close on, all attempts, no criterion
  left out of a reply.
- 2026-12-23: the refused proposals (`CANDIDATE_UNMATCHED`) explained; the scope review contract drafted for review.
- 2026-12-23: S1 built (`2e15e0f5`, suite 5,175). Field run `2026-12-23_17-04-41`: GOAL_FULFILLED, 23/23, 6 cycles; the planner
  did not move on while a proposal waited, so the case itself is shown by tests only.
- 2026-12-23: step 3, scope review, on its contract (`5c9ab1b8`): `BuiltInScopeReviewer`, the guard as the host. The 68 distinct
  prompts recorded today come out word for word the same. Suite 5,175, one failure (a document named the replaced class),
  corrected and that check rerun. Field run `2026-12-23_17-19-34`: GOAL_FULFILLED, 23/23, 11 cycles; 9 reviews, all attempts,
  all "within"; again the planner did not move on while a proposal waited.
- 2026-12-23: the goal equivalence contract drafted; the user accepted G1-G4, so investigation comes first. Its contract
  drafted for review.
- 2026-12-23: step 3, investigation, on its contract (`cbf676cc`, suite 5,176): `BuiltInInvestigator`, `LogInvestigator` as the
  host, `FileSearch` apart from both. 1,035 replayed conversations, 620 with an objection, are message for message the same.
  Then I3 (`452d9fc3`, suite 5,177): the files a question names are given as they are.
  Field run `2026-12-23_19-28-08`: two file questions, one probe and about 2 seconds each; halted at 11/23 on T1-IF, which is not
  from this step. A fulfilled run on this build is owed.
- 2026-12-23: step 3, goal equivalence, on its contract (`212cb8fe`, suite 5,181): `BuiltInGoalEquivalence`, `GoalAdoptionService`
  as the host of both places; `InputComparison.sameGoal` is gone. Old and new compared on recorded goals with scripted
  replies: 498 prompts and every outcome the same, six confirmed matches among them. An empty purpose is still a
  comparison between two projects; only none at all means one plan. The confidence number is out of the fold's reason and
  its event. Field run `2026-12-23_21-12-48`: GOAL_FULFILLED, 23/23, 10 cycles; the capability is registered, certified and
  promoted in the journal, but no goals were compared. The run also serves as the fulfilled run owed for investigation.
- 2026-12-24: the derived-test contracts drafted for review (W1-W5).
- 2026-12-24: step 3, derived tests, on three contracts (`3010e5dc`, suite 5,184): `BuiltInTestWriter`, `BuiltInTrialImplementer`,
  `BuiltInTestReviewer`; `DerivedTests` as the host, `BuildBench` apart. Old and new compared on three recorded cases with
  scripted replies: 897 prompts, every test kept or dropped and every review the same. A failed model call records nothing,
  as before; a withdrawn writer or implementer pauses the run (`derived-tests-withdrawn`) and the writing goes on once it is
  allowed. A test placed outside `src/test/` is recorded with its text and the path it named.
  Field run `2026-12-24_01-59-52` (receiver-questions-withheld): GOAL_FULFILLED, 16/16, 16 cycles; 37 minutes of writing, 37 of
  40 tests kept, all six requirements answered. Attempts: 11 trial implementations and 5 of the 6 claims; the first claims are
  asked before the project journal is open, left so (one look of a new goal's; a fix would reorder the start).
  For W5: a repaired implementation recovered three tests here, so 3 of 14 runs.
- 2026-12-24: the user keeps the repaired implementations (W5). The criteria grounding contract drafted for review (R1-R6); found
  with it: an import's own requirements are judged before it counts as part of the specification.
- 2026-12-24: step 3, criteria grounding, on its contract (`8a2d60b6`, suite 5,189): `BuiltInCriteriaGrounder`,
  `CriteriaGroundingService` as the host. Old and new compared on the goals stored under `data/` with scripted replies: 690
  prompts the same; the answers the same except where a call fails: answers remembered for the goal's other criteria are
  now kept. R1 is T1-IJ (`51de1f08`). Field run `2026-12-24_09-34-56`: GOAL_FULFILLED, 23/23, 19 cycles; 11 requests, all
  attempts. The remaining small capabilities follow as plain moves, without a draft each (the user).
- 2026-12-24: step 3 as plain moves: specification reading (`a61b82b7`: `BuiltInSpecificationReader`, `SeedObligationsGenerator` as
  the host; withdrawn or failing, no file is written and the derived split stands), diagnosis and coverage review
  (`8ad45a2c`: `BuiltInDiagnostician` names the commands, `TerminalAgent` runs them in the read-only copy;
  `BuiltInCoverageReviewer`, `CoverageRetrospectiveService` as the host). Suite 5,192. Old and new compared with scripted
  replies: 553, 72 and 383 prompts, results the same. Live: a scratch project's seed read into 30 obligations and the run
  fulfilled; diagnosis 4 of 6 archived questions, as first measured. A new goal's first reading comes before the project
  journal is open, like its first claims, and is not recorded.
- 2026-12-24: step 3 done. Input comparison on two contracts (`084defec`, suite 5,194): `BuiltInInputComparison` answers ten
  questions, each a type of request with its own type of answer, `InputComparison` is the host; `BuiltInStillDone` answers the
  closure's question whether a removed type's work is still done, `StillDoneCheck` is the host. The ten are looks, the
  closure's is an attempt. Old and new compared with scripted replies: 4,576 prompts, all answers the same. Live: a project
  brought into a scratch project; the conflict between "no HTTP" and a REST API found, four options offered. That run
  paused itself on a defect the loop had made in another endpoint. Nineteen capabilities are registered.
- 2026-12-24: steps 4 and 5 done (`0be3732b`), every acceptance test holds; the ticket has the evidence line by line. The role
  classes became the coordinators of the inventory. No wrapper of these moves is left. Isolation mode and required evidence in
  the descriptor stay with T4-MM and T4-MG.
