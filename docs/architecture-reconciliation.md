# Architecture reconciliation (T4-MR)

Started 2026-12-15 at `10c40770` (branch `kernel-model`). This document compares three things:

1. **Intended:** the [architecture proposal](Autobuilder-Future-Proof-Architecture.md) (sections 2-9 and 12) and the
   [2026-12-15 review](kernel-model-architecture-review-2026-12-15.md), which the user made authoritative.
2. **Implemented:** what the code at HEAD does, traced for this document. The evidence is the file and line or the
   measurement named in each row.
3. **Remaining:** the gap, the ticket that owns it, and that ticket's DoD for it.

It is a map, not a status board. Status lives in the roadmap's "Modular architecture refactoring" track. When
a gap closes, its owning ticket records the evidence; this document gets a dated line in the row, not a rewrite.

## 1. Requirements

Each requirement is quoted or condensed from the proposal (P) or the review (R).

| # | Requirement | Source |
|---|---|---|
| R1 | The kernel knows goals, proposed changes, evidence, accepted and rejected transitions, available capabilities, permitted operations and how decisions are recorded; it knows no technology (Java, Maven, Git, Neo4j, LLM). | P2, R risk 4 |
| R2 | The kernel is the sole owner of every authoritative state transition. For each one: who proposes, validates, authorizes and commits it, who owns the result, what is only a projection, and whether anything can bypass the kernel. Proven by negative tests. | R 2.A |
| R3 | Capabilities, not agents, are the primitives. Each has a versioned contract independent of its implementation (purpose, I/O schema, authority, resources, version, evidence, verification, lifecycle). The engine works only with capability contracts. Every capability has at least one substitute shown working. | P3, R 2.B, 3.C |
| R4 | Orchestration strategies are interchangeable: the engine does not know a strategy's reasoning; two materially different strategies run on the same engine and authority checks. | P6, R 2.C |
| R5 | Artifacts are typed, with identity, version and provenance; a second, materially different type goes through creation, modification, verification, acceptance, publication, versioning and rollback with no type-specific kernel logic. | P4, R 2.D, 3.D |
| R6 | `JournalAcceptance` builds a `KernelSubmissionService` per submission with an empty `RegisteredPolicyEngine` and hands `AcceptMutationHandler` an evaluator of its own: `LegacyMutationEvidence.evaluate` requires a compiled probe, refuses on a defect-finding heuristic, and replays `HeuristicNegotiator.mutationStateFromOpinions` over the recorded opinions (or accepts on a better test delta or a supporting gate). So the kernel does re-derive acceptance from recorded evidence -- but the rule is supplied by the caller on each call, lives in an adapter named legacy and in `analysis`, and is not a registered kernel policy. *(Corrected 2026-12-15: the first version said the kernel accepts whatever verdict is submitted; it does not.)* | The acceptance rule is caller-supplied, not kernel-owned: a different caller could pass a weaker evaluator. Evaluator, verifier, integrator and publisher contracts are not separately replaceable. | **T4-MG (reopen)** |
| R7 | Control plane and execution plane are separate: the execution plane receives an authorized request and returns a result; providers run isolated (`isolation: sandbox`) with enforced permissions, resource limits and real cancellation. | P5, P3 contract example, P11 phase 06, R 3.F |
| R8 | Knowledge and evidence are first class: observed facts, generated hypotheses and accepted conclusions are told apart, with provenance, validity, trust and supersession. A model's claim does not gain the authority of a test result. | P7, R 3.E |
| R9 | Physical modular monolith: Maven multi-module (or equivalent), boundaries enforced by the build; the kernel does not depend on adapters; capabilities do not mutate authoritative state; strategies do not bypass policy; the Observatory is no competing source of truth. | P9, R 3.A |
| R10 | Application services have one owner per responsibility; no competing ownership; no facades that only delegate. | R 3.B, 5, risk 1 |
| R11 | Every compatibility adapter has a purpose, a contract, a removal condition and a test that it is no competing authority. | R risk 2 |
| R12 | Self-development levels do not share unrestricted modification authority; level 2 (capabilities) has contract tests and controlled promotion, in the loop for self-built providers; level 3 (architecture) has independent verification, authorization and rollback, and cannot change the rules by which its own changes are accepted. | P8, R 8 |
| R13 | Fitness functions are executable: module dependency, capability contract, historical replay, event replay, provider substitution, permission isolation, performance, version compatibility. | P12, R 4 |
| R14 | Persistence scales with history: the journal's append and refresh costs do not grow with its length. | R 4 |

