# T4-MF design: two materially different strategies on one engine

Written 2026-12-15 at `8e39fd16` under M-J. Requirement R4 of [the reconciliation](../architecture-reconciliation.md).
Review section 2.C; proposal section 6.

## What is there now

`ExecutionStrategy.runCycle(context, engine)` takes the shared `CycleContextData` and the engine, picks roles from
`engine.agents()` and runs them with `engine.run`. `AdaptiveExecutionStrategy` (356 lines) is the only production
strategy; the second one is a listed-order test strategy. The stagnation breaker sits in `AutobuilderService`, the
tuning store is an optional input, and the run's stop decisions are in `AutobuilderService.runAutobuilderCycleLocked`
(T4-MC). The strategy receives the whole context and could, in principle, change anything on it.

## Target design

- **The strategy proposes, the engine executes.** A strategy gets a read-only `StrategyView` (the goal in scope,
  the capability catalogue from T4-ME, the cycle's observations so far, the run's signals and windows) and returns
  the next step: a capability to invoke with its typed input, or "end the cycle", or "stop the run" with a reason.
  The engine runs the step through `AttemptRunner` (T4-MC) and hands the result back as an observation. This keeps
  adaptivity (the strategy sees each result before choosing again) without handing it the context.
- **The strategy owns its decisions about continuing:** today's stop decisions (`StopPolicy` in T4-MC), the
  stagnation breaker and the tuning store become parts of the adaptive strategy; another strategy brings its own.
- **Second strategy, materially different (decision D1):** `WorkflowStrategy`, a deterministic workflow -- for the
  current subgoal: plan if it has no criteria, then evolve, evaluate, merge in that order; on a refusal retry up to
  N times, then give the subgoal up; no signals, no deliberation. The proposal lists it ("predictable development
  tasks"); it is also a yardstick: what the signal machinery adds over a plain loop is measurable for the first time.
- The kernel stays out of reach: the strategy holds no writer of goals, journal or tree; everything it causes goes
  through the engine and the capability contracts.
- Selection: `autobuilder.engine.strategy: adaptive | workflow`.

## Migration steps

1. `StrategyView` and the step/observation types; `AdaptiveExecutionStrategy` adapted to propose steps (the engine
   runs them); the frozen-state sweep shows the same role order on the recorded cycles.
2. Move the stop decisions, the stagnation breaker and tuning into the adaptive strategy (with T4-MC step 5).
3. `WorkflowStrategy`.
4. Delete the context-passing `runCycle(context, engine)` signature.

## Dependencies

- T4-ME: the engine dispatches capabilities, so a step names a capability, not an agent.
- T4-MC: `AttemptRunner` and the stop decisions taken out of `AutobuilderService`.

## Acceptance tests

| Test | Proves | Fails today? |
|---|---|---|
| Frozen-state sweep (`SignalPerturbationSweepTest`, 28 recorded states) gives the same role order and stop decisions under the adapted adaptive strategy | Default behaviour preserved | -- |
| A strategy cannot reach a goal, journal or tree writer (bytecode: strategy package depends only on the view and step types) | No bypass of kernel-governed transitions | Yes (it gets the whole context) |
| `WorkflowStrategy` unit tests: order, retries, give-up | The second strategy works | Yes (none exists) |
| A field run on the same versioned toy case with each strategy, through the same engine, capabilities and kernel checks; outcomes recorded side by side | Interchangeable in the real loop | Yes |
| Switching strategy is one configuration value; no code path checks which strategy runs (source check) | Configuration only | -- |

## Decisions (open until 2026-12-15; each recommended option accepted by the user)

- **D1, the second strategy:** the deterministic workflow (recommended: simplest materially different one, doubles
  as a yardstick), or the review's "exploratory, uncertainty-reducing" strategy (more interesting, needs a measure
  of uncertainty the loop does not have yet).

## Log

