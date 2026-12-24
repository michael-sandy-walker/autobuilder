# Who consults what knowledge during a cycle (T4-MK)

The read-side companion of [Who writes what during a cycle](kernel-write-ownership.md). For each class in the
cycle's own code (`agent`, `goal`, `core`, `analysis`, `protocol`, `capability`), the knowledge it consults to
decide something, where that knowledge lives, and how far back it may reach. Generated on 2026-12-10 at
`95593d3a` from the code (field types and the methods called on them), then grouped by hand. Writes that only
record history (the per-agent registrars and facades) are listed at the end; T4-MJ made the graph a view of
committed state, so they are projections, not knowledge sources.

**Span** and **use** are the `@HistoryRead` declarations where the graph method has one (`HistoryReadContractTest`
checks them): span = how far back a read may reach (RUN, LINEAGE, KEY_OWNER, ALL_LINEAGES); use = BINDING (decides)
or ADVISORY (informs a prompt). A dash means the read declares nothing.

## 1. Graph history consulted to decide

| Consumer | Reads | Store | Span · use |
|---|---|---|---|
| `CriteriaVerificationService` | `findCriterionResults` | Neo4j | ALL_LINEAGES · BINDING |
| `PlannerRepetitionHeuristic` | `findRecentPlannerActions` | Neo4j | RUN · BINDING |
| `ScopeThrashSignalAnalyzer` | `findRecentScopeActions` | Neo4j | RUN · BINDING |
| `CandidateCoordinator` | `findLatestEvaluationStatusForSubgoal` | Neo4j | KEY_OWNER · BINDING |
| `CycleContextCoordinator` | `findLatestAcceptedScoreForSubgoal`, `findScoreHistoryForSubgoal` | Neo4j | KEY_OWNER · BINDING, KEY_OWNER · ADVISORY |
| `DefaultInterpretationAgent` | `findRecentArtifactsForGoal` | Neo4j | RUN · ADVISORY |
| `AbandonedGoalQueryService` (for `PlanningCoordinator`, `CycleContextCoordinator`) | all goals, similarity to a proposal | Neo4j | LINEAGE · BINDING |
| `GoalSimilarityService` (for `SubgoalAdoption`, `GoalAdoptionService`, `GoalConsolidationService`, `GoalPlannerService`) | goal descriptions, by status | Neo4j | LINEAGE · BINDING |
| `GoalTransitionLog` | `transitionsForLineage`, `goalsCreatedAtOrBefore` | Neo4j | LINEAGE · BINDING |
| `CheckpointService` | `forLineage`, `byCycleId` | Neo4j | LINEAGE · ADVISORY, ALL_LINEAGES · BINDING |
| `GoalPlannerService` | `findAll`, `getState` -- only when GoalStack is gone (T4-MJ) | Neo4j | LINEAGE · BINDING |
| `PurposeService` | inputs and their events -- only when `meta/inputs.json` is gone | Neo4j | — |

Every graph read the cycle still makes is declared with `@HistoryRead`. Moved off the graph (T4-MK step 2): whether evolution may run while an accepted candidate waits for merge was
decided from the orchestration snapshot (`ExecutionEligibilityExplainer.isAcceptedNotMergedAttempt`); it now asks the
journal, which holds the accepted, unintegrated candidates (`FileVariantCollector.hasPendingFor`). Removed: the T2-CD
promotion of a criteria-less subgoal on a stable graph score (`AutobuilderService`), which fired in none of 658
archived runs -- with it, no cycle code reads the orchestration snapshot, whose reads carry no declaration and now
serve only the Observatory's goal explorer and graph queries. The run-control
counters `AutobuilderService` restores (`consecutiveStagnatingCycles` and the rest) come from its checkpoint state,
not the graph; a first, generated pass of this map confused the two.

## 2. Knowledge derived from the project tree (in-process)

| Consumer | Reads | Source |
|---|---|---|
| `EvolutionBriefing`, `PlannerHost`, `RecurringDefectTracker`, `IdiomSkeletonResolver`, `CycleExecutor` | defined symbols, goal annotations | `SymbolGroundingService` over the published tree |
| `CriteriaVerificationService`, `StructuralTreeRepair`, `AutobuilderService`, the boot gate, the evolution prompt, the ticket investigator, `RequestBodyContractQuery`, `PeerPlacementRelocation`, `MergeRegressionHeuristic` | wiring findings (scan reach, unscanned components, misplaced peers, unregistered injections) -- mostly as prose | `WiringFactsAnalyzer` over the published tree |
| `ReverseEngineeringService`, `CapabilityImportService` | what an imported project can do | `CapabilityDiscovery` (a model probing the tree) |

None records which revision of the tree it read. A typed, sourced findings view was considered in T4-MK step 3 and
left out: the one finding a gate decides on (scan reach) is already read typed by the boot gate (T4-EH), and no
other rule waits for a prose finding.

## 3. The run's own memory (in-process, file-backed)

| Consumer | Reads | Store |
|---|---|---|
| `EvolutionBriefing`, `GrindDetector`, `CycleExecutor`, `AutobuilderService` | failing path, last failed change, pause requests | `StuckLayer` |
| `StuckLayer` | entries, pending questions, delivered answers | `StuckLedger` (`meta/stuck-ledger.json`) |
| `StuckLayer`, `DerivedTests` | specification, seed key, answered gates | `PurposeService` (`meta/inputs.json`, purpose files) |

## 4. Investigation (a model probing logs and files)

| Consumer | Asks | Through |
|---|---|---|
| `BuiltInEvolution` | one question of the run before a retry; consulted references | `LogConsultation`, `ReferenceConsultation` |
| `ClaimProposer`, `DraftChecker`, `EvidenceReader`, `TicketInvestigator`, `CapabilityDiscovery`, `ReferenceConsultation`, `LogConsultation` | a question about the run's logs and the project's files | `LogInvestigator` |
| `ProposeStep` | a draft's check and investigation | `DraftChecker`, `TicketInvestigator` |

`LogInvestigator` reads the project files and the logs it is given. Since T4-MK step 3 every answer carries what it
read (`Investigation.source`): the files by count and a digest over their paths and bytes, each log by name and length;
the run-log and reference answers print it as a `Read:` line. An archived run is named by the decision record's run
and archive stamp, as before.

## 5. Semantic memory (removed 2026-12-10)

`SmsCycleIngestor` wrote each cycle (episodes, artifacts, interpretations, relations) into the semantic graph store,
and **nothing in the loop or the Observatory read it.** Removed with everything it touched (the ingestor, its
configuration and graph-store beans, the `semantic-memory-substrate` dependency, its setting) at the user's word;
nodes it wrote stay in Neo4j as history. Its one reader ticket, T5-C, was closed as subsumed on
2026-09-30 (the graph's evaluation records already answer it); T6-J once measured its synchronous ingest at about 78%
of a run's wall clock.

## 6. Writes only (history recorded, not consulted)

`DefaultSubgoalScopeGuard`, `DeliberationService`, `EvaluationCoordinator`, `InterpretationService`,
`IntegrationCoordinator`, `MergeProcessor`, `RootConvergenceTracker`, `SeedCoordinator` -- through the per-agent registrars and
facades.
