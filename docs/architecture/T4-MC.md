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
| `AttemptRunner` | Every role or capability invocation as an explicit attempt: id, deadline, budget, journaled start and finish, result (scope narrowed 2026-12-22 to capability calls -- see "What step 6 still needs") | Generalizes `JournalCandidateCapabilities.start`/`finish` to all roles |
| `RunSettings` | The run's configuration, bound once at startup, read-only | The `@Value` fields scattered over the service |

Goal decisions go to T4-MD's `ClosureEvaluator`; input and conflict endpoints to T4-ML's input service; read models
to T4-ML. `AutobuilderService` is deleted; no facade replaces it.

## Migration steps

1. `RunSettings`: collect the configuration fields; no behaviour change.
2. `RunCoordinator`: lock, boundary and operator requests; controllers call it. Split 2026-12-21 (the user's word):
   the lock, the boundary queue, the queued rewind and the way into a cycle now; the carried context, the halt flags and
   the operator requests that edit them with step 5 -- see "What step 5 takes over from step 2" below.
3. `ProjectLifecycle`: start, continue, reset, bootstrap, journal open. Done 2026-12-21; what it leaves for step 5 is
   in the section below.
4. `RecoveryCoordinator`: rewind and preservation. Carried out with step 5, after 5a (the user's word, 2026-12-21:
   done alone it would only return what it restored for the service to apply, since the state it writes moves in 5b).
   It keeps the name "step 4" in comments, commits and the ticket.
5. Split `runAutobuilderCycleLocked`: sequencing into `CycleCoordinator`, each stop decision into `StopPolicy`
   (with T4-MF), goal decisions into T4-MD's `ClosureEvaluator` (with T4-MD step 3). Order: 5a, step 4, 5b, 5c --
   see "Step 5 plan" below.
6. `AttemptRunner`: built-in roles run as journaled attempts. Put after T4-ME steps 1-2 (the user's choice,
   2026-12-22): a journaled attempt needs a registered, promoted capability for the invocation (only the evolution
   built-in has one), the kernel's `Start` fits only candidate writes, and T4-ME's inventory decides what an attempt is
   (its design: the role classes stop being dispatch units; their typed calls are the capabilities). So step 6
   journals each capability call (`BuiltInPlanner`, `BuiltInEvaluator`, ...) once T4-ME has registered them.
7. Delete `AutobuilderService`. Done 2026-12-22 at `d269db19`, before step 6: `RunCoordinator` took the start
   entries, the reset, the coverage review, the point between cycles and the "runBrakes" checkpoint (same key and
   fields); a new `InputService` (T4-ML's) the input commands. Its field run and drivers found T1-IH (a point's
   carried context unreadable since T4-MD step 1), fixed.

## Step 5 plan (2026-12-21)

`runAutobuilderCycleLocked` (lines 727-1347 at `62ae921c`) does six things in order; a cycle's result is judged at the
start of the NEXT tick (C), not at the end of its own:

| Part | Lines | What it does | Goes to |
|---|---|---|---|
| A. Entry guards | ~20 | held / awaiting a goal / pending import, finish an interrupted restore, the T1-GO halt, the queued operator rewind | `RunCoordinator` (guards), `RecoveryCoordinator` (restores) |
| B. Breaker resume | ~15 | lift the LLM breaker's pause once its cooldown ends (T1-FL) | `StopPolicy` |
| C. The previous cycle's result | ~360 | the halt branch (rewind before halting, preserve, end report); GOAL_FULFILLED; the exhaustion ladder (retry budget, divide, give up, postpone, parent, runaway); stagnation breaker and runaway; verify-before-pause; packaging check | `StopPolicy` decides, `RecoveryCoordinator` rewinds, the goal package applies |
| D. Pre-cycle switches | ~20 | clear the halt flags, breaker open, scheduler off | `RunCoordinator` / `StopPolicy` |
| E. The cycle | ~15 | boundary, prepare the context, execute | `CycleCoordinator` |
| F. After the cycle | ~190 | #NoDiff promotion; deadlock (T1-EB), planner truncation (T1-EI), T6-U and T4-EU halts; convergence brake; grinding rewind; consolidation; plateau; persist, checkpoint, log; mid-run preserve | `StopPolicy` (halts), `RecoveryCoordinator` (rewind, preserve), `CycleCoordinator` (the rest) |

Sub-steps, each its own commit with the suite; one field run after all of step 5 and step 4 are built (the user,
2026-12-21: "let's only have a field run after all step 5 (and 4) slices are built"):

- **5a, `StopPolicy`.** Every stop decision becomes a function of its recorded trigger state (deadlock, planner
  truncation, the exhaustion ladder, stagnation, breaker suspension, convergence, T6-U, T4-EU, whether to rewind
  instead of halting); its counters move with it as its own checkpointed state, and points that carry them under
  "runBrakes" are still read. It is a part of the adaptive strategy, as T4-MF's design says ("the strategy owns its
  decisions about continuing"; accepted 2026-12-15); T4-MF step 2 wires it into the strategy proper. Acceptance: one
  test per decision, fed its recorded state.
- **Step 4, `RecoveryCoordinator`.** Restores (operator, queued, interrupted, the one `StopPolicy` asks for), the
  tracker resync after a rewind, the mid-run preserve counter.
- **5b, run state to `RunCoordinator`.** The carried context, the halt flags, the operator requests and their readers
  (halt reason, paused, context); the appliers steps 3 and 4 leave in the service; the controllers call it.
- **5c, `CycleCoordinator`.** The sequencing (E and what remains of F), the context passed in and returned, merged with
  today's `CycleExecutor`; `RunCoordinator` depends on it directly (the lazy lookup and the test reflection go); the
  "only `RunCoordinator` starts a cycle" rule moves onto it.

**Progress and decisions (2026-12-21):**

- 5a done in four slices: 5a-1 `41e8971a` (post-cycle halts: T1-EB deadlock, T1-EI planner truncation with T2-EH's
  last look asked of the caller, T6-U, T4-EU), 5a-2 `0fe57488` (stagnation breaker at 5, runaway at 10, T2-EO/T2-EQ
  rescues asked of the caller), 5a-3 `1a3426aa` (exhaustion ladder: postpone, retry budget, may-restructure, give-up
  and runaway), 5a-4 `7994b324` (LLM breaker pause and its lifting, root exhaustion, which halts a rewind may answer --
  `StopPolicy.rewindsInsteadOfHalting`, was `REWINDABLE_HALTS` in the service). `StopPolicyTest` feeds each decision its
  trigger state (the design's acceptance test).
- Shape (option A of T4-MD step 3, the user's choice then): `StopPolicy` (`core.engine`) answers and holds the
  streaks; `AutobuilderService` keeps the order of attempts and applies every decision -- `halt(...)`, the pause events,
  goal progress, signals. Where an answer depends on what the goal package managed (a residue goal, a division), the
  policy answers small questions (`mayRestructure`, `retry`, `givenUp`) and the service keeps the sequence.
- The streaks stay in the "runBrakes" checkpoint: `AutobuilderService.captureState/restoreState` write and read them
  through `StopPolicy.counters()/restore`, so stored points read unchanged. 5b/5c split that key (see the handover
  below: three owners).
- The convergence brake (`RootConvergenceTracker`) stays its own owner -- it already decides and holds its own
  checkpointed state; routing it through `StopPolicy` would only add a pass-through. It is the strategy's second stop
  part. `rewindIfGrinding` reads it; step 4 takes that method.
- One behaviour change: a forced reset (graph browser "Reset") also clears the planner-truncation streak (before:
  only the zero-work streak).
- Left for step 4: `rewindIfGrinding`, `rewindBeforeHalting` (execution; the decision is `StopPolicy`'s),
  `attemptRewind`, the operator and queued rewinds, `finishInterruptedRestore`, `settleAfterRewind` (its state half to
  5b), `dueForMidRunPreserve` with `cyclesSincePreserve` (also in "runBrakes").
- Test seams added: `testsupport.Run.stopPolicyOf`; `AutobuilderServiceBuilder` builds a real `StopPolicy` from the
  given collaborators; `Settings.replace` also sets `StopPolicy`'s settings.

- Step 4 done at `e8567c7f`: `RecoveryCoordinator` (`core.service`) performs the operator's rewind (at once and
  queued), the interrupted restore (T4-KO), the policy's rewind when grinding or before a halt, the settle onto the best
  path at a halt (`RewindPolicy.settleAtHalt`), and the preserve while the run goes on (T3-BY, T6-T), and holds
  `cyclesSincePreserve`. How it reaches the carried context (the question below): each rewind takes the current context
  and returns a `RecoveryCoordinator.Settled` (the context the next cycle reads, whether a person's pause stands); the
  service applies it (`apply`: context and the three episode flags) -- the same shape as step 3's `Continued`. 5b moves
  the applying into `RunCoordinator` and the `Settled` record can then go. The service keeps thin entries:
  `rewindAsOperator` and `requestOperatorRewind` (run lock, queue; the controller calls the latter),
  `rewindIfGrinding`, `rewindBeforeHalting`, `finishInterruptedRestore`, `performQueuedOperatorRewind`. It no longer
  holds `RewindService`, `RewindPolicy` or `OperatorSuiteMeasure`. `cyclesSincePreserve` stays in the "runBrakes"
  snapshot, read and written through the coordinator. No behaviour change. Test seams: `testsupport.Run.recoveryOf`;
  the builder builds a real coordinator; `Settings.replace` sets its settings; the mid-run preserve test is
  `RecoveryCoordinatorMidRunPreserveTest`.

- 5b done at `7902e6c6`: `RunCoordinator` holds the carried cycle context and the pause episode (`systemPaused`,
  `pausedWithoutScheduler`, `pauseEventEmitted`, `endReportWrittenThisEpisode`), the operator requests that edit them
  (`pause`, `injectRequest`, `injectWindow`, `setOperatorSwitch`, `removeSignal`, `clearHaltSignals`,
  `rewindAsOperator`, `requestOperatorRewind`), their readers (`isPaused`, `getContext`, `haltReason`, `userPaused`)
  and `GOAL_FULFILLED_REASON`. The controller, `GoalExplorerService` (its `AutobuilderService` field is gone),
  `ProjectLauncher` and `TargetCatalog` call it.
  - Decided by the user (2026-12-22, one of the five unplaced jobs): `RunCoordinator` emits the `system_paused` event
    and writes the run end report (with the propose step), each once per pause episode -- the guard and the action in
    one place (`announcePauseOnce`, `writeEndReportOnce`).
  - The cycle method (`AutobuilderService.cycle`) takes the carried context and returns the one the next cycle starts
    from; `runCycle` carries it. It also carries the context as soon as the executor returns, so post-cycle work that
    throws does not make the next cycle judge the previous cycle's result again (the field used to hold the new record
    from that point). One visible difference: `/status` read during the post-cycle work shows the executed cycle, not
    each intermediate edit (none is worth showing).
  - The rewinds inside a cycle (interrupted restore, queued operator rewind, grinding, before a halt) hand their
    `RecoveryCoordinator.Settled` to the cycle, which writes it into `RunCoordinator` (`settle`) and ends with its
    context; the operator's rewind between cycles settles in `RunCoordinator` itself. So `Settled` stays (it is how a
    rewind reaches the context in flight); `ProjectLifecycle.Continued` stays too (the service restores its own
    decisions from it, then `RunCoordinator.continueFrom`).
  - The first cycle after start (`runFirstCycle`, the `ApplicationReadyEvent` listener) is `RunCoordinator`'s; it asks
    `ProjectLifecycle.takeFirstCycle()`. `ProjectLifecycle` no longer depends on `RunCoordinator`, which broke the circle
    `RunCoordinator -> RecoveryCoordinator -> ProjectLifecycle -> RunCoordinator` the first version made (only the
    Spring context tests caught it).
  - The pause episode stays in the "runBrakes" point, captured and restored through the service
    (`RunCoordinator.episode()` / `restoreEpisode`), so stored points read unchanged.
  - Left for 5c: `cyclesRun` and `schedulerDisabledNoted` (the cycle's own); the input commands, the reset and the
    coverage review stay on the service and edit the run's state through `resumeAfterInput`, `reset`,
    `clearHaltsForInjectedWork`.

- 5c done at `343ce60c`: `CycleCoordinator` (`core.service`, new) runs the cycle -- parts B to F of the table above,
  with the #NoDiff promotion, the score plateau and the T1-GC backoff -- and calls `CycleExecutor`, which is unchanged.
  - Decided by the user (2026-12-22): a new class beside `CycleExecutor`, not a merge into it (the design's "today's
    `CycleExecutor`, extended" is amended; a merge would have made one class of about 1,800 lines). `CycleCoordinator`
    is about 1,030 lines.
  - Decided by the user (2026-12-22): the cycle reports back. `CycleCoordinator.run(carried, paused, requested)` returns
    an `Outcome` (next context, whether a cycle ran, whether the pause ended, the first pause raised, the halt the
    previous result came to, what a rewind settled); `RunCoordinator.apply` marks the pause, announces it once, writes
    the end report once and the halt's point. `CycleCoordinator` does not depend on `RunCoordinator`, and
    `RunCoordinator` depends on it directly (the lazy service lookup and the `Supplier` constructor are gone).
    Consequences: the `system_paused` event at a halt now follows the preserve; at a halt that settles on the best
    explored path (`settleAtHalt`), the pause is applied after that restore, so the halt runs once on the adopted path
    instead of a second time on the next tick (the restore used to un-pause the loop).
  - Part A (the guards: a held or goal-less start, a pending import, an interrupted restore, T1-GO's pause, a queued
    rewind) is `RunCoordinator.runCycle`'s, as the table says.
  - Work after the executor that throws: `AfterCycleFailure` carries the executed context back, so the next cycle goes
    on from it (the behaviour before 5b).
  - The acceptance rule `onlyTheRunCoordinatorStartsACycle` names `CycleCoordinator.run`.
  - The "runBrakes" point stays the service's (it captures the stop counters, the preserve count, the pause episode
    and now `CycleCoordinator.lastEvaluatedScore`); step 7 gives it a holder.
  - Unplaced jobs settled here: the T1-GC backoff is `CycleCoordinator`'s (`backingOff`, read by `RunCoordinator.tick`
    before the lock). Not moved by step 5, still open: the livelock detector and the guards after a step, the signal
    ticking and the interpretation, all still in `CycleExecutor`.
  - Test seams: `testsupport.Run.cycleOf`; the builder builds every coordinator by its constructor from the same
    collaborators, one stand-in per type shared by all.

After 5c, `AutobuilderService` keeps the input and conflict commands, the coverage review and bootstrap/reset
(T4-ML's); steps 6 and 7 remain. Field runs on firestarter meet T1-IF and T2-FX (2026-12-21_14-21-49 ended on the
deadline over them); read each step's runs against them.

## What step 5 takes over from step 2

Step 2 was split at the user's word (2026-12-21): `RunCoordinator` took the run lock, the boundary queue, the command
wait, the queued operator rewind, the scheduler's tick and the requested cycle; the carried cycle context, the halt
flags and the commands that edit them stayed in `AutobuilderService`, because its cycle method (step 5's split) reads
and writes them throughout. This is the list of what was left, so step 5 (and steps 3 and 4, which touch the same
state) can check it off. State at `53c91663`.

**State still in `AutobuilderService` that becomes `RunCoordinator`'s** (the run's state between cycles):

- `context` -- the carried cycle context the next cycle starts from (`volatile`). Once the cycle is split it becomes an
  argument: `RunCoordinator` keeps it between cycles, hands it to `CycleCoordinator` and stores what comes back.
- The halt flags: `systemPaused`, `pausedWithoutScheduler` (T1-GO), `pauseEventEmitted` (one `system_paused` event per
  pause episode, `emitSystemPausedOnce`), `endReportWrittenThisEpisode` (one end report per episode,
  `writeEndReportOnce`).
- `cyclesRun` (whether a requested cycle ran) and `schedulerDisabledNoted` (the once-only "scheduler disabled" line).

**The operator requests that edit that state, still on the service; each already queues through
`RunCoordinator.atCycleBoundary`:** `pause` (with T1-GO's immediate halt when the scheduler is off), `injectRequest`,
`injectWindow`, `setOperatorSwitch`, `removeSignal`, `clearHaltSignals` (also lifts T1-GO's halt). Their readers:
`isPaused`, `getContext`, `haltReason` (reads `LLM_BREAKER_PAUSE_REASON`, `GOAL_FULFILLED_REASON`), `userPaused`.
Callers today: `AutobuilderController` (pause x2, injectRequest, injectWindow, setOperatorSwitch, removeSignal x3,
clearHaltSignals, userPaused, getContext), `GoalExplorerService` (clearHaltSignals, getContext, injectRequest x3),
`ProjectLauncher` (`haltReason`, with `held` and `awaitingGoal` -- step 3's). `TargetCatalog` reads
`AutobuilderService.GOAL_FULFILLED_REASON`.

**Commands that take the run lock and also edit the carried context or the halt flags** (owners: step 3's
`ProjectLifecycle`, T4-ML's input service). Each needs write access to the state above, so whichever step moves first
must give them a way to it:

- `cancelInput`, `decideConflict` (four overloads), `keepInput`: clear the pause and exhaustion reasons, set `CONTINUE`,
  `systemPaused = false`.
- `triggerCoverageReview`: the same clearing when work was injected.
- `forceReset`: resets the stop counters, `systemPaused`, `context = null`, then `run.requestedCycle()` (reentrant).
- Every command ends in `pointOutsideACycle(why)`, which writes a point with the carried `context`: `setRootGoal`,
  `bringInput`, `takeStatedInput`, `cancelInput`, `decideConflict`, `reopenConflict`, `keepInput`; and the cycle's halt
  and goal-fulfilled branches.

**Rewind (step 4, `RecoveryCoordinator`) writes the same state:** `settleAfterRewind` sets `context`, `systemPaused`,
`pauseEventEmitted`, `endReportWrittenThisEpisode`; `rewindAsOperator`, `finishInterruptedRestore` and
`performQueuedOperatorRewind` read `context.cycleName()`. Step 4 comes before step 5, so step 4 must decide how
`RecoveryCoordinator` reaches the carried context while it still lives in the service.

**The checkpointed state (`stateKey` "runBrakes", `AutobuilderService.Snapshot`) mixes three owners** and must be split:
the stop counters (`consecutiveSubgoalExhaustionsWithoutMerge`, `consecutiveStagnatingCyclesWithoutMerge`,
`lastEvaluatedScore`, `consecutiveZeroWorkCycles`, `consecutivePlannerEmptyOutputCycles`, `subgoalRetryCount`) go to
`StopPolicy` (T4-MF), `cyclesSincePreserve` to `RecoveryCoordinator` (preservation), the halt flags to
`RunCoordinator`. Points written before the split carry them under "runBrakes" together: each new holder must still
read its fields from that key (the `@JsonIgnoreProperties` precedent on `Snapshot` covers names that are dropped).
`restoreState` also clears `pausedWithoutScheduler`, which is not captured.

**Temporary seams of step 2 that step 5 removes:**

- `RunCoordinator` looks the service up lazily (`ObjectProvider<AutobuilderService>`, and a `Supplier` constructor for
  tests) because the service takes the lock from it. With the cycle in `CycleCoordinator` this becomes a plain
  constructor dependency, and the service's package-private `runCycle(boolean)` and `backingOff()` go.
- `ArchitectureRulesTest.cycleStarterRule` names `AutobuilderService.runCycle`; retarget it to `CycleCoordinator`'s run
  method (fixture `core.service.CycleStartedAroundTheCoordinator`).
- Tests: `testsupport.AutobuilderServiceBuilder` wires a real `RunCoordinator` over the service it builds;
  `testsupport.Run` reaches the coordinator and its lock by reflection; `testsupport.Settings.replace` sets the settings
  of both by reflection; about 80 test calls start a cycle as `Run.of(service).tick()`; three tests call
  `runAutobuilderCycleLocked` by reflection (`AutobuilderServiceRewindWiringTest`, `AutobuilderServiceQueuedRewindTest`
  x2) and many set the service's fields by name (`context`, `startRefused`, ...).

**Open decisions this step touched** (see "Open decisions for the user"): the T1-GC backoff -- `RunCoordinator.tick`
asks `service.backingOff()` before the lock, the backoff's state (`consecutiveContextFailures`,
`contextRetryNotBefore`, `clock`) stays in the service; the scheduler -- `@Scheduled` is on `RunCoordinator.tick`, so
the tick is Spring's (T4-MS's A8, a project without Spring Boot, would need a plain driver calling `tick`).

**Step 3 (2026-12-21, `05193ed1`) took over:** `runFirstCycle` and the start state (`startRefused`,
`awaitingGoal`, `firstCycleWhenReady`) are `ProjectLifecycle`'s, with the start decision and actions (`start`,
`performStart`), Continue's restore (`continueProject`), the inherited-tree repair, the root goal's goal writes, the
reset on disk and opening and recovering the journal. `held`, `awaitingGoal` and `goalProvided` are read from it
(`AutobuilderController`, `ProjectLauncher`, the reverse-engineering job's release).

**Step 3 left, for step 5, because the run's state still lives in the service:**

- The appliers in `AutobuilderService`: `init` (`@PostConstruct`, calls `lifecycle.start()` and takes over what a
  Continue restored), `startNow` (run lock, `lifecycle.startNow`, takes over), `setRootGoal` (run lock,
  `lifecycle.setRootGoal`, writes the point), `forceReset` (run lock, `lifecycle.resetOnDisk`, clears the stop counters,
  `systemPaused` and `context`, then a requested cycle), `bootstrapOnce` (run lock, `init`), `continuedFrom` and
  `restoreOwnDecisions` (put the restored context, halt flags and the point's "runBrakes" into the service). With the
  state in `RunCoordinator` these become its, or `ProjectLifecycle` writes into it directly; the records
  `ProjectLifecycle.Continued` and `ProjectLifecycle.Started` exist only to carry the restored state across and can go
  then.
- One ordering changed with the split: Continue's restored context, halt flags and recorded decisions are now taken over
  after the whole start (seed, kernel initialization, adoption records, inherited-tree repair) instead of in its middle.
  Checked 2026-12-21: nothing in between reads that state, and only the service writes points. Keep it so, or apply
  the state where the restore happens once it lives in `RunCoordinator`.
- Tests: `testsupport.AutobuilderServiceBuilder` builds a real `ProjectLifecycle` from the same collaborators (a test
  names each once); `testsupport.Run.lifecycleOf` and `Run.continueProject` (the lifecycle's restore, then the
  service's `continuedFrom`) reach it by reflection.
- The journal: `lifecycle.openProjectJournal()` and `lifecycle.recoverJournal()` are package-private and called from
  the service's cycle boundary (`enterCycleBoundary`) and from `finishInterruptedRestore` (step 4).

## What step 6 still needs (written 2026-12-22)

Step 6 waits for T4-ME steps 1-2 (the user's choice, 2026-12-22). What it has to settle and build then:

1. **Which calls are attempts.** Per the T4-ME inventory: each typed capability call, not each role. Candidates today:
   `BuiltInPlanner` (`PlanningCapability`), `BuiltInEvaluator` (`EvaluationCapability`), `BuiltInInterpreter`
   (`InterpretationCapability`), the merge synthesis (`MergeCapability`), and evolution, which is already an attempt
   through `JournalCandidateCapabilities`. Whatever else the inventory classes as a capability (verification, adoption,
   investigation, ...) joins as T4-ME registers it.
2. **Each one registered in the journal** (T4-ME step 2): registered, certified and promoted, with an executor actor,
   as `JournalCandidateCapabilities.installBuiltIn` does for evolution. The kernel's `Start` refuses a capability that
   is not.
3. **A kernel rule for an attempt that writes nothing.** Today's `Start` (`CapabilityExecutionHandlers.StartHandler`)
   requires the capability's permissions to be exactly `ARTIFACT_WRITE` and grants a write scope (`PROPOSE` on the
   artifacts). Planning, evaluation and interpretation write no candidate: they need an attempt with no write grant
   (for example a `WriteScope` of none, granting only the attempt's own resource). A kernel change, with its own
   tests; merge synthesis may fit the existing rule.
4. **Where `AttemptRunner` sits and what it takes over.** One class that starts, runs and finishes an attempt
   (id, deadline, budget, the `ExecutionContext` the provider gets, the finish status including `CANCELLED` on
   interrupt, the closing of abandoned attempts), called where each typed provider is called today (inside the
   roles until T4-ME step 4 removes them, then from the engine). `JournalCandidateCapabilities.ask`, `start`,
   `closeAbandonedAttempts` and the `finally` that finishes are its first version and move into it.
5. **Costs to state before building:** journal growth (an attempt writes `ExecutionRequested`, `AuthorityGranted`,
   `ExecutionStarted`, `ExecutionCompleted` -- with four or five calls a cycle that is 15-20 events a cycle; T4-MU's
   concern), and where a built-in's deadline and budget come from (evolution uses its `longestInvocation` and the
   certification's end).

**Built 2026-12-23 (`40e04a5f`).** `AttemptRunner` (`adapter`) starts, runs and finishes every attempt: evolution's
through `JournalCandidateCapabilities`, the other four through the `CapabilityRunner` port their hosts hold. The kernel
has `WriteScope.Nothing`: such an attempt is granted the right to run and no right to propose, and only a capability
that never asked to write gets it. The deadline is the capability's `longestInvocation`, now on `Capability`: the model's
longest ask times the asks one validated call may take. The finish records the kind of answer ("Plan", "Assessment",
"Unusable"). An answer nobody can use is a failed attempt and is still returned. A capability the journal holds but does
not allow is not asked, so revoking one takes effect; with no second planner or evaluator, that stops progress. With no
journal, no installed version or no active goal the call is made and logged as unrecorded. A capability asked by another
is part of the asking attempt (the user, 2026-12-22).

Field, run `2026-12-23_01-48-46` (firestarter, build `40e04a5f`): GOAL_FULFILLED in 6 cycles and 6.2 minutes, 23/23; 19 attempts
(6 evolution, 6 evaluation, 5 interpretation, 2 planner), all succeeded, none left open. One call unrecorded: the
interpretation after the root closed, where no goal is active any more. The merger was not asked (one version per file).
Attempt events are 60 of the journal's 336 KB, about 40 of them new with this step.

Its acceptance test is then: every capability call in a scripted cycle leaves a journaled start and finish with its
result, and a substitute provider (T4-ME's scripted one) is attempted the same way.

## Dependencies

- T4-MD step 3 (closure evaluator) and T4-MF (stop policy) take halves of step 5.
- T4-ML moves the controller onto these owners as they appear.
- T4-MN first recommended (build-checked moves).

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Bytecode: only `RunCoordinator` calls the cycle coordinator's run method | One owner starts cycles | Yes (several paths in `AutobuilderService`) |
| Every role invocation in a scripted cycle leaves a journaled attempt start and finish with its result (superseded 2026-12-22: read "every capability call in the T4-ME catalogue" -- see "What step 6 still needs") | Attempts explicit | Yes (built-in roles are not attempts) |
| An operator pause, switch and rewind queued during a cycle apply at its boundary, in order (existing tests moved onto `RunCoordinator`) | Ordering preserved | -- |
| Each stop decision, given its recorded trigger state, is reached through `StopPolicy` alone (one test per decision, from today's tests) | Decisions apart from sequencing | Yes |
| No class holds a `@Value` run setting except `RunSettings` (bytecode or source check over the run packages) | Settings apart from state | Yes |
| T4-MA drivers (start, Continue, A -> B -> A, interrupted publication), scheduled and manual through one path, a field run | Behaviour preserved | -- |

**Status, 2026-12-22, after step 7:** the cycle-start rule (`ArchitectureRulesTest.onlyTheRunCoordinatorStartsACycle`,
on `CycleCoordinator.run`), the stop decisions (`StopPolicyTest`) and the settings rule
(`runSettingsAreBoundOnlyInRunSettings`) hold. Ordering: a pause during a cycle applied at its end
(`RunCommandTest`) and a queued rewind at the boundary (`RunQueuedRewindTest`) are tested; a pause, a switch and a rewind
queued together and applied in order is
(`RunQueuedRewindTest.aPauseASwitchAndARewindQueuedTogetherApplyInOrder`, 2026-12-23). Drivers: `kernel_checkpoint_restore.py` and
`kernel_project_switch.py` pass on the packaged jar with the T1-IH fix (`a156404c`); `kernel_cycle_baseline.py` and
`kernel_publication_recovery.py` failed since before T4-MC (T6-Z) and pass since 2026-12-23. Attempts: open (step 6; built the day after, see the end of "What step 6 still needs").

## Open decisions for the user

- None beyond T4-MF's (where the stop policy lives).
- Five jobs of today's cycle that no T4-M design places yet (found 2026-12-21 while drawing the before/after
  diagrams, by searching the design docs for each); to settle during steps 2-5:
  - The T1-GC backoff after a cycle that could not prepare its context (`AutobuilderService`): `RunCoordinator`'s,
    since it decides whether a cycle starts at all, or a stop decision for `StopPolicy`. Placed 2026-12-22 with 5c:
    `CycleCoordinator`'s, read by `RunCoordinator.tick`.
  - Settled 2026-12-23 (the user's "Yes, please" to finishing the three): the livelock detector and the ticking are the
    adaptive strategy's, as its own end of a cycle (`ExecutionStrategy.endCycle`, `SignalAging`; the checkpoint key
    `livelockDetector` unchanged). The interpretation stays where it is, before that end, so what it asks for still ages
    with the cycle; it is an attempt since step 6. The guards after a step stay in `CycleExecutor` as sequencing until
    T4-MF gives the strategy its own view of a step.
  - The livelock detector (T1-ET, its per-subgoal streak) and the guards after a step -- `SubgoalScopeGuard`,
    `EmptyDiffDetector`, scope thrash (`CycleExecutor`): sequencing or strategy.
  - Ticking and decaying the signals (`CycleExecutor.tickSignalsTracked`, `SignalLifetimeTracker`) once the roles no
    longer share the cycle context.
  - The run end report written at a halt (`RunEndReportService.write`, called from `AutobuilderService`): stop
    policy, recovery or the run coordinator. Decided 2026-12-22 (the user): `RunCoordinator`, with the pause event.
  - The interpretation after a cycle (`CycleExecutor` calls `InterpretationService.interpret`): an after-cycle
    effect of `CycleCoordinator`, or an attempt of its own.

## Log

- 2026-12-15: written.
- 2026-12-17: step 5's goal half done at `8985ed4c` (with T4-MD step 3); escalation and exhaustion ladder wait for `StopPolicy`.
- 2026-12-21: step 1 done at `568ad409` (`RunSettings`); five unplaced jobs added to the open decisions.
- 2026-12-21: step 2's first half done at `53c91663` (`RunCoordinator`); what it leaves for step 5 listed above.
- 2026-12-21: step 3 done at `05193ed1` (`ProjectLifecycle`); its appliers in the service and the changed order of
  Continue's take-over listed above.
- 2026-12-21: step 4 folded into step 5 at the user's word ("fold it into step 5 and do that instead"); step 5 planned
  (5a `StopPolicy`, step 4, 5b run state, 5c `CycleCoordinator`).
- 2026-12-21: 5a done (`StopPolicy`, four slices); progress and decisions in the step-5 plan.
- 2026-12-21: step 4 done at `e8567c7f` (`RecoveryCoordinator`); next 5b.
- 2026-12-22: 5b done at `7902e6c6` (run state in `RunCoordinator`); the end report's owner decided; next 5c.
- 2026-12-22: 5c done at `343ce60c` (`CycleCoordinator`, reporting back); step 5 complete; next step 6 (`AttemptRunner`).
- 2026-12-22: step 6 put after T4-ME steps 1-2 (the user); step 7 done at `d269db19` (`AutobuilderService` deleted).
- 2026-12-23: step 6 done (`40e04a5f`), the open points settled, every acceptance test holds; closed.