- 2026-12-15: written.
- 2026-12-15: the user accepted every recommended option of this design's open decisions ("Yes", on the index's table).
- 2026-12-24: step 1 done (`0be3732b`), with T4-ME step 4. A strategy gets a `StrategyView` and the names of the run's
  capabilities, opens a `CyclePlan` and names one `Step` after another; its signals go back as a value (`Signals`). The typed
  input of a step is built by the coordinator of the capability named, not by the strategy. The engine asks, `CycleSteps`
  carries out. Raising a build repair before a strategy chooses is the host's now. The frozen-state reports are the same.
  Not yet: a step that stops the run (step 2 brings its first user).
- 2026-12-24: step 2 done (`cf2547e9`). A strategy has two halves: `ExecutionStrategy` inside a cycle, `Continuation` between
  cycles, both chosen by `autobuilder.engine.strategy`. `AdaptiveContinuation` holds the streaks, the stagnation
  breaker's threshold, the retry and give-up answers and the requests for another plan; it reads a `StrategyView` and
  returns a `Stop`, a `Recovery` or signals, which `CycleCoordinator` applies. Two deviations from the target above:
  - **Not every stop is the strategy's.** A withdrawn verifier, criteria judge or test writer, a requirement no test
    answers, an unresolved diagnosis, the model endpoint away: these hold whichever strategy runs, so they stay in
    `StopPolicy`, now in `core.service`. The convergence brake (`RootConvergenceTracker`) stays its own owner (T4-MC).
  - **"Stop the run" is no `Step`.** Every stop there is, is judged after a cycle or on the last cycle's result, after
    work the engine does not see (the #NoDiff promotion). It is `Continuation`'s answer; a step type would have no user.
  - **Tuning:** the signal-decay parameters are read only by the adaptive strategy, the start windows included
    (`ExecutionStrategy.startCycle`, `StartSignals`). The store itself is read-only configuration other owners read too
    (acceptance floors, escalation thresholds), so it stays where it is.
  - The breaker's state is still a flag on the cycle's context, because planner, deliberation and interpretation read it.
  - Evidence: Suite 5,204 (32 skipped); the four kernel drivers pass (outputs in `~/.autobuilder/kernel-drivers/2026-12-24_cf2547e9/`); field `2026-12-24_14-06-39` (firestarter v3) GOAL_FULFILLED 23/23, 27 cycles, 28 min, 17 merges. Seen in that run: a retry (1 of 3), one stagnating cycle with both recovery requests reaching the next cycle, one planner answer with nothing new. Not seen, tests only: the breaker coming on, a give-up, a stop.
- 2026-12-24: step 3 built: `WorkflowStrategy`, both halves in one class because they share its one count (the cycles
  each subgoal has used). Readings of the target design where it left room:
  - **When it plans:** when no subgoal is in work, not when one lacks criteria. The planner adds subgoals only to an empty
    backlog, so planning on an item without criteria would change nothing.
  - **A retry is a cycle.** Every cycle that works on a subgoal counts, merged or not, unless it finishes the subgoal; so
    a subgoal that merges for ever without closing ends too. After 5 (configurable) the subgoal is reported exhausted, and
    the host's own check for finished work comes before the give-up, as for the adaptive strategy.
  - **No signals:** every request and window is dropped when a cycle starts. Inside a cycle the capabilities still issue
    and read them (evolution's divergent prompt after its own request, for one), and the host's handover of an exhausted
    subgoal is a request too.
  - **Shared with the adaptive strategy, so not part of a comparison:** the gates and the work items they raise, the
    convergence brake and rewind, interpretation's text in the prompts, the stuck layer.
- 2026-12-24: step 4 has nothing left to do: `runCycle(context, engine)` went with step 1.
- 2026-12-24: step 3 is `b97973d0`. Field `2026-12-24_15-24-48` (firestarter v3, `workflow`): STOPPED BY THE USER'S PC SHUTDOWN after 17 cycles, 11 merged, about 18 min, no error, no subgoal had used up its 5 cycles; 8/23 at 10 min, 23/23 for the tree it was stopped with, goal not closed. Not a finished run: a full one is owed.
