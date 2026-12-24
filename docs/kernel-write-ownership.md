# Who writes what during a cycle (T4-KM)

Written 2026-12-03 by Claude (Opus 5.5) on `kernel-model` at `faa49704`, for ticket `T4-KM`. The design asks
for this map before any write moves to the kernel ([kernel-gap-analysis.md](kernel-gap-analysis.md), section 10).
`T4-KG` (stage the whole merge first) and `T4-KJ` (publish through the kernel) take their lists from the last
section.

**How it was made.** Every call to a `FileService` write method (`writeFile`, `writeFileResolved`, `deleteFile`,
`copyFolder`, `writeString`, `writeJson`, `deleteRecursively`) and every direct `java.nio.file.Files` write in
`src/main` was listed (about 90 classes), then traced to its callers. Graph writes were traced through the
`Neo4j*` services, goal writes through the state-changing methods of `GoalPlannerService`. The result was checked
against the files the `cashbook` field run of 2026-12-03 left behind (`/tmp/autobuilder-shadow-cashbook-AAffk8`)
and the order of its log lines. See "Check against a field run" for what that check can and cannot show.

**Kernel owner column.** Names the kernel command or record that would own the write, using the commands that
exist (`ProposeMutation`, `AcceptMutation`, `BeginIntegration`, `VerifyIntegration`, `ResolveIntegration`,
`ReportIntegrationFailure`, `CreateGoal`) or, where none exists yet, the ticket that would add it. "Working tree"
means experimental writes the design keeps outside the kernel (section 4.3: "The kernel should govern publication,
not every experimental filesystem write"). "Projection" means a copy the kernel's journal would feed instead of
being a second source of truth. "Operational" means run bookkeeping with no domain meaning.

## One cycle in order

With the default settings (no copy-based checks), one cycle that proposes, accepts and merges a change writes in
this order. The `cashbook` run's log shows the same order (13:12:50 mutation written, 13:13:20 merge, 13:13:26
post-merge build, 13:13:39 goal changes, 13:13:56 snapshot, 13:14:01 preserved artifact).

1. **Planner / analysis** change goal state (subgoals, criteria, rationale) -> graph and `meta/GoalStack.json`.
2. **Evolution** writes the proposed files to `mutations/<cycle>/` and their provenance to
   `mutations/<cycle>/meta.json` (`MutationApplier`); the attempt goes to the graph.
3. **Evaluation** copies the proposal into `output/` to compile it (`CompileProbeService.probe`), lets injectors
   repair it in `output/`, may run the test suite with claim tests placed in `output/`, then keeps the files on
   acceptance or rolls `output/` back on rejection. The verdict goes to `mutations/<cycle>/meta.json`, scores and
   criterion results to the graph.
4. **Merge** collects every accepted proposal not yet merged, synthesizes each file, writes it into `output/`,
   deletes files, builds, and on a failed build rolls `output/` back and rejects the contributing proposals. It
   may then repair the tree structurally, and records merged files on the goal.
5. **Goal bookkeeping** (`CycleExecutor`, `GoalPlannerService`): progress, criteria banking, promotion,
   graduation, closure gates that run package and boot checks on `output/` and may inject work items.
6. **After the cycle** (`AutobuilderService`): snapshot of `output/` to `snapshots/<cycle>/`, checkpoint, semantic
   memory ingest into the graph, preserved artifact under `meta/preserved-artifact/`.

With `isolate-evaluation-probes` on, step 3 happens in a throwaway copy, and an accepted change's injector repairs
are copied into `mutations/<cycle>/` instead (`CompileProbeService.stageAcceptedRepairs`); `output/` is first
written in step 4.

## 1. The live tree, `output/`

This is what `T4-KJ` must route through the kernel. Every build also writes `output/target/` through Maven; that is
build output, not artifact state, and is left out below.

