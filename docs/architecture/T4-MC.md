# T4-MC design: run, project lifecycle, cycle and attempts each have one owner

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R10 of [the reconciliation](../architecture-reconciliation.md),
section 3a (`AutobuilderService` map). Review sections 3.B (B), 5, priority 1.B, risk 1.

## What is there now

`core/service/AutobuilderService` (2,412 lines, 71 field declarations) holds eight responsibilities (section 3a):
the run lock and operator requests, project lifecycle, driving the cycle (`runAutobuilderCycleLocked`, 620 lines,
which also decides when the run stops), goal decisions competing with the planner, rewind and preservation policy,
project inputs, checkpointed run state, and read models. `CycleExecutor` and `CycleContextCoordinator` already own
parts of the cycle. Only capability-provider calls are journaled attempts (`JournalCandidateCapabilities.start` /
`finish`); a built-in role's run is not an attempt of its own.

## Target design

| Owner | Holds | From |
|---|---|---|
| `RunCoordinator` | The run lock, cycle boundaries, ordered operator requests (pause, resume, switches, signals, queued rewinds), the run's checkpointed state (`captureState`/`restoreState`) | `lockForCommand`, `atCycleBoundary`, `runExclusively`, `injectRequest`, `injectWindow`, `pause`, `setOperatorSwitch`, `removeSignal`, `clearHaltSignals`, `stateKey`/`captureState`/`restoreState` |
| `ProjectLifecycle` | Start, continue, reset, bootstrap, journal open and recovery, inherited-tree repair, the root goal at start | `init`, `startNow`, `performStart`, `continueProject`, `openProjectJournal`, `recoverJournal`, `bootstrapOnce`, `forceReset`, `repairInheritedTree`, `setRootGoal` |
| `CycleCoordinator` (today's `CycleExecutor`, extended) | Sequencing one cycle: prepare, ask the strategy, run the attempts, apply effects, checkpoint, log | The sequencing half of `runAutobuilderCycleLocked` |
| `StopPolicy` (strategy side, T4-MF) | Whether the run continues, pauses or ends: LLM breaker suspension, build-blocked deadlock breaker, planner-truncation backstop, unanswerable-requirement and unresolved-refusal pauses, convergence brake, grinding rewind | The decision half of `runAutobuilderCycleLocked`, `rewindIfGrinding`, `rewindBeforeHalting` |
| `RecoveryCoordinator` | Rewind execution (operator and automatic), interrupted restores, mid-run preservation | `attemptRewind`, `rewindAsOperator`, `requestOperatorRewind`, `finishInterruptedRestore`, `performQueuedOperatorRewind`, `settleAfterRewind`, `dueForMidRunPreserve` |
| `AttemptRunner` | Every role or capability invocation as an explicit attempt: id, deadline, budget, journaled start and finish, result | Generalizes `JournalCandidateCapabilities.start`/`finish` to all roles |
| `RunSettings` | The run's configuration, bound once at startup, read-only | The `@Value` fields scattered over the service |

Goal decisions go to T4-MD's `ClosureEvaluator`; input and conflict endpoints to T4-ML's input service; read models
to T4-ML. `AutobuilderService` is deleted; no facade replaces it.

## Migration steps

1. `RunSettings`: collect the configuration fields; no behaviour change.
2. `RunCoordinator`: lock, boundary and operator requests; controllers call it.
3. `ProjectLifecycle`: start, continue, reset, bootstrap, journal open.
4. `RecoveryCoordinator`: rewind and preservation.
5. Split `runAutobuilderCycleLocked`: sequencing into `CycleCoordinator`, each stop decision into `StopPolicy`
   (with T4-MF), goal decisions into T4-MD's `ClosureEvaluator` (with T4-MD step 3).
6. `AttemptRunner`: built-in roles run as journaled attempts.
7. Delete `AutobuilderService`.

## Dependencies

- T4-MD step 3 (closure evaluator) and T4-MF (stop policy) take halves of step 5.
- T4-ML moves the controller onto these owners as they appear.
- T4-MN first recommended (build-checked moves).

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Bytecode: only `RunCoordinator` calls the cycle coordinator's run method | One owner starts cycles | Yes (several paths in `AutobuilderService`) |
| Every role invocation in a scripted cycle leaves a journaled attempt start and finish with its result | Attempts explicit | Yes (built-in roles are not attempts) |
| An operator pause, switch and rewind queued during a cycle apply at its boundary, in order (existing tests moved onto `RunCoordinator`) | Ordering preserved | -- |
| Each stop decision, given its recorded trigger state, is reached through `StopPolicy` alone (one test per decision, from today's tests) | Decisions apart from sequencing | Yes |
| No class holds a `@Value` run setting except `RunSettings` (bytecode or source check over the run packages) | Settings apart from state | Yes |
| T4-MA drivers (start, Continue, A -> B -> A, interrupted publication), scheduled and manual through one path, a field run | Behaviour preserved | -- |

## Open decisions for the user

- None beyond T4-MF's (where the stop policy lives).
- Five jobs of today's cycle that no T4-M design places yet (found 2026-12-21 while drawing the before/after
  diagrams, by searching the design docs for each); to settle during steps 2-5:
  - The T1-GC backoff after a cycle that could not prepare its context (`AutobuilderService`): `RunCoordinator`'s,
    since it decides whether a cycle starts at all, or a stop decision for `StopPolicy`.
  - The livelock detector (T1-ET, its per-subgoal streak) and the guards after a step -- `SubgoalScopeGuard`,
    `EmptyDiffDetector`, scope thrash (`CycleExecutor`): sequencing or strategy.
  - Ticking and decaying the signals (`CycleExecutor.tickSignalsTracked`, `SignalLifetimeTracker`) once the roles no
    longer share the cycle context.
  - The run end report written at a halt (`RunEndReportService.write`, called from `AutobuilderService`): stop
    policy, recovery or the run coordinator.
  - The interpretation after a cycle (`CycleExecutor` calls `InterpretationService.interpret`): an after-cycle
    effect of `CycleCoordinator`, or an attempt of its own.

## Log

- 2026-12-15: written.
- 2026-12-17: step 5's goal half done at `8985ed4c` (with T4-MD step 3); escalation and exhaustion ladder wait for `StopPolicy`.
- 2026-12-21: step 1 done at `568ad409` (`RunSettings`); five unplaced jobs added to the open decisions.