## 2. Implemented at HEAD, gap and owner

| # | Implemented (evidence at `10c40770`) | Gap | Owner |
|---|---|---|---|
| R1 | `KernelIsolatedCompileTest` compiles `kernel/` against the JDK alone; 215 files, 5,806 lines. Commands, handlers, invariants, policies, reducer, envelopes. | Holds. Keep as a standing check. | T4-MS |
| R2 | See section 3, the authority audit. Publication, capability governance, attempts and goal lifecycle commit through `KernelSubmissionService`. Seven direct `appendAtomically` calls outside the kernel (`KernelProjectJournal:106`, `JournalAcceptance:154`, `JournalContributors:212`, `JournalCandidateCapabilities:666`, `ProjectKernel:71,86`, `KernelArtifactPublisher:507`) are host provisioning and recorded observations (T4-MM slice 3). | Goal state can be changed outside the kernel (section 3, rows A and B); the acceptance decision is made outside it (row D). No negative tests exist for any row. | T4-MD, T4-MG, T4-MR |
| R3 | Contracts in `capability/api`: `CandidateCapability`, `PlanningCapability`, `EvaluationCapability`, `MergeCapability`, `InterpretationCapability`, plus `Capability`, `ExecutionContext`, `ResourceBudget`. One built-in provider each (`agent/*/BuiltIn*`); evolution has a second (`ReasoningEvolution`). The engine (`core/engine/ExecutionEngine`, 62 lines) dispatches `run.ExecutionAgent` roles over the shared `CycleContextData`; the four `roles/*Agent` (4,008 lines) call the capability contracts inside. | The engine works with agents and the shared context, not capability contracts. No catalogue; no inventory classifying operations (verification gates, adoption, coverage, investigation, heuristics are not capabilities). Substitution shown for evolution only. | T4-ME |
| R4 | `ExecutionStrategy` (one method), `AdaptiveExecutionStrategy` (356 lines), `autobuilder.engine.strategy: adaptive`. The second strategy is a listed-order test strategy. Stagnation breaker in `AutobuilderService`, `TuningParameterStore` an optional input. | No second real strategy. | T4-MF |
| R5 | One type, `autobuilder/project-file/1`; `KernelEventReducer.importLegacyState` hard-codes it; build-file repairs route through `StagedPomRepair`. | No second type; publisher, verifier and integrator are tree- and build-specific. | T4-MQ |
| R6 | `AcceptMutationHandler` checks the mutation is PROPOSED, its goal active, and the invariant evaluator; it accepts whatever verdict the application submits. The verdict itself is the weighted vote in `analysis/heuristic/HeuristicNegotiator` over the model's score, made in the application and submitted by `JournalAcceptance`. | The acceptance policy is outside the kernel: the kernel records acceptance, it does not decide it. Found in this reconciliation; not in the review's list. | **T4-MG (reopen)** |
| R7 | Attempts are journaled with deadline, scope and typed result; `TIMED_OUT`/`CANCELLED` recorded (T4-MM). Providers run in-process; jar providers in a `URLClassLoader` with a restricted parent (a separation, not a sandbox, per T4-MO slice 1); `CandidateCapability.Request.projectDirectory` is read-only by documentation; cancellation is thread interruption. | No isolation, no enforced permissions, no terminating cancel. | T4-MM |
| R8 | `docs/knowledge-consumers.md` maps every view the cycle consults; graph reads are `@HistoryRead`-declared and lineage-filtered; investigations name the tree they read; evidence carries `evaluatedVersions`. | No trust classification, validity or supersession model; prompts do not label trust (T2-FU). | T4-MK |
| R9 | One Maven module. `LayerDependencyTest` forbids every upward edge among the top-level packages (27 layers) and counts references by name anywhere in a file, fully qualified ones included (the review's "imports only" holds for `KernelBoundaryTest`, not for this test). `KernelBoundaryTest` checks imports only. | No build-enforced modules or module APIs; `KernelBoundaryTest` can be bypassed by a fully qualified name. | T4-MN |
| R10 | `GoalPlannerService` 4,598 lines, 26 `@Autowired(required = false)`; `AutobuilderService` 2,412 lines, 71 field declarations; `AutobuilderController` 1,140 lines, 53 endpoints. | Competing and concentrated ownership. | T4-MD, T4-MC, T4-ML |
| R11 | T4-MN step 4 lists kept compatibility paths with reasons. Dead code found here: `build/MergeRollbackService.publishVerified` has no caller (the live-tree publication it served is gone). | No register with removal conditions or no-authority tests. | T4-MT |
| R12 | Capability registration, independent certification, separate promotion, suspension, revocation are kernel commands (T4-KL, T4-MO). Promotion is the operator's. Autobuilder also writes its own roadmap and decisions directly (`core/roadmap/RoadmapWriter`, `core/propose/*`, `core/carry/*`; T4-EZ), reviewed after the fact. | No in-loop promoter; the loop does not build providers; architecture-contract changes ungoverned. The roadmap writes are a change to Autobuilder's own development plan that passes no kernel: see open question Q1. | T4-MO, T4-FN, T3-CH, T4-MP |
| R13 | Present: package dependency (`LayerDependencyTest`), kernel isolation, event replay (`ProjectKernelTest`, T4-MA drivers), historical replay for certification (`CandidateTasks`, T4-MO), performance baseline (T4-MA replay and cycle timings). | Missing: capability contract and substitution tests beyond evolution, permission isolation tests, version compatibility tests for contracts. | T4-MS |
| R14 | `FileEventJournal` rewrites the JSON array on every append under a static lock; `ProjectKernel` hashes the bytes to detect a stale view. | Not measured at length. | T4-MU |

## 3. Authority audit

One row per authoritative state. "Bypass" means: can a component change the state, or the state the
application acts on, without a kernel decision?

| Row | State | Proposes | Validates / authorizes / commits | Owner of the result | Projections | Bypass at HEAD |
|---|---|---|---|---|---|---|
| A | Goal definition and criteria | Planner (`GoalPlannerService`, `SubgoalAdoption`, `WorkItemIntake`, `ClosureClaims`, `GoalConsolidationService`), goal explorer | Kernel, through `GoalLifecycleCommands.define` from `GoalPlannerService.admitDefinitionChange` | Journal | Planner's `GoalEntity` tree, `meta/GoalStack.json`, Neo4j goal nodes | **Yes, by construction.** Callers write the entity first and admit afterwards, undoing on refusal (e.g. `WorkItemIntake.reopenForGateObservation`: `g.setDescription(...)` then `admitDefinitionChange`). The order is write-then-ask, not propose-then-apply; a writer that forgets to admit changes the planner's working state silently. |
| B | Goal status (fulfil, dispose, reopen, subsume, give up) | Planner, root closure (`RootClosure`), closure gates | Kernel: `GoalCommandHandlers.dispose` / `fulfill` against `GoalLifecycle`; projected back by `GoalEntityMapping.applyPublishedGoalStatus` | Journal | As row A, plus `GoalTransitionLog` | **Possible, not observed.** `run/goal/GoalEntity.setStatus` is public and `GoalEntity` is held by 63 files in 11 packages; the planner decides from the entity's status. Live `setStatus` writers at HEAD: the projection (`GoalEntityMapping:215`), new-goal creation (`GoalPlannerService:2136`, before `define`), the rewind restore after the journal (`GoalPlannerService:3730`), a copy (`SymbolGroundingService:412`). A restart reapplies the journal, so a bypass lasts until then. |
| C | Current subgoal pointer, signals, windows, stop state | Strategy and run coordination | Orchestration (by design, refactoring plan "Dependency and state rules") | `GoalStack.json`, cycle context | -- | Not a kernel state by design. |
| D | Mutation acceptance | Evolution provider proposes (`CandidateCapability`); evaluator and heuristics record opinions | Kernel `AcceptMutationHandler`, with the rule passed in by `JournalAcceptance` (`LegacyMutationEvidence.evaluate`, replaying `HeuristicNegotiator`'s vote over the recorded opinions) | Journal | `MutationAcceptanceState` on the cycle context (named in 33 production files), `mutations/<cycle>/meta.json` | **The rule is the caller's:** each submission builds its own `KernelSubmissionService` with its own evaluator and an empty policy engine; nothing in the kernel fixes which rule applies (R6). *(Corrected 2026-12-15.)* |
| E | Published project tree (`output/`) | Merge, staged repairs, import, checkpoint restore | Kernel `BeginIntegration` / `VerifyIntegration` through `KernelArtifactPublisher`; written only by `FencedTreePublisher` | Journal plus content store | The tree on disk | **One found and fixed (2026-12-15):** `DerivedTests.acceptOnProjectCode` (T1-GG) wrote the dropped tests into `output/`, ran Maven there and deleted them afterwards -- a crash in between left unpublished files in the published tree; it now runs in a `CompileProbeWorkspace` copy. The other 29 classes that write files and name the tree were read: staged trees, disposable copies, `meta/` records, bootstrap before a journal exists, or the reset that deletes the journal too (`PublishedTreeWritersTest` lists each with where it writes). Left for T4-MT: `MergeRollbackService.publishVerified` (no caller) and `RewindService.restoreTree` (the direct swap, used only without a journal, which every opened project now has). In-process code could still write the tree through `java.nio` (row G). |
| F | Capability registry (register, certify, promote, suspend, revoke) | Operator (`/proposals`), `CapabilityCertifier` | Kernel capability handlers with independence rules | Journal | Provider selection in `JournalCandidateCapabilities` | None at the command level. |
| G | Capability attempts and their writes | Engine, through `JournalCandidateCapabilities.start` | Kernel `ProposeMutationHandler` (grant, scope, base, one proposal) | Journal | -- | **Yes, at the process level:** an in-process provider can touch any file or object in the JVM; the grant is enforced on what it submits, not on what it does (R7). |
| H | Checkpoint restore | Operator, automatic rewind | Kernel through `KernelArtifactPublisher.publishRestore` and `GoalLifecycleCommands.restoreStatusesTo` (T4-KO) | Journal | Planner tree, graph | None found. |
| I | Knowledge: graph history, input ledger (`PurposeService`), adoption manifest, protected-path baselines, run identity | Their services | None: host-owned files and graph | Each service | Prompts | Not kernel state; no provenance or trust model (R8). |
| J | Autobuilder's own roadmap, decisions and proposals | Autobuilder's outer loop (T4-EZ: `ProposeStep`, `TicketActions`, `CarrySelection`) | None: written directly, reviewed after the fact (M-H) | `.claude-memory/roadmap.md`, `decisions.ndjson` | Observatory | Outside the kernel by decision (Q1, 2026-12-15). |

## 3a. Ownership map of the concentrated services

What each service holds today, grouped by responsibility, and the owner the requirements give it. "Competing"
marks a responsibility another owner also holds. Read at `38512156`; method names and lines are entry points, not
a complete list.

### `core/service/AutobuilderService` (2,412 lines)

| Responsibility held | Entry points | Target owner | Ticket |
|---|---|---|---|
| Run lock and ordered operator requests | `lockForCommand`, `atCycleBoundary`, `runExclusively`, `injectRequest`, `injectWindow`, `pause`, `setOperatorSwitch`, `removeSignal`, `clearHaltSignals`, `userPaused` | Run coordinator | T4-MC |
| Project lifecycle: start, continue, journal open and recovery, bootstrap, reset, inherited-tree repair, root goal | `init`, `startNow`, `performStart` (919), `continueProject`, `openProjectJournal`, `recoverJournal`, `bootstrapOnce`, `forceReset`, `repairInheritedTree`, `setRootGoal`, `awaitingGoal`, `held` | Project lifecycle service | T4-MC |
| Driving a cycle and deciding when the run stops | `runAutobuilderCycle`, `runRequestedCycle`, `runAutobuilderCycleLocked` (1119-1740, 620 lines: LLM breaker suspension, build-blocked deadlock breaker, planner-truncation backstop, unanswerable-requirement and unresolved-refusal pauses, convergence brake, consolidation, checkpoint, mid-run preserve, pause handling) | Cycle coordinator (sequencing); a stop policy owned by the strategy side (the breakers and brakes are decisions, not sequencing) | T4-MC, T4-MF |
| **Goal decisions (competing with the planner)** | `promoteOnNoDiffOrRefuse` (1969), `escalateNoDiffDisagreement` (2068), `whyRefuseNoDiffPromotion`, `bankVerifiedCriteria` (516), `trackScorePlateau`, `adoptedAndUnchanged`, `triggerCoverageReview` | Planning capability / completion evaluator proposes; kernel commits | T4-MD |
| Rewind and preservation policy | `rewindIfGrinding`, `rewindBeforeHalting`, `attemptRewind`, `rewindAsOperator`, `requestOperatorRewind`, `finishInterruptedRestore`, `performQueuedOperatorRewind`, `settleAfterRewind`, `dueForMidRunPreserve` | Recovery coordinator; the "grinding" judgment is a strategy decision | T4-MC, T4-MF |
| Project inputs and conflicts | `bringInput`, `takeStatedInput`, `cancelInput`, `decideConflict` (x4), `reopenConflict`, `keepInput` | Input application service | T4-ML |
| Checkpointed orchestration state | `stateKey`, `captureState`, `restoreState`, `Snapshot` | Run coordinator | T4-MC |
| Read models for the controller | `getContext`, `haltReason`, `isPaused`, `isCycleInProgress` | Projections | T4-ML |

### `goal/GoalPlannerService` (4,598 lines, 26 optional collaborators)

| Responsibility held | Entry points | Target owner | Ticket |
|---|---|---|---|
| Goal tree and lifecycle working state (entities, pointer, admission of changes) | `addSubGoal`, `addSubGoalsBatch`, `activateSubGoal`, `reactivateGoal`, `setAcceptanceCriteria` (2352), `updateDescription`, `admitDefinitionChange`, `recordGoalDisposition`, `withdrawGoals`, `rescopeResidueSubGoal`, `divideExhaustedSubGoal`, `pruneCompletedBranches` | Kernel commits; the planner proposes (row A: today write-then-admit) | T4-MD |
| Pointer and promotion | `getCurrentSubGoal` (which can close the root, `refactoring_notes.md`), `setCurrentSubGoal`, `promoteCurrentSubGoal` (1840), `promoteSatisfiedLeaves` (1128), `repairCurrentSubGoalIfStale` | Strategy / orchestration (selection); closure to the kernel | T4-MD |
| Closure judgment | `autoCompleteRootIfSatisfied` (4205), `verifyAndPromoteBeforePause` (3943), `areCriteriaCumulativelySatisfied`, `allCriteriaDefinedAndBanked`, `fulfilledInsteadOfPruned`, `unanswerableAtClosure`, `RootClosure` | Completion evaluator recommends; kernel authorizes | T4-MD |
| Criteria interpretation and banks | `getCriteriaPassStatus`, `saveCriteriaPassStatus`, `countUnmetCriteria`, `reconcileCriteriaAgainstStructure`, `getCriteriaFailStreak`, `addMetCriteria` | Evaluation / verification capability; evidence in the knowledge model | T4-MD, T4-MK |
| Requirements from the seed and specification | `specification`, `writtenRequirementLines`, `statedRules`, `requirementsWorthObserving`, `specDerivedRequirements`, `specBoundBehaviouralCriteria`, `seedIsEarned` | Knowledge / input service | T4-MD, T4-MK |
| Work injection from gates and observations | `injectObservedBehaviouralDefect` (x3), `requireEntryPointNow`, `landIntent`, `addLandedGoal`, `addDecidedWork`, `addEarnedGoal`, `triggerManualCoverageReview` | Planning capability proposes | T4-MD |
| Per-goal working metadata | `saveGoalMetadata`, `get/set/incrementGoalMetadata*`, `incrementGoalMergeCount`, `recordMergedFiles`, `countReproposal`, `setUndefinedSymbols` | Run-scoped working state (T4-MJ left it in the planner) | T4-MD |
| Planning bookkeeping | `beginPlanningRun`, `beginPlanning`, `endPlanning`, `markPlannedOnce`, `setPlanRationale`, `sanitizeProposedSubGoals`, `saveSubgoalRequests` | Planning capability | T4-MD |
| Projections and persistence | `getAllGoals`, `getSubGoals`, `getRemainingGoals`, `getCompletedGoals`, `logGoalTree`, `assertGoalTreeIntegrity`, `migrateToGraph` (3599), GoalStack writes | Read-model projection | T4-MD |
| Cycle coupling | `setCurrentCycleContext` (496), `outputNow` | None: a planner reading the cycle context is the whole-context handoff T4-ME removed elsewhere | T4-MD |

### `controller/AutobuilderController` (split 2026-12-23, T4-ML)

It served 52 endpoints in nine unrelated groups over 23 collaborators. Each group has a controller of its own now that
only translates HTTP; the paths are unchanged. `ControllerSurfaceTest` holds the endpoint list and which services each
controller may use.

| Endpoint group | Controller | Service |
|---|---|---|
| Run control: `/start`, `/goal`, `/bootstrap`, `/cycle`, `/evolve`, `/reset`, `/pause`, `/resume`, `/signals/{name}` (2), `/coverage-review` | `RunController` | `RunCoordinator`; `RunReadout` for the status two of them answer with |
| Status: `/status`, `/start-state`, `/targets`, `/live`, `/live/events`, `/usage` | `StatusController` | `RunReadout` |
| Checkpoints and rewind: `/checkpoints`, `/rewind` | `RecoveryController` | `RestorePoints`, `RunCoordinator` |
| Project inputs and conflicts: `/inputs` and its sub-paths | `InputController` | `InputService` |
| Capability imports: `/capability-imports` and its sub-paths | `CapabilityImportController` | `CapabilityImportService`; `InputService` for the import itself |
| Merge sessions and matching: `/merge-sessions` and its sub-paths, `/match-projects` | `IntegrationController` | `MergeSessionService`, `ProjectMatchService` |
| Project understanding: `/cold-read`, `/reverse-engineering` and its sub-paths | `UnderstandingController` | `UnderstandingService` |
| Project services: `/services` (2) | `ServicesController` | `UnderstandingService` |
| Autobuilder's own proposals: `/propose`, `/propose/reviews` | `ProposalController` | `ProposeStep` |

## 3b. Ownership contracts of the application services

What each service alone writes, what it only reads, and what it asks others to do (T4-ML). The same words stand in each
class comment. `OwnershipContractsTest` reads this table: every service a controller uses is in it, no state is owned
twice, and each class comment states its contract.

| Service | Owns | Reads | Commands |
|---|---|---|---|
| `RunCoordinator` | the run lock; the cycle context carried between cycles; the pause episode; the queue of operator requests | how the run began, the checkpoints | cycles, rewinds, the root goal, the coverage review; the stop counters at a reset |
| `ProjectLifecycle` | how this run began: held, waiting for a goal, first cycle owed | the start mode, the targets on disk, the checkpoints | the root goal, the reset on disk, opening and recovering the journal |
| `RecoveryCoordinator` | the count of merged cycles since the last preserve | the stop policy, the restorable points | a rewind, a preserve of the best tree |
| `InputService` | nothing | the imports, their progress and open conflicts | bringing in, stating, keeping, cancelling and deciding inputs, each under the run lock |
| `RunReadout` | nothing | the run's context, the journal's revision, the start mode, the targets, model usage, events | nothing |
| `RestorePoints` | nothing | the restorable points and where the loop stands | nothing |
| `CheckpointService` | the points under checkpoints/; the position the loop stands at | the output tree, the goal transitions, every state holder | nothing |
| `RewindService` | the mark of a restore under way (meta/restore-in-progress.json) | the points under checkpoints/ and their archive | the restore of the tree, the goals and every state holder |
| `ProjectInputService` | the imports' records under meta/inputs/<id>/; the progress of the input under way | the project's goals, criteria and tree; the source project | landing an import, taking it back out, deciding its conflicts |
| `StatedInputService` | the checked lines of a stated input (stated.json) | the project's code, through reverse engineering | the goals a stated input becomes |
| `CapabilityImportService` | the selections under meta/capability-imports/; what came from which capability (capabilities.json of an import) | the source project's code | nothing: `InputService` brings the chosen part in |
| `ProjectMatchService` | the match list written where the caller asks | both projects | nothing in either project |
| `MergeSessionService` | the merge sessions | both projects, a match list | the child project an integration makes |
| `UnderstandingService` | nothing | the project's files | the reverse-engineering job and the recorded answer about services; the release of a loop that waits for its goal |
| `ReverseEngineeringJob` | the job under way and the seed waiting to be confirmed | the project's code | the goals of a confirmed seed |
| `ProjectServices` | the recorded answer about services (meta/services.json) | nothing else | nothing |
| `ProposeStep` | the proposals under meta/propose/; the decision record (meta/decisions.ndjson) | the run's logs and records, Autobuilder's roadmap and sources | a ticket in Autobuilder's roadmap, for a draft the check kept |

## 4. Negative tests to write

Each row with a bypass gets a test that the bypass is refused. A test that would fail today is written with the fix
in the owning ticket, not before it as a disabled test.

| Row | Test | Passes today? | Where |
|---|---|---|---|
| A | A definition change that is not admitted is not visible to the planner's decisions | No | T4-MD |
| B | Setting a goal's status outside the kernel is impossible (no public setter) or is overwritten before any decision reads it | No | T4-MD |
| B | A goal marked COMPLETED only in `GoalStack.json` is ACTIVE after a restart, the journal holds no fulfilment, and the record is rewritten: `ProjectKernelTest.aGoalClosedOnlyInGoalStackIsOpenAgainAfterARestart`. The Neo4j goal node is read only when `GoalStack.json` is gone (CLAUDE.md, goal system); the same recovery applies | Yes | T4-MR, done |
| D | An acceptance submitted with a weaker caller-supplied rule is still refused when the recorded evidence does not meet the kernel's registered acceptance policy | No (the rule is the caller's) | T4-MG |
| E | No production class outside `FencedTreePublisher` writes the published tree: `PublishedTreeWritersTest` (every class that writes files and names the tree is listed with where it writes; a new one fails until classified) and `DerivedTestsTest.aDroppedTestOfAnOpenRequirementPassingOnTheProjectsOwnCodeIsAccepted` (runs on a copy; fails on the old code) | Yes | T4-MR, done |
| G | A provider that writes outside its grant, opens the network or outlives its deadline is stopped | No | T4-MM |
| F | Promotion by the certifier or proposer is refused | Yes (`CapabilityLifecycleCommandsTest`) | -- |

## 5. Open questions for the user

- **Q1.** Autobuilder files and changes tickets in its own roadmap directly (T4-EZ, decided 2026-11-21: "Autobuilder
  decides for itself ... a Claude session reviews after the fact"). Under R12 this is a change to its own development
  process that no kernel governs. Should it become a governed change (journaled, reviewable, revertible: T4-MP's
  lifecycle), or does the after-the-fact review stay the governance?
- **Q1 decided 2026-12-15 (the user: "Yes, keep it as recommended"):** the after-the-fact review stays the governance of
  Autobuilder's roadmap writes. A ticket is a plan, not an acceptance rule; every write is appended to
  `decisions.ndjson`, reviewed (M-H) and in git. A ticket that would change an acceptance rule goes through T4-MP's
  lifecycle once that exists. Row J stays outside the kernel by decision.

## 6. Corrections to the review's facts

Kept so later readers do not re-derive them; they do not change the review's conclusions.

- `LayerDependencyTest` counts fully qualified references, not only imports. The imports-only gap is `KernelBoundaryTest`'s.
- The 32 skipped tests are conditional skips (`assumeTrue`/`assumeThat`, `@EnabledIfSystemProperty`, `@EnabledIfEnvironmentVariable`); no test is `@Disabled`.
- The code head the review names (`3d695055`) was not the branch head on 2026-12-15 (`06749768`).