| Writer (file:line) | Called by, when | What it changes | Read next by | Kernel owner |
|---|---|---|---|---|
| `CompileProbeService.probe` `:294`, deletions `:309` | `EvaluationCoordinator`, step 3, in place mode | Proposal files written into `output/`, deletions applied, originals kept for rollback | The compile in the same call; the model's evaluation; the merge in the same cycle if accepted | Working tree. Becomes a copy (`T4-KC`, built behind a flag) |
| `CompileProbeService.tryInjectAndReProbe` `:544` | Same probe, when an injector repairs a compile failure | Injector-written files in `output/` (also mirrored to `mutations/<cycle>/` `:548`) | Re-probe; merge | Working tree; the repair must become part of the proposal the kernel accepts (`T4-KB` captures it in shadow) |
| `CompileProbeService.rollback` -> `MergeRollbackService.rollback` `:53`, `:61` | `EvaluationCoordinator` on rejection; `IntegrationCoordinator` deferred probe `:582` | Restores originals, deletes newly added files | Next cycle's evolution and evaluation | Working tree |
| `TestDependencyEnsurer.ensure` `:60` | `CompileProbeService` before a probe; `GoalPlannerService` | Adds the test starter to `output/pom.xml` | Every later build | Working tree when part of a probe; otherwise a repair that needs its own proposal (`T4-KG`) |
| `ClaimTests.place` `:44`, `:80` (removed on close `:118`) | `TestRunGate` during a test run on `output/` `:309` | Temporary test files under the test sources, deleted after the run | The same test run | Working tree. A write into the live tree that a crash would leave behind |
| `DerivedTests.restore` `:1009` | `TestRunGate` before a test run `:289` | Rewrites accepted derived tests into `output/` | The test run; later builds; merges | Projection of accepted derived tests. Needs an owner: today it rewrites published files outside any merge |
| `ValueObservationProbe` `:177`, deleted `:185`-`:189` | `StagedTestFailureHeuristic`, `GoalPlannerService`, `TestAssertionVocabulary` | A probe test class written into `output/` source tree, built, then deleted | The probe's own build | Working tree. A heuristic writing into the published tree; should run in a copy |
| `IntegrationCoordinator.execute` `:266` | `IntegrationCoordinator`, step 4 | Synthesized content of each merged file | Post-merge build `:350`; every later cycle | `BeginIntegration` -> publish -> `VerifyIntegration` (`T4-KG`, `T4-KJ`) |
| `IntegrationCoordinator` deletions `:703` | Same | Files removed by accepted proposals | Same | Same |
| `MergeRollbackService.rollback` via `IntegrationCoordinator` `:377` | Failed post-merge build | Restores the pre-merge tree | Next cycle | `ReportIntegrationFailure` plus verified recovery (`T4-KE` built the recovery in the kernel; not wired) |
| `StructuralTreeRepair.repairTree` `:110`, `:156`, `:158` | `IntegrationCoordinator` after merge `:448`; `AutobuilderService` on continuing a lineage `:770` | Rewrites type registrations, moves files | Next build | A repair: its own proposal, evaluated before publication (`T4-KG` DoD: "Capture build or structural repairs as distinct changes") |
| `IntegrationCoordinator` deferred probe -> `CompileProbeService.probe` `:569` | Merge of a proposal accepted in an earlier cycle | Same as the evaluation probe, in `output/` | Merge decision | Working tree; isolated behind a flag (`bd7f64d2`) |
| `RunnableJarGuarantee` `:208` | `PackageGate`, `BootGate`, `GoalPlannerService` closure gates | Rewrites `output/pom.xml` (entry point / packaging) | Package and boot checks; later builds | A repair that changes published bytes: needs its own proposal (`T4-KG`) |
| `BrokenTestQuarantine` `:130` | `GoalPlannerService` `:4797` when a blocked work item is revisited | Moves test files out of `output/` into quarantine | Next build and test run | A change to published bytes decided by goal bookkeeping: needs a proposal or an explicit kernel decision (`T4-KG` / `T4-KK`) |

## 2. Per-cycle stores under the project

