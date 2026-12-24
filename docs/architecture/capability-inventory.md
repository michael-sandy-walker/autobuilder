# Capability inventory (T4-ME step 1)

Written 2026-12-22 at `592536cf`; reviewed the same day, every recommendation accepted by the user ([T4-ME](T4-ME.md),
decision D2). It classifies
every agent and specialised operation as one of five things: capability, strategy, coordinator, host service, or
infrastructure. The questions asked and their recommendations are at the end.

**How it was made.** Every place in `src/main` that asks a model was listed (the callers of `ModelPort.ask`,
`LLMAgentProtocolInvoker` and `LogInvestigator.investigate`), with its callers. The four role classes, `CycleExecutor`,
the gates, the repairs and the detectors were classified from their fields, method lists and class comments, not from
a full read of every line. Call rates come from the behaviour logs of the 34 runs of 2026-12-10 to 2026-12-22 with at
least five cycles (520 cycles), all of one project copy. A call made inside another labelled call is counted under the
outer label, so a low or missing count is not proof that something never runs.

## The rule

An operation is a **capability** when all three hold:

1. Its answer is a judgement or a product, not something a fixed rule computes from the input.
2. Another implementation could answer differently and still be right.
3. The host can check, weigh or refuse the answer.

Verification is the one addition. Its answer is measured, not judged, but what has to be run differs per kind of
project, so it must be replaceable too (already decided in T4-ME and T4-MG).

What is not a capability:

- **Strategy:** decides what happens next, or whether the run goes on.
- **Coordinator:** carries out a sequence, asks capabilities, applies what they answer.
- **Host service:** something a capability or coordinator uses, with no opinion of its own.
- **Infrastructure:** a deterministic operation. Replacing it would only be writing it again.

A model call that is only the last resort behind a deterministic path belongs to that path; it is not a capability of
its own.

## The catalogue since T4-ME (2026-12-24)

What the journal holds as Autobuilder's own when a project is opened. `CapabilityCatalogueTest` keeps this table true. The
sections below are the survey of 2026-12-22 that led here, with the names of that day.

| In the journal | Contract | Built-in | Asked by |
|---|---|---|---|
| `planner` | `PlanningCapability` | `BuiltInPlanner` | `PlannerHost`, for `PlanningCoordinator` |
| `evolution` | `CandidateCapability` | `BuiltInEvolution` | `CandidateCoordinator`, through the journal's provider path |
| `evaluation` | `EvaluationCapability` | `BuiltInEvaluator` | `EvaluationHost`, for `EvaluationCoordinator` |
| `merge` | `MergeCapability` | `BuiltInMerger` | `MergeHost`, for `IntegrationCoordinator` |
| `interpretation` | `InterpretationCapability` | `BuiltInInterpreter` | `InterpretationHost` |
| `verification` | `VerificationCapability` | `BuiltInVerifier` | `TreeCompiler`, `PackageGate`, `TestRunGate`, `BootGate` |
| `criteria-judgement` | `CriteriaJudgementCapability` | `BuiltInCriteriaJudge` | `CriteriaVerificationService` |
| `criteria-grounding` | `CriteriaGroundingCapability` | `BuiltInCriteriaGrounder` | `CriteriaGroundingService` |
| `scope-review` | `ScopeReviewCapability` | `BuiltInScopeReviewer` | `DefaultSubgoalScopeGuard` |
| `goal-equivalence` | `GoalEquivalenceCapability` | `BuiltInGoalEquivalence` | `GoalAdoptionService` |
| `investigation` | `InvestigationCapability` | `BuiltInInvestigator` | `LogInvestigator` |
| `diagnosis` | `DiagnosisCapability` | `BuiltInDiagnostician` | `TerminalAgent` |
| `test-writing` | `TestWritingCapability` | `BuiltInTestWriter` | `DerivedTests` |
| `trial-implementation` | `TrialImplementationCapability` | `BuiltInTrialImplementer` | `DerivedTests` |
| `test-review` | `TestReviewCapability` | `BuiltInTestReviewer` | `DerivedTests` |
| `specification-reading` | `SpecificationReadingCapability` | `BuiltInSpecificationReader` | `SeedObligationsGenerator` |
| `coverage-review` | `CoverageReviewCapability` | `BuiltInCoverageReviewer` | `CoverageRetrospectiveService` |
| `input-comparison` | `InputComparisonCapability` | `BuiltInInputComparison` | `InputComparison` |
| `still-done` | `StillDoneCapability` | `BuiltInStillDone` | `StillDoneCheck` |

