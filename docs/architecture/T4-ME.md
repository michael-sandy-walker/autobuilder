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
  adapters. **Open:** with the verifier withdrawn in the journal a merge is left for retry with the reason in the log
  only; the closure already pauses the run and says why.