| Writer | Called by, when | Path | Read next by | Kernel owner |
|---|---|---|---|---|
| `MutationApplier.writeFile` `:96`, `:101` | `CandidateCoordinator` `:216`, step 2 | `mutations/<cycle>/<files>` | Evaluation probe; `FileVariantCollector` at merge | `ProposeMutation` (content store) |
| `MutationSnapshotService.writeMutationMeta` (`MutationApplier`) | `CandidateCoordinator` | `mutations/<cycle>/meta.json`: the proposal's provenance | The first-open import (`LegacyProjectImport`); the goal explorer (which goal a cycle served) | `ProposeMutation`. T4-MN (2026-12-13): the acceptance and merged fields are no longer written after evolution; the journal is their only record (`KernelArtifactPublisher.publishedCycles`) |
| `CompileProbeService.stageAcceptedRepairs` `:208` | `EvaluationCoordinator`, copy mode, on acceptance | `mutations/<cycle>/<repaired files>` | Merge | Part of the accepted proposal (`T4-KB` links the repaired candidate) |
| `MutationSnapshotService` `:156`, `:187` | `CyclePersistenceService.persistSnapshot`, step 6 | `snapshots/<cycle>/` (copy of `output/` + state file) | Rewind, preserved artifact, Observatory | Projection of a published revision |
| `CheckpointService` `:147`, `:257`, `:267`, prune `:298`, `:684` | `AutobuilderService` `:1702`, `:2370` | `checkpoints/<cycle>/`, `checkpoints/position.json` | Rewind; resume | Operational (rewind reproduces a state; `T4-KH` decides whether the journal replaces it) |
| `CheckpointArchive` `:91`, `:136`, `:154`, prune `:208` | `CheckpointService` | `checkpoint-archive/<cycle>/` | Rewind | Operational |
| `PreservedArtifactService` `:172`, `:238`, `:245` | `AutobuilderService` `:1106`, `:1159`, `:1731` | `meta/preserved-artifact/`, `meta/preserved-artifact-provenance.json` | Run end report; next run | Projection of the best published revision |
| `GoalPlannerService` `:2875` | Every goal change | `meta/GoalStack.json` | Startup when graph sync is off; Observatory | Projection of goal state (`T4-KK`) |
| `GoalTransitionLog` `:102` | `GoalPlannerService`, `CheckpointService`, `RewindService` | `meta/goal-transitions.ndjson` | Observatory, analysis | Projection of goal events (`T4-KK`) |
| `StuckLayer` `:733` | `StuckLayer` on a stuck observation | `meta/stuck-ledger.json` | Stuck ladder next time | Operational |
| `DerivedTestsFile` `:63`; `DerivedTests` `:555`, `:574` | `DerivedTests` | `meta/derived-tests.json` and its kept copy | `DerivedTests.restore` (writes into `output/`) | Evidence about tests; owner undecided |
| `PurposeService` `:164`, `:194`, `:505` | `GoalPlannerService`, `StuckLayer` | Purpose, specification and ledger files under `meta/` | Planner prompts | Goal specification (`T4-KK`) |
| `AdoptionManifest` `:77`, `:95`, `:107`, `:219` | `AutobuilderService` at adoption; served claims | `meta/adoption-manifest.json`, `meta/adoption-served.json` | Claims, criteria verification | Bootstrap data for `T4-KH` |
| `RunEndReportService` `:175` | `AutobuilderService` at run end | `meta/run-end-report.json` | Harness, Observatory | Operational |
| `LlmExchangeRecorder` `:134` | `LLMClient` | LLM recording file | Replay | Operational |
| `CandidateRecords` `:211`, `EvaluationRecorder`, `MergeRecorder`, `FileEventJournal`, `FileContentStore` | Shadow mode only | `meta/kernel-shadow/` | `kernel_shadow_report.py` | The kernel itself (shadow journal) |

## 3. Goal state

Goal state lives in memory in `GoalPlannerService` and is written through to the graph (`Neo4jGoalGraphService`:
`save`, `setState`, `markCompleted`, `recordStatusTransition`, `setParent`, `markRewoundOut`) and to the two
`meta/` files in section 2. `GoalPlannerService` both decides and writes: its own planning, coverage review,
closure gates and blocker injection change goals without a caller asking.

| In-cycle caller | State-changing calls (count of call sites) |
|---|---|
| `PlanningCoordinator` | `addSubGoal` 3, `setAcceptanceCriteria` 2, `setPlanRationale` 2, `setUndefinedSymbols` 2, `clearRehabilitationVotes` 4, `setCurrentSubGoal` 1, `fulfilledInsteadOfPruned` 1 |
| `AnalysisAgent` | `addSubGoal`, `saveGoalMetadata`, `setAcceptanceCriteria`, `setUndefinedSymbols` |
| `CycleExecutor` | `applyGoalProgress` 3, `saveCriteriaPassStatus`, `saveCriteriaFailStreak`, `saveSubgoalRequests` 2, `promoteSatisfiedLeaves`, `injectGraduationMicroSubgoals`, `injectObservedBehaviouralDefect`, `setCurrentCycleContext` |
| `IntegrationCoordinator` | `incrementGoalMergeCount`, `recordMergedFiles` |
| `AutobuilderService` | `applyGoalProgress` 5, `saveCriteriaPassStatus` 2, `setAcceptanceCriteria`, `resetGoalMetadataInt` |
| `BlockerSubgoalInjector`, `GoalConsolidationService` | subgoal injection and consolidation |

