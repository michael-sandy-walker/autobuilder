# T4-MD design: goal planning proposes, the kernel decides, the tree is a projection

Written 2026-12-15 at `8e39fd16` under M-J. Requirements R2, R10 of [the reconciliation](../architecture-reconciliation.md),
audit rows A and B, section 3a (both service maps). Review sections 2.A, 3.B, priority 1.A.

## Target design

One writer of goal state, one read model, and separate owners for the decisions that today meet in
`GoalPlannerService` (4,598 lines, used by 58 production files) and partly in `AutobuilderService`:

| Part | Owns | Built from (today) |
|---|---|---|
| `GoalCommands` (application service) | The only path that changes a goal: takes a proposed change, submits it through `GoalLifecycleCommands`, and on commit updates the tree from the committed events. Nothing is written before the kernel decides. | The write entry points of `GoalPlannerService` (`addSubGoal*`, `setAcceptanceCriteria`, `updateDescription`, `recordGoalDisposition`, `admitDefinitionChange`, `withdrawGoals`, `rescopeResidueSubGoal`, `divideExhaustedSubGoal`), `GoalEntityMapping.applyPublishedGoalStatus` |
| `GoalTree` (read model) | The goal entities, rebuilt from the journal plus `GoalStack.json`'s run-scoped part; read-only to everyone else (`GoalView`) | `getAllGoals`, `getGoalById`, `getSubGoals`, `getRemainingGoals`, `getCompletedGoals`, `GoalStackFile`, `migrateToGraph`, `logGoalTree` |
| `GoalSelection` (strategy side) | The current-subgoal pointer and promotion order; reads, never closes | `getCurrentSubGoal`, `setCurrentSubGoal`, `promoteCurrentSubGoal`, `repairCurrentSubGoalIfStale`, `NextGoalSelection` |
| `ClosureEvaluator` | Whether a goal or the root may close: returns a recommendation with its evidence; `GoalCommands` submits it and the kernel authorizes | `RootClosure`, `autoCompleteRootIfSatisfied`, `verifyAndPromoteBeforePause`, `areCriteriaCumulativelySatisfied`, `ObjectiveMetClosure`, and from `AutobuilderService`: `promoteOnNoDiffOrRefuse`, `escalateNoDiffDisagreement`, `whyRefuseNoDiffPromotion`, `adoptedAndUnchanged` |
| `CriteriaLedger` | Criteria pass status, fail streaks, banked criteria -- evidence, attributed to the revision it was observed on (shared with T4-MK) | `CriteriaBank`, `getCriteriaPassStatus`, `saveCriteriaPassStatus`, `getCriteriaFailStreak`, `bankVerifiedCriteria` (in `AutobuilderService`) |
| Planning capability | Proposes subgoals and criteria through `PlanningCapability`; adoption decides duplicates | `PlannerAgent`, `BuiltInPlanner`, `SubgoalAdoption`, `GoalAdoptionService`, `WorkItemIntake`, `ClosureClaims` |
| Requirements view | What the seed and specification require | `specification`, `writtenRequirementLines`, `statedRules`, `specDerivedRequirements`, `PurposeService` (T4-MK owns the model) |
| `GoalWorkingState` | Per-goal run-scoped counters (merge counts, reproposals, undefined symbols, stagnation) -- checkpointed, not journaled | `saveGoalMetadata`, `get/set/incrementGoalMetadata*` |

`GoalPlannerService` disappears; no facade is kept in its place. `setCurrentCycleContext` goes (split to T4-MW, 2026-12-18): each part receives
what it reads as arguments, not the cycle context.

## Migration steps

Each step removes the path it replaces in the same commit.

1. `GoalView`: a read-only interface on `GoalEntity`. Read-only consumers (most of the 58 files) move to it. No
   behaviour change; the bytecode check (T4-MN) then lists the remaining writers.
2. `GoalCommands` with propose-then-apply: each write entry point builds the change, submits it, and applies the
   committed result. Removes write-then-admit (`DefinitionState` undo) and the public status setter's live use.
3. `ClosureEvaluator`: move closure judgment out of the planner and the no-diff promotion decisions out of
   `AutobuilderService`. `getCurrentSubGoal` stops closing the root (`refactoring_notes.md`, 2026-12-07).
4. `GoalSelection`: the pointer and promotion order.
5. `CriteriaLedger` and `GoalWorkingState`.
6. `GoalTree` as the projection; `GoalStackFile` and the graph mirror behind it.
7. Planning capability: a second, scripted `PlanningCapability` implementation runs a recorded cycle.
8. Delete `GoalPlannerService`; the 26 optional collaborators are gone or in their new owner -- constructor-required
   where always present, setter-injected and optional where absent by design (amended 2026-12-18).

## Dependencies