Evolution has a second provider, `ReasoningEvolution`. The four coordinators of section 4 carry a cycle's steps out
(`CycleSteps`); the capabilities of section 2 wait for the tickets named there.

## 1. Capabilities the run uses

"Contract" says whether a typed contract exists in `capability/api`. "Rate" is model calls per cycle.

| Capability | Question it answers | Today | Contract | Rate |
|---|---|---|---|---|
| Planning | Which subgoals next? | `BuiltInPlanner` | `PlanningCapability` | 1.16 |
| Evolution | What change answers this goal? | `BuiltInEvolution`, `ReasoningEvolution` | `CandidateCapability` | 1.23 |
| Evaluation | How good is this candidate? | `BuiltInEvaluator` | `EvaluationCapability` | 1.20 |
| Merge synthesis | How do several versions of one file combine? | `BuiltInMerger` | `MergeCapability` | 0 (see findings) |
| Interpretation | What did the cycle show, and what should the next one know? | `BuiltInInterpreter` | `InterpretationCapability` | 0.96 |
| Verification | Does this tree compile, package, start, pass its tests, and do what a criterion says? | `CompileProbeService`, `PackageGate`, `TestRunGate`, `BootGate` | none | 0.26 (exercise synthesis only) |
| Scope review | Does the change belong to the current subgoal? | `LLMSubgoalScopeReviewer` | none | 0.88 |
| Criteria judgement | Which criteria do these files meet? | `CriteriaVerificationService` | none | 0.60 |
| Criteria grounding | Does the specification state this criterion, or did the loop add it? | `CriteriaGroundingService` | none | 0.09 |
| Goal equivalence | Are these two goals the same work? | `GoalAdoptionService`; also `InputComparison.sameGoal` | none | 0.02 |
| Investigation | What do the logs or files say about this question? | `LogInvestigator` | none | 1.00 (one per probe step) |
| Diagnosis | What fact would unblock a failure that keeps returning, and which commands show it? | `TerminalAgent` | none | 0.02 |
| Derived-test writing | Which tests hold a change to the requirement's wording? | `DerivedTests` (the model part) | none | not labelled separately |
| Specification reading | Which lines of the seed are rules, and which does a gate answer? | `SeedObligationsGenerator` | none | 0 in the window |
| Coverage review | Which stated features did no subgoal target? | `CoverageRetrospectiveService` | none | 0 (operator only) |
| Input comparison | How does a new input differ from, contradict or repeat what the project has? | `InputComparison` | none | 0 in the window |

Kept inside a capability rather than listed as its own:

| Operation | Belongs to | Why |
|---|---|---|
| The heuristics (`EvaluationHeuristic` implementations), `HeuristicNegotiator`, `ScoringService`, `ProblemDetector` | Evaluation | Decision D1: they are evidence and vote together. The vote itself moves to the kernel policy (T4-MG) |
| `CriterionProbeSynthesizer`, `DeterministicProbeSynthesizer`, `CommandExerciseSynthesizer`, `RequestBodySynthesizer` | Verification | They build the exercise the boot gate runs; the model is the last resort |
| `BehaviouralSelfCheck` | Verification, its caller to a coordinator | It runs the same gates on an interval |
| `EvidenceReader`, `LogConsultation`, `ReferenceConsultation` | Investigation | Three ways of asking it a question |
| `BuildErrorClassifierAgent` | Verification | It reads what a failed build said; patterns take over when the model fails |
| `LlmSymbolImportLookupService` | Compile-fix repair (infrastructure) | One cached source among several |