Kernel owner: only `CreateGoal` exists. Everything else is `T4-KK`, including the two the design singles out:
criteria banking (`saveCriteriaPassStatus`) and graduation (`injectGraduationMicroSubgoals`).

## 4. The graph

All cycle writes go through these services. Each agent records its actions through a `*ActionRegistrar` ->
`GraphActions` -> `AgentGraphService.registerAction`.

| Service | Write methods | In-cycle callers | Kernel owner |
|---|---|---|---|
| `Neo4jAgentGraphService` | `registerAction`, `linkActionOutput`, `attachPlannerMetadata`, `linkCriterionResults`, `recordCompletionResults` | Planner, evolution, evaluation, merge, scope, interpretation, deliberation registrars; `CompileFixInjectionRegistrar`; `CriteriaVerificationService`; `TerminalAgentRecorder` | Projection of the journal (actions, evidence) |
| `Neo4jGoalGraphService` | `save`, `setState`, `markCompleted`, `recordStatusTransition`, `setParent`, `markRewoundOut` | `GoalPlannerService`, `GoalKindClassifier`, `GoalTransitionLog` | Today the primary goal store; becomes a projection at `T4-KK` |
| `Neo4jEvolutionGraphService` | `saveAttempt` | `CandidateCoordinator` | Projection of `ProposeMutation` |
| `Neo4jMergeGraphService` | `save` | `MergeProcessor` (from `IntegrationCoordinator`) | Projection of integration events |
| `Neo4jScoreHistoryService` | `recordScores`, `recordGlobalScore`, `recordGoalEvaluation`, `recordGoalAcceptance`, `recordGoalEvent` | `ScoringService` (from `EvaluationCoordinator`), `CycleScoreRecorder` (from `CycleExecutor`) | Projection of evaluation evidence |
| `Neo4jCheckpointGraphService` | `record` | `CheckpointService` | Operational |
| `SmsCycleIngestor` | `ingestCycle` | `AutobuilderService` `:1707`, step 6 | Operational (semantic memory) |
| `Neo4jStuckPriors` | through `GraphActions` | `StuckLayer` | Operational |

The H2 store has no Spring Data repositories in `src/main`, so it holds nothing the cycle writes.

## 5. Writes outside the cycle

Not part of `T4-KG` or `T4-KJ`; listed so the absence is deliberate.

- **Start and adoption:** `SeedCoordinator`, `StartModeService`, `RunIdentityService`, `SystemResetConfig`,
  `BuildSystemBootstrap`, `ProtectedPaths` baseline (`meta/`), `AdoptionManifest.recordIfAbsent`,
  `StructuralTreeRepair` on continuing a lineage. Bootstrap data for `T4-KH`.
- **Inputs, imports and project merges:** `ProjectInputService`, `CapabilityImportService`, `ProjectMatchService`,
  `LineageCodeMerge`, `LineageTestMerge`, `merge/session/*`, `home/ProjectImport`, `coldread/*`,
  `Neo4jInputGraphService`. These write `output/` too, outside any cycle; the design's 4.3 note says integration
  proposals are the natural home for them later.
- **Rewind:** `RewindService` replaces `output/` from a checkpoint and resets caches. A kernel-owned tree would
  need a rewind command or a rule that rewind resets the journal (`T4-KH`).
- **Operator and tickets:** `ProposeStep`, `CarrySelection`, `DecisionRecord`, `RoadmapWriter`, `TicketActions`,
  `FileController`, `HomeController`, `TtsService`.
- **Stuck diagnosis:** `ReadOnlyCopy`, `ExecutionTrace` (write only into their own copies).
- **Temporary directories:** `BootGate.runStored` `:1138` writes criterion fixtures into a `criterion-run-` temp directory, not the project.
- **Caches and logs:** `SymbolImportCache`, `ProjectClasspathService` temp files, `StartupLogRotator`,
  `RetentionPolicy`, `tools/*`.

## Check against a field run

The `cashbook` run (2026-12-03, shadow mode and both copy flags on, three cycles, goal fulfilled) left these
paths. Each one has a writer above:

| Path in the run | Writer |
|---|---|
| `output/` | Merge (`IntegrationCoordinator`); with copy mode nothing else wrote it during evaluation |
| `mutations/<cycle>/*.java`, `meta.json` | `MutationApplier`, `MutationSnapshotService` |
| `snapshots/<cycle>/` | `MutationSnapshotService` via `CyclePersistenceService` |
| `checkpoints/`, `checkpoint-archive/` | `CheckpointService`, `CheckpointArchive` |
| `meta/GoalStack.json`, `meta/goal-transitions.ndjson` | `GoalPlannerService`, `GoalTransitionLog` |
| `meta/preserved-artifact/`, `-provenance.json` | `PreservedArtifactService` |
| `meta/adoption-manifest.json`, `adoption-served.json` | `AdoptionManifest` |
| `meta/stuck-ledger.json`, `run-end-report.json`, `run-identity.json`, `inputs.json` | `StuckLayer`, `RunEndReportService`, `RunIdentityService`, `PurposeService` |
| `meta/run-start.json` | `StartModeService` |
| `meta/kernel-shadow/` | Shadow observers and the shadow journal |
| `bootstrap/`, `console.log`, `goal-receipt.json`, `neo4j-health.log`, `shadow-report.json`, `start-state.json` | The preflight harness, not the application |

Every file left by the run has a writer in the map. This inventory covers the final tree. Two controlled Cashbook
runs on 2026-12-03 also traced writes to `Entry.java`, `Ledger.java`, `LedgerSpecTest.java` and `pom.xml` with
evaluation and deferred-probe isolation off.

| Case | Observed file operations | Writer confirmed |
|---|---|---|
| Entry accepted | Two writes to the live `Entry.java`, one before evaluation and a second after merge adopted the variant as an overwrite | `CompileProbeService` and `IntegrationCoordinator` |
| Entry rejected | Created the live `Entry.java` at 16:09:23.172 and removed it at 16:09:43.227, immediately before the rollback log | `CompileProbeService` and `MergeRollbackService` |

The traces used `strace -f` filtered to the four paths. Claim tests, value probes and quarantine moves remain
covered by the code audit. The Cashbook fixture did not exercise them.

## What `T4-KG` and `T4-KJ` must move

**Into the staged merge (`T4-KG`)**, so that the published tree changes only after the final bytes are evaluated:

1. Merge synthesis and deletions (`IntegrationCoordinator` `:266`, `:703`).
2. Repairs that today land on published bytes after or outside evaluation: `StructuralTreeRepair` after merge,
   `RunnableJarGuarantee` from the package and boot gates, `TestDependencyEnsurer` outside a probe,
   `BrokenTestQuarantine` from goal bookkeeping, `DerivedTests.restore`.
3. The deferred-proposal probe at merge (`IntegrationCoordinator` `:569`; already isolatable).

**Through the kernel and the reserved-file writer (`T4-KJ`)**: the single publish of the staged result, its
rollback (today `MergeRollbackService` via `IntegrationCoordinator` `:377`), and the acceptance field in
`mutations/<cycle>/meta.json`, which `FileVariantCollector` reads to decide what merges and which `T4-KI` replaces
with the kernel's verdict.

**Stay outside the kernel:** the evaluation probe's writes, once in a copy (`T4-KC`), `ClaimTests`,
`ValueObservationProbe` (both should move into the copy too, because today they write into `output/`), per-cycle
snapshots, checkpoints, logs, caches, the stuck ledger and the operator's files. Goal state and its graph and
`meta/` copies wait for `T4-KK`.

## Found while mapping

- Three writers put files into the published tree from places that are not the merge: a heuristic
  (`ValueObservationProbe`), the test gate (`ClaimTests`, `DerivedTests.restore`) and goal bookkeeping
  (`BrokenTestQuarantine`, `RunnableJarGuarantee` through the closure gates). The copy-based checks do not cover
  them yet.
- The acceptance state is persisted in two places at once (`meta.json` for the merge, the graph for history);
  neither is the kernel's.

## Fenced mode after T4-KJ

Set `autobuilder.kernel.fenced-publication-enabled=true` to select the project journal for mutation verdicts
and artifact writes. The first open imports the published baseline. Each staged write submits its exact
change set and gate evidence to `BeginIntegration`. The journal lock stays held through the reserved write,
receipt check, and `VerifyIntegration`. The verifier reads the published tree independently and binds that
readback to the committed revision.