- T4-MN first (recommended), so the moves are build-checked; not strictly required.
- T4-MC takes the goal decisions out of `AutobuilderService` together with step 3.
- T4-MK owns the evidence model `CriteriaLedger` writes into; step 5 uses today's form if T4-MK is not ready.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Bytecode check: no class outside `GoalCommands` and `GoalTree` calls a `GoalEntity` mutator | Single writer (audit row B) | Yes |
| A change the kernel refuses is never visible in the tree, even during the call (refusing journal fake, tree observer) | Propose-then-apply (audit row A) | Yes (write-then-undo) |
| `ProjectKernelTest.aGoalClosedOnlyInGoalStackIsOpenAgainAfterARestart` | The journal wins over the record | No (passes; kept) |
| Reading the current subgoal never changes a goal's status | Selection does not close | Yes (`getCurrentSubGoal` can) |
| A scripted planner implementing `PlanningCapability` runs a recorded cycle; lifecycle rules unchanged | The planner is replaceable | Yes (no second planner) |
| No read-only consumer depends on a goal writer (bytecode) | Projections for readers | Yes |
| Frozen-state sweep, `CycleExecutorGoalLoopTest`, T4-MA drivers, a field run to `GOAL_FULFILLED` with smoke unchanged | Behaviour preserved | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1:** the order of steps 2 and 3. Recommended as written: the single writer first, because every later
  extraction then writes through it.

- **D2 (2026-12-16, the user: "Ok, add it to the design"):** whether a subgoal's failure blocks the root comes from
  the specification, not from where the subgoal was created. Today a subgoal made directly under the root is
  REQUIRED and any nested, graduation or residue subgoal EXTRA (absorbed at root closure, no earned retries), so a
  nested build fix counts as optional. After step 3, as its own commit: a subgoal is required when one of its own
  criteria is bound SPEC, or when it is a build or gate work item; otherwise optional. It is set where the criteria
  are set -- a definition change the journal admits before any outcome, never relaxed after a failure. Priority is a
  separate question: never lowered for a goal the planner added (it may matter most), and owned by the planning
  strategy, from what is learned while working. The closure check catches a needed optional goal through the stated
  requirement it serves; the field runs after the change look for the case it cannot catch -- a root closed while a
  planner goal it needed had failed (a stated requirement the criteria or the verifier missed).

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
- 2026-12-15: step 1 done at `b0babe0e` (`GoalView`; bytecode rule `goalsChangeOnlyInTheGoalPackage`).
- 2026-12-16: step 2 done at `5e1fa5df` (`GoalCommands`; `RefusedGoalChangeTest`; bytecode rule `aGoalsWordingAndStatusChangeOnlyThroughGoalCommands`).
- 2026-12-16: a goal's definition is typed fields, its metadata working state only (`f72fd71c`); the bytecode rule covers the typed setters.
- 2026-12-16: D2 added (requiredness from the specification, priority apart), after the user's questions on origin.
- 2026-12-17: step 3b done at `057a039d` (every root-closure check judges in `ClosureEvaluator`); 3c-1 at `ce276ca0` (subgoal done-by-evidence, closure-due check in `RootClosure`).
- 2026-12-17: step 3 done: 3c-2 at `8985ed4c` (no-change and exhausted judgments from `AutobuilderService`, `criteriaMet`; with T4-MC step 5's goal half).
- 2026-12-17: D2 at `035414b9` (requiredness decided at definition from the specification; derived goals carry the source's criteria stamps; stamps are never renewed when the specification changes -- noted, not filed, no case observed).
- 2026-12-17: step 4 at `c2a0071c` (`GoalSelection`: the pointer and its moves; each move given the order read now, not the planner's fields).
- 2026-12-17: step 5 at `646fa652` (`CriteriaLedger`, `GoalWorkingState`; today's form, T4-MK's evidence model not built).
- 2026-12-17: step 6 at `eef7c121` (`GoalTree`; six readers on it, enforced; four wait for T4-MK's requirements view).
- 2026-12-17: step 7 at `795e2ab6` (scripted planner runs a recorded cycle; `aPlannerOnlyProposes`). Step 8 planned as six groups (ticket entry of this date), order 3, 1, 2, 6, 4, 5.
- 2026-12-17: step 8 group 3 at `c1824663` (`GoalProgression`: closure entry points with progress and promotion, which call each other; field run held). Order from here 1, 2, 6, 4, 5.
- 2026-12-17: step 8 group 1 at `3640d6a8` (`GoalCommands` the one writer; completing and giving up in `GoalProgression`; specification rule in `PurposeService`). Field: one deadline run (a `-parameters` gate item never closed), rerun held. Next 2, 6, 4, 5.
- 2026-12-17: step 8 group 1 at `3640d6a8` (`GoalCommands` the one writer; specification to `PurposeService`); group 2 at `cc270e7b`; group 6 at `07fd2464`.
- 2026-12-18: step 8 group 4 at `e077ff03` (`GoalTreeSync`), group 5 at `9e585891` (requirements and inputs); `GoalPlannerService` deleted at `8bab73b7` (`RequirementsView`, `ClosureRefusals`; tests on `GoalFixture`).
- 2026-12-18: acceptance checked; the user agreed ("Ok, agreed"): step 8's collaborator wording amended (optional ones stay setter-injected), `setCurrentCycleContext` split to T4-MW. T4-MD closed.