## 2. Capabilities used outside a cycle

They meet the rule, but a person or a script starts them, not the engine.

| Capability | Today | Started by | Ticket that would move it |
|---|---|---|---|
| Project understanding: what a project can do, claims about it, its seed, the services it needs | `CapabilityDiscovery`, `ClaimProposer`, `SeedComposer`, `SeedRefiner`, `ServiceNeeds` | Reverse engineering, capability import | T4-ME step 3, last |
| Project matching and refining | `ProjectMatchService`, `MergeSessionService` (the refine call) | Merge sessions | none yet |
| Self-development: draft, investigate, check and choose a ticket | `TicketDrafter`, `TicketInvestigator`, `DraftChecker`, `TicketSelector` | End of run, carry-through script | T4-MO |

`CycleNarrator` also asks a model, on its own channel, but nothing in the loop reads its answer. It is observability
and stays out of the catalogue.

## 3. Strategy (T4-MF)

- `AdaptiveExecutionStrategy`, `DeliberationService` with its proposer and validator, `DeliberationExecutionGate`,
  `ExecutionEligibilityExplainer`: which step next.
- `AdaptiveContinuation` (the strategy's), `StopPolicy` (what holds for every strategy), `RewindPolicy`, `RootConvergenceTracker`: whether the run goes on, goes back or ends.
- `GoalExhaustionDetector`, `EmptyDiffDetector`, `ScopeThrashSignalAnalyzer`, `StartSignals`: readings and
  signals only the adaptive strategy needs.

Three jobs still in `CycleExecutor` have no owner yet (T4-MC). Recommended: signal ticking and the livelock detector go
to the adaptive strategy, because both exist only for signals; interpretation becomes a capability call that the cycle
coordinator makes after the last step.

## 4. Coordinators

Already there: `RunCoordinator`, `CycleCoordinator`, `RecoveryCoordinator`, `ProjectLifecycle`, `InputService`;
`GoalProgression`, `SubgoalAdoption` and `WorkItemIntake` for the goal tree; `StuckLayer` for recurring failures;
`ReverseEngineeringService`, `ProjectInputService` and `ProposeStep` outside the cycle.

The four role classes hold a capability call each and a sequence around it. The sequence is what stays (names proposed):

| Role class | Lines | Becomes | What it keeps |
|---|---|---|---|
| `PlannerAgent` | 713 | `PlanningCoordinator` | Check proposed names against the code, apply removals and reactivations, hand new goals to `SubgoalAdoption` |
| `EvolutionAgent` | 548 | `CandidateCoordinator` | Build the briefing, stage the answer, compute diff and fingerprint, record the attempt |
| `EvaluationAgent` | 1,655 | `EvaluationCoordinator` | Skip an empty or already refused candidate, open the workspace, ask verification, then evaluation, bank criteria, submit to the kernel |
| `MergeAgent` | 820 | `IntegrationCoordinator` | Collect admitted versions, ask merge synthesis if there are several, build the staged tree, repair, publish or roll back |

`PlannerHost`, `EvaluationHost`, `MergeHost` and `InterpretationHost` turn cycle state into a request and the answer
back. They stay, called by these coordinators.

## 5. Host services

- Model channel: `ModelPort`, `LLMClient`, `LLMAgentProtocolInvoker`, `LlmCircuitBreaker`, `PromptTokenBudget`.
- Attempts and the journal: `JournalCandidateCapabilities` (its attempt part becomes `AttemptRunner`, T4-MC step 6),
  `ProjectKernel`, `KernelArtifactPublisher`.
- Files and staging: `FileService`, `MutationApplier`, `CompileProbeWorkspace`.
- Record and history: `BehaviourLogger`, the graph facades and registrars, `CheckpointService`.

## 6. Infrastructure

- Running things: `BuildExecutor`, `JavacDirectProbe`, `ProcessTree`, `ServiceContainers`.
- Reading results: `BuildErrorClassifier`, `SurefireReports`, `MissingTypeExtractor`, `MissingMemberExtractor`.
- Reading code: the `structure` package, `SymbolGroundingService`, `PackageFragmentationCheck`, `ProjectDiffService`.
- Repairing by rule: `CompileFixInjector` with its `CompileFixResolver` chain, `StructuralTreeRepair`,
  `StagedLineageRepair`, `PackageConsolidationService`, `BrokenTestQuarantine`.
- Matching by rule: `GoalSimilarityService`, `ProjectMatcher`, `GrindDetector`.

`ClosureEvaluator` is neither: it is the decision rule for closing a goal. It asks verification and criteria judgement
and belongs beside the kernel policies.

## What the survey found

1. **The merger was never asked**, in the 34 runs or in the 39 before them (back to 2026-11-03). `MergeProcessor`
   adopts a file with one version as it is, and every file had one. It stays a capability, but no field run tests it.
2. **`GoalKindClassifier` has no caller.** `SubgoalAdoption` and `ExecutionEligibilityExplainer` hold it as a field and
   never use it. Its last recorded call was on 2026-12-07, before the analysis role was removed. Deleted (`40547a97`).
3. **The coverage review is operator-only.** Its one caller is `WorkItemIntake.triggerManualCoverageReview`; its class
   comment still says it runs before a goal is declared exhausted.
4. **Goal equivalence is asked in two places**, `GoalAdoptionService` and `InputComparison.sameGoal`, with two prompts.
   One capability would give it one home.
5. **T4-ME's "substitution is shown for evolution only" is out of date.** The planner, evaluator, merger and interpreter
   each have a scripted substitute in their host's test, and `ScriptedPlannerRunsARecordedCycleTest` runs a planner
   substitute through a recorded cycle. What is missing is a substitute chosen through the journal, as evolution's is.
6. **Scope review is one of the most frequent calls** and is not among T4-ME's expected capabilities.

## What it means for the next steps

- **T4-ME step 2** can register only the five capabilities that have a contract. The others are registered one by one,
  as step 3 gives each its contract.
- **Order for step 3** (recommended): verification, criteria judgement, scope review, goal equivalence, investigation,
  derived tests, then the rest. T4-MG needs the first; the next two are the most frequent.
- **Journal growth** (T4-MU). Evolution alone is an attempt today, about one a cycle. The four others with a contract
  add about 3.3 a cycle; scope review and the two criteria calls add 1.6 more. At three to four events each, that is 15
  to 20 more events a cycle. The latest run's journal (21 cycles) holds about 330 events in 572 KB, so it would about
  double. Verification attempts would come on top.
  **Measured since (run `2026-12-23_01-48-46`):** the estimate was too high. Five kinds of attempt in 6 cycles made 222 events;
  the four new kinds account for about 52 of them, so the journal grew by about a third, not twofold.

## Questions for the user (2026-12-22: all answered as recommended)

1. **Is the rule above the right one?** Everything else follows from it. Recommended: yes.
2. **Is a capability asked by another capability an attempt of its own?** Evolution asks investigation while it works.
   Recommended: no. It is part of the asking attempt and uses its deadline and budget; an investigation the host starts
   is an attempt. Otherwise one evolution step leaves a chain of small attempts in the journal.
3. **Do the capabilities of section 2 go into the catalogue now?** Recommended: no. They are listed here, and registered
   when their own ticket moves them; no engine would choose them today.
4. **One contract per small judgement (scope, grounding, equivalence, coverage), or one shared contract for all?**
   Recommended: one each. The questions and answers differ, and a shared one would have to be untyped.
5. **Delete `GoalKindClassifier` now, as a small change of its own?** Recommended: yes.