| Live path | Behavior with fenced publication enabled |
|---|---|
| Merge synthesis, deletions and optional structural repair | One fenced integration owns the final verified changes. |
| Standalone POM repair, inherited-tree repair, broken-test quarantine and derived-test restoration | The respective staged gate supplies evidence for a standalone repair integration. |
| Evaluation probes, claim tests and value probes | The probe writes into a disposable copy. |
| Interrupted publication | On reopen, an in-progress writer is fenced before baseline recovery. An applied publication resumes readback verification. |
| Checkpoint rewind, file-changing project imports and direct file API writes to `output/` | The legacy operation is refused once the project has a journal. |

New-project bootstrap still establishes the initial tree. Maven output, checkpoints, logs and other operational
files stay outside the artifact change set. Normal graph history records the committed decision, and recovery
recreates legacy mutation metadata for verified contributions.

The per-agent `require-merge-verdicts` checks moved into the shared candidate selector. The fenced path skips
the old publication and live-reconciliation events. T4-MN (2026-12-13) removed both event types
(`LegacyMergePublished`, `LegacyLiveChangeObserved`): no build writes them and no project journal holds them; only
three of the 2026-12-04 evidence journals did, and those no longer replay.

Compared with `36ab25d0`, `EvaluationCoordinator` went from 1,687 to 1,695 lines and retains two probe routes,
in-place and disposable. `IntegrationCoordinator` went from 1,138 to 1,150 lines and has three publication routes across
configurations, up from two. The two compatibility routes are the in-place and staged legacy publishers.
Fenced mode selects a single publisher for the verified staged merge.

## T4-MA baseline audit

The audit at `46af0238` revisited the earlier writer inventory with the
branch's fenced default. `IntegrationCoordinator.publishStaged` calls
`KernelArtifactPublisher.publishMerge`. `StagedPomRepair`,
`StagedLineageRepair` and `StagedTestTree` call `publishRepair` after
checking a disposable tree. `FencedTreePublisher` applies the admitted
artifact changes and supplies the receipt for independent readback.
T4-MH and T4-MI own the remaining direct merge and repair fallbacks.
The [fenced-only decision](../.claude-memory/roadmap.md#modular-architecture-refactoring)
sets the direction for those removals and for mode configuration under T4-ML.

| Persistent boundary | Format and current writer | Owning ticket |
|---|---|---|
| Project journal and artifact content | `FileEventJournal` persists a JSON array at `meta/kernel/project-events.json`. `FileContentStore` writes blobs named by SHA-256 under `meta/kernel/content/`. `KernelPersistenceJson` defines the persisted event codecs. | T4-MB, T4-MJ |
| Identity, start and goal views | `RunIdentityService` and `StartModeService` write `meta/run-identity.json` and `meta/run-start.json`. `GoalPlannerService` updates `meta/GoalStack.json`. `GoalTransitionLog` writes NDJSON. The goal graph still participates in bootstrap and the legacy goal path. | T4-MC, T4-MD, T4-MJ |
| Legacy per-cycle and recovery records | `MutationApplier` and `MutationSnapshotService` write staged files and `mutations/<cycle>/meta.json`. `CyclePersistenceService` delegates snapshot writing. `CheckpointService` and `CheckpointArchive` write checkpoint directories and JSON metadata, including `checkpoints/position.json`. | T4-MG, T4-MJ |
| Graph history and memory | Goal and agent graph facades, checkpoint graph services and SMS ingest remain Neo4j writers. The graph holds history and knowledge alongside journal-backed projections. | T4-MJ, T4-MK |
| Model exchanges and shadow observations | `LlmExchangeRecorder` writes `llm-recordings/exchanges.ndjson`. The candidate, evaluation and merge observers write JSON evidence and content under `meta/kernel-shadow/` where enabled. | T4-MI, T4-ML |

The packaged checks bind the fence from `application.yml`. The smoke drivers
prepare scratch projects and write report JSON. `kernel_shadow_report.py`
reads shadow observations. `ProjectKernelTest` and
`KernelArtifactPublisherTest` write isolated fixtures to exercise import,
journal replay, partial publication and recovery. T4-MJ owns preservation
and versioning of the formats above as those production callers migrate.
