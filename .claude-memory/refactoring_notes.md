# Refactoring notes -- per class, picked up when the class is next changed

**What this is.** Findings from code reviews that are worth doing but were not made tickets: dead
code, misplaced responsibilities, stale names, switches whose reason expired. Grouped by class.

**What it is NOT: a queue.** Work comes from the roadmap only ([[feedback-roadmap-is-the-queue]]).
An entry is picked up in one of two ways:
- the user promotes it to a ticket; or
- a ticket is about to change that class anyway -- then the session reads the class's entries
  first and folds in what fits that ticket's scope (the usual way these get done: cleanup filed
  as its own low-priority ticket rarely reaches the top, see [[project-delete-debt-pattern]]).

**Entries expire.** When an entry is done or obsolete it is DELETED, and the commit names the
ticket that did it. `scripts/refactoring_notes_check.py` (run with the suite by
`DocsAreTrueTest`) fails when a named class's file no longer exists or no longer declares the
class (a class heading or a concern's `Classes:` line), so a rename or deletion cannot leave an
orphaned entry.

**Format.** Two kinds of section. A finding local to one class: a `## ` heading with the class
name and its path, both in backticks. A finding that spans classes: `## Concern: <name>`, with a
`Classes:` line naming every class it touches as `` `Name` -- `path` `` pairs separated by `;` --
so a search for a class name finds both kinds. Under either, one bullet per finding:
`- YYYY-MM-DD -- finding. Why it matters. Suggested change.`
State facts as found on that date; re-check them before acting (premises expire,
[[project-ticket-premises-expire]]).

---

## `EvolutionBriefing` -- `autobuilder-application/src/main/java/com/walpro/autobuilder/roles/evolution/EvolutionBriefing.java`

Context: these findings were made 2026-11-19 on `EvolutionLLMAdapter` (reviewed alongside T5-BZ); T4-ME split that
class on 2026-12-07 into this host side (the request's evidence sections) and `BuiltInEvolution` (the model call), and
the findings below moved with the code they are about. Done by that split: the test run no longer hides in the method
that talks to the model, `evolve`'s needless `IOException`, `evolveGraph`, `evolveDivergent`.

- 2026-11-19 -- `setSubgoalSourceBlock` is a `@Value` setter that flips a STATIC flag in
  `SubgoalSourcePromptBlock` (JVM-global, tests included). T5-BT (2026-10-04) kept this switch
  only because "a script varies it"; no script, shell file, config or test references
  `autobuilder.evolution.subgoal-source-block` any more. Suggested: delete the switch and the
  static flag, block always on (T5-BT's own rule).
- 2026-11-19 -- optional beans, each field-injected as "optional in narrow tests" and null-checked
  at its use (ten here since the split, four in `BuiltInEvolution`). Most are prompt blocks;
  T5-BZ's ordered component list removes the pattern for those.
- 2026-11-19 -- `editsFirstBlock` derives a class name by stripping `".java"` from the path --
  an ecosystem assumption in framework code ([[feedback-no-ecosystem-jargon-in-framework-code]]).
  Suggested: the file's base name without extension.

## `EvolutionAgent` -- `autobuilder-application/src/main/java/com/walpro/autobuilder/roles/evolution/EvolutionAgent.java`

Context: reviewed 2026-11-20 after T5-BZ's divergence measurement; the divergence switch itself
(`useDivergent`, `isRegressing`, T2-AO's consumption check) is T5-BZ step 1's, not listed here.

- 2026-11-20 -- `computeProjectDiff` treats a cycle as bootstrap when `cycleName` is null or starts
  with `"bootstrap"`. The loop names every cycle `"cycle-" + millis` (`CycleContextCoordinator`,
  `CheckpointService`); no `bootstrap*` name appears in any target log, only
  `EvolutionAgentDiffPathTest` builds one. A control-flow decision on a name prefix, one branch of
  it reachable only from a test. Suggested: decide from the state (no accepted cycle and no
  mutation path yet), delete the name test; also make the method private once the test reads it
  through `execute`.
- 2026-11-20 -- when `applyRegularMutations` or the diff throws, the catch logs and returns the
  context AFTER `unmergedEvolutionWork(true)` and the evaluation window were set, but without
  `withLastEvolutionOutcome` -- evaluation is made eligible for a mutation that was not written.
  Never happened: 0 "Failed to apply mutations" lines in the target logs and 400 backup logs.
  Suggested: set the flags only after the write succeeded.
- 2026-11-20 -- `ensureAttemptId` always sets `lastAttemptId` to `cycleName` (a UUID only when the
  name is blank, which the loop never produces). Seven readers (graph registrars,
  `GraphQueryService`, `EvaluationAgent`) read a copy of the cycle name. Suggested: read
  `cycleName` and delete the field -- check the graph's `attemptId` properties keep their meaning.
- 2026-11-20 -- `applyCompileDiagnosticSteering` returns its `context` unchanged; it only emits a
  behaviour event. The steering block is also rendered twice per cycle (here to decide the event,
  again inside the prompt). Suggested: a void method now; with T5-BZ's components, the component's
  own render result carries the event and the second render goes.
- 2026-11-20 -- stale names: log messages and one request source say "EvolutionExecutionAgent";
  `// TODO: should withMerged(!changed) be added here?` at the end of `runEvolution` asks a
  question nothing since has answered (merge state is the merge agent's). Suggested: rename to the
  class's name, delete the TODO.
- 2026-11-19 -- `registerEvolution("StaticEvolutionAgent", ...)` (found on `EvolutionLLMAdapter`;
  the call moved here 2026-12-07): no such class exists. It is written into graph records, so a
  rename changes the identifier records carry -- check no graph query filters on it first. Open:
  the user's call whether to rename it.

## Concern: recombination / divergence leftovers

Classes: `EvolutionOutcome` -- `autobuilder-contracts/src/main/java/com/walpro/autobuilder/run/evolution/EvolutionOutcome.java`; `EvolutionActionRegistrar` -- `autobuilder-infrastructure/src/main/java/com/walpro/autobuilder/graph/evolution/EvolutionActionRegistrar.java`; `CycleContextData` -- `autobuilder-contracts/src/main/java/com/walpro/autobuilder/run/CycleContextData.java`; `ContextLineageTracker` -- `autobuilder-application/src/main/java/com/walpro/autobuilder/core/lifecycle/ContextLineageTracker.java`; `EvolutionAgent` -- `autobuilder-application/src/main/java/com/walpro/autobuilder/roles/evolution/EvolutionAgent.java`; `EvolutionProtocolContract` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/protocol/evolution/EvolutionProtocolContract.java`

Context: moved here 2026-11-21 when T5-BZ was deferred ("not the best idea to change so much within
the core without having proven a clear benefit"). These change no behaviour; the divergence
mechanism itself (switch, ten request sites, texts) stays as it is -- see T5-BZ's measurements.

- 2026-11-21 -- `EvolutionOutcome.recombined` / `withRecombined` is read only to label the graph
  action `RECOMBINATION` instead of `MUTATION_APPLIED` in `EvolutionActionRegistrar`; no query,
  script or observatory page reads that label back. `recombined` is the same boolean as the
  contract's `divergent`. Suggested: delete the field and the label (check the graph's existing
  `RECOMBINATION` actions are not queried anywhere first).
- 2026-11-21 -- `CycleContextData.lastRecombinationFingerprint` is never set anywhere: carried
  forward by `ContextLineageTracker` (it was also ingested, always null, by the semantic-memory ingestor, removed 2026-12-10).
  `recombinationSourceCycleName` is written by `ContextLineageTracker` and read only by itself, to
  carry it forward. Suggested: delete both.
- 2026-11-21 -- `EvolutionProtocolContract.getUserPrompt` has five overloads; production calls only
  the longest, four test files call the others. Suggested: one signature, tests pass defaults.
- 2026-11-21 -- the contract's "Score Plateau Detected" paragraph never renders: `SCORE_PLATEAU` was
  raised 174 times in the target logs (September-November) and the paragraph appeared 0 times (280
  times in the April-July backups). The signal is consumed by `RuleBasedDeliberationProposer`
  (merge boost, divergence request, replan) before an evolution prompt is built. Suggested: delete
  the paragraph -- or, if the plateau should reach the evolution model, route it as a concrete fact
  (the replays found the generic paragraphs of this kind do not help).

## Concern: readers of `output/` on the isolated probe path (T1-HP class)

Classes: `CompileProbeService` -- `autobuilder-infrastructure/src/main/java/com/walpro/autobuilder/build/CompileProbeService.java`; `StagedLineageRepair` -- `autobuilder-application/src/main/java/com/walpro/autobuilder/core/build/StagedLineageRepair.java`; `SymbolGroundingService` -- `autobuilder-infrastructure/src/main/java/com/walpro/autobuilder/build/SymbolGroundingService.java`

Context: T1-HP (2026-12-08). Since `bd7f64d2`/`af17b681` evaluation's compile probe compiles in a workspace and hands
the rules `context.outputPath()`; three compile-fix rules read the hard-coded `output/` and missed the candidate.
They are fixed.

- 2026-12-08 -- not checked: `StagedLineageRepair` and other callers of
  `SymbolGroundingService.definedSymbolsInOutput` that run inside the probe. Suggested: grep each `"output"` reader
  reachable from `CompileProbeService.probe` and give it the probe's tree.
- 2026-12-08 -- (T4-MI slice 2) the probe now runs only in a workspace, so every rule it calls sees the
  workspace as `context.outputPath()`; the open question above is unchanged. Left behind by the retirement,
  to remove when their area is next touched: `CycleContextData.lastRollbackPoint` (always null now; kept because
  stored checkpoints carry it; `StagedTestFailureHeuristic` still reads it), `EvaluationAgent`'s
  `withLastRollbackPoint(null)` calls, `ProbeResult.rollbackPoint` (now only "the candidate's files stand in the
  probe's tree" plus the originals the kernel observation compares -- a name for that would read better),
  `FixAttemptLedger.noteInjectorFileOutcome` and the `created`/`preserved` halves of its `Readout` (always 0 since
  T2-EZ went), `BuildStderrLines.pathsCarryingDiagnostics` (no caller but its test; T1-HT may want it).

## `LLMClient` -- `autobuilder-infrastructure/src/main/java/com/walpro/autobuilder/client/LLMClient.java`

- 2026-11-21 -- every user prompt is logged in full at INFO (`[USR]`, the user-role branch of the
  conversation logging), the answers too (`[LLM RESPONSE]`). In the T1-GV rerun
  (`data/gradient-flower-field-2`, a 405-line Java project) the log held 22,215 lines after one
  cycle and 173 model calls: 72% prompt text, 6% answers, 764 actual log statements -- the
  log's size follows the prompt machinery, not the project. The user asked whether this is
  overkill for so small a code base. **Careful before changing it:** the full prompts in
  `autobuilder.log` are the replay corpus -- `scripts/prompt_block_report.py` reads `[USR]`, and
  every paired replay in session 44 (T5-BZ, T1-GW, T1-GV) was rebuilt from them, with fidelity
  checked against the logged answers. Suggested: write the full prompt and answer to a separate
  per-run file (e.g. `logs/prompts.ndjson`: role, cycle, digest, text) and keep one line per call
  in the main log (role, prompt digest, size, duration); move the readers to the new file in the
  same change.

## `GoalPlannerService` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/goal/GoalPlannerService.java`

- 2026-12-07 -- `getCurrentSubGoal()` is a getter that can close the root: with no current subgoal, an ACTIVE root
  and nothing remaining, it falls through to `autoCompleteRootIfSatisfied()`. `landIntent` called it just after
  reopening a finished root, so the root closed again on its old evidence before the new goal existed (a spurious
  `GoalFulfilled` and a second REOPENED in the journal; found by T4-MD slice 19's input test, fixed there by
  reading the current subgoal first). Any other caller that reopens and then reads the pointer can do the same.
  Suggested: split the read from the recovery (pointer repair and root closure become an explicit step the cycle
  calls), when T4-MD remaining item 6 or the selection work next touches the pointer.
  **Done 2026-12-16 (T4-MD step 3a):** `settleCurrentSubGoal()` is that explicit step; the getter only reads.
- 2026-12-13 -- The planner's helpers hold the real instance, not a Mockito spy of it: `RootClosure` (and the other
  collaborators built with `this`) keep the object the constructor made, so `spy(planner)` gives a second object whose
  fields are a copy. A setter called on the spy (the criteria verifier) never reaches the root closure, which read the
  real one's null and refused every root ("verifier is unavailable"); found in T4-MN step 4b,
  `testsupport.PlannerJournals.spiedPlanner` sets collaborators before spying. Any test stubbing the planner by spy has
  the same split. Suggested: when the helpers are next touched, pass them what they read instead of the planner
  itself, or drop the spies in `CycleExecutorGoalLoopTest`.
  **2026-12-17 (T4-MD step 4):** met again -- `GoalSelection`'s first version read the planner's fields through lambdas and
  the spied planner in `CycleExecutorGoalLoopTest` diverged; fixed the suggested way: each move is given the order the
  planner reads now. `RootClosure` and the other helpers built with `this` still have the split.
  **2026-12-17 (T4-MD step 8, groups 3 and 1):** `RootClosure` is now built by `GoalProgression` with the planner the
  progression was given (`testsupport.Progression.of(spy)` passes the spy), and `GoalCommands` never holds the planner,
  so neither has the split. `ClosureClaims` and `WorkItemIntake` are still built with `this`.
- 2026-12-17 -- `specification()` and `purpose()` stay as pass-throughs to `PurposeService` (T4-MD step 8 group 1) for
  their ~120 readers, 49 of them in `ProjectInputService`. Suggested: group 5 moves the readers onto `PurposeService`
  and the two methods go.

## `GoalProgression` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/goal/GoalProgression.java`

- 2026-12-17 -- Built in T4-MD step 8 by moving code, so it still reads about ten planner fields directly
  (`planner.closureClaims`, `goalAdoptionService`, `suiteMeasure`, `criteriaVerificationService`,
  `endpointSurfaceQuery`, `objectiveMetClosure`, `exercisableCriterionQuery`, `planningCallback`, `goalGraphService`;
  group 2 added `goalSimilarityService`, which `WorkItemIntake` also reads through the planner)
  and widened them from private to package. The design's last step wants each collaborator constructor-required in
  its owner. Suggested: when the planner is deleted, inject them here and drop the planner reference.
- 2026-12-17 -- The member order is the planner's old one, regrouped by hand (entry points first, helpers after), and
  the `@Deprecated` two-argument `markGoalCompleted`/`markGoalGivenUp` overloads came along; check whether any caller
  still needs the deprecated ones.

## `GoalCommands` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/goal/GoalCommands.java`

- 2026-12-17 -- Every member moved from the planner in T4-MD step 8 group 1 lost its `private` by script, so
  helpers only the class uses (`withRequiredness`, `beforeAnyWork`, `criteriaBinding`, `normalizeGoalText`, ...)
  are package-visible. Suggested: narrow back to what other classes call, once groups 2, 6, 4 and 5 have settled who
  calls what.
- 2026-12-17 -- `markGoalStatus(String, Function<GoalEntity, Void>)` writes any change to a goal and saves it, bypassing
  the journal; find its callers and replace each with a named write, or remove it.
- 2026-12-17 -- (T4-MD step 8 group 2) `activateSubGoal(id, reason)` and `setCurrentSubGoal(id)` are one write (point
  at an active subgoal, attempt ids, graph pointer, save) with two failure styles: false and a warning, or an
  exception; the first also skips the save when the goal is already current. One production caller each
  (`PlannerAgent` both, `GoalExplorerService` the first); `setCurrentSubGoal` has eight test callers. Moved as they
  were. Suggested: keep one (the boolean form) and have the throwing caller check its result.

## `PurposeService` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/goal/purpose/PurposeService.java`

- 2026-12-18 -- (T4-MD step 8 group 5) Two specification reads: `specification()` for the root of the wired `GoalTree`
  (the planner's rule) and `ledgerSpecification()` (the ledger alone; `StuckLayer`, `DerivedTests`, and internally).
  Unwired (no tree) the first falls back to the second. Suggested: once T4-MK settles the requirements view, check
  whether the two callers of the ledger read could take the root's, and keep one.

## `ClosureEvaluator` -- `autobuilder-cognition/src/main/java/com/walpro/autobuilder/goal/ClosureEvaluator.java`

- 2026-12-16 -- T4-DT (the running artifact refutes a seed obligation) raises its work item but has never recorded a
  closure refusal: no `closure_refused` event, no stuck observation, unlike every other check since T4-CU. Kept as it
  was in T4-MD step 3b-4 (`ClosureVerdict.Recording.NOT_RECORDED`), because recording it feeds the stuck layer, which
  can pause the loop. Suggested: decide whether it should be recorded, with a field run, when the stuck layer is next
  touched.
