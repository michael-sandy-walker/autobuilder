package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.platform.CheckpointableState;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.core.engine.StopPolicy;
import org.springframework.stereotype.Service;

import com.walpro.autobuilder.core.init.StartMode;
import com.walpro.autobuilder.core.init.StartModeService;
import com.walpro.autobuilder.goal.CoverageReviewResult;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
@StateHolder(value = StateBucket.CAPTURE,
        note = "the run's brakes (\"runBrakes\"): the score plateau's last score, and the stop counters, the mid-run "
                + "preserve count and the pause episode it captures and restores for their owners")
public class AutobuilderService implements CheckpointableState {

    /** T4-MC step 2: the run lock, the run's state between cycles, the one way into a cycle. */
    private final RunCoordinator run;

    /** T4-MC step 3: how the run begins, Continue, the root goal, the reset on disk, the project journal. */
    private final ProjectLifecycle lifecycle;

    /** T4-MC step 5a: the stop counters, checkpointed under "runBrakes" through this service. */
    private final StopPolicy stopPolicy;

    /** T4-MC step 4: the mid-run preserve count, checkpointed under "runBrakes" through this service. */
    private final RecoveryCoordinator recovery;

    /** T4-MC step 5c: the cycle; its score-plateau score is checkpointed under "runBrakes" through this service. */
    private final CycleCoordinator cycles;

    private final com.walpro.autobuilder.goal.WorkItemIntake workItemIntake;
    private final com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker rootConvergenceTracker;

    /** T4-DQ: writes a point when the state changes outside a cycle. */
    private final com.walpro.autobuilder.core.checkpoint.CheckpointService checkpointService;

    // ---------------------------------------------------------------------------------
    // T4-DQ: checkpoint / rewind
    // ---------------------------------------------------------------------------------

    /**
     * The run-level brakes: every counter that decides promotion, division, escalation or halting,
     * plus the pause flags. This is the largest single block of decision-bearing state in the
     * loop and none of it was ever persisted — a run that was three zero-work cycles from a
     * deadlock escalation and one from a stagnation promotion would, without this, come back from
     * a rewind at zero on both.
     *
     * <p>{@code context} is absent: the cycle context has its own durable home
     * ({@code mutations/<cycleId>/meta.json}), which the checkpoint references rather than copies.
     * The interval and the limits are configuration ({@link RunSettings}).
     */
    // T4-MC step 5: this snapshot has three owners -- the stop counters StopPolicy's, cyclesSincePreserve
    // RecoveryCoordinator's, the pause episode RunCoordinator's; points carry them under "runBrakes" together, so this
    // service still captures and restores them (docs/architecture/T4-MC.md, "What step 5 takes over from step 2").
    // T4-MK: "consecutiveSameFingerprintCycles" went with the T2-CD promotion (2026-12-10); checkpoints written before
    // still carry it.
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties({"consecutiveSameFingerprintCycles"})
    public record Snapshot(int cyclesSincePreserve,
                           int consecutiveSubgoalExhaustionsWithoutMerge,
                           int consecutiveStagnatingCyclesWithoutMerge,
                           double lastEvaluatedScore,
                           int consecutiveZeroWorkCycles,
                           int consecutivePlannerEmptyOutputCycles,
                           java.util.Map<String, Integer> subgoalRetryCount,
                           boolean systemPaused,
                           boolean pauseEventEmitted,
                           boolean endReportWrittenThisEpisode) {}

    @Override
    public String stateKey() {
        return "runBrakes";
    }

    @Override
    public Object captureState() {
        StopPolicy.Counters stop = stopPolicy.counters();
        RunCoordinator.Episode episode = run.episode();
        return new Snapshot(recovery.cyclesSincePreserve(), stop.consecutiveSubgoalExhaustionsWithoutMerge(),
                stop.consecutiveStagnatingCyclesWithoutMerge(), cycles.lastEvaluatedScore(), stop.consecutiveZeroWorkCycles(),
                stop.consecutivePlannerEmptyOutputCycles(), stop.subgoalRetryCount(),
                episode.systemPaused(), episode.pauseEventEmitted(), episode.endReportWrittenThisEpisode());
    }

    @Override
    public void restoreState(com.fasterxml.jackson.databind.JsonNode state,
                             com.fasterxml.jackson.databind.ObjectMapper mapper) {
        recovery.restoreCyclesSincePreserve(0);
        cycles.restoreLastEvaluatedScore(Double.NaN);
        stopPolicy.restore(null);
        run.restoreEpisode(null);
        if (state == null || state.isNull()) return;
        Snapshot snapshot = mapper.convertValue(state, Snapshot.class);
        recovery.restoreCyclesSincePreserve(snapshot.cyclesSincePreserve());
        cycles.restoreLastEvaluatedScore(snapshot.lastEvaluatedScore());
        stopPolicy.restore(new StopPolicy.Counters(snapshot.consecutiveZeroWorkCycles(),
                snapshot.consecutivePlannerEmptyOutputCycles(), snapshot.consecutiveStagnatingCyclesWithoutMerge(),
                snapshot.consecutiveSubgoalExhaustionsWithoutMerge(), snapshot.subgoalRetryCount()));
        run.restoreEpisode(new RunCoordinator.Episode(snapshot.systemPaused(), snapshot.pauseEventEmitted(),
                snapshot.endReportWrittenThisEpisode()));
    }









    /**
     * The start at boot: {@link ProjectLifecycle#start} decides and does it; what a Continue restored is taken over here:
     * this service's own decisions, and the carried context and pause into {@link RunCoordinator}.
     */
    @PostConstruct
    public void init() throws IOException {
        lifecycle.start().ifPresent(this::continuedFrom);
    }

    /**
     * T4-DP slice 4: release a held run and start it in {@code requested} ({@link ProjectLifecycle#startNow}), under the
     * run lock, so a release cannot interleave with a pause, a rewind or an input that holds it.
     *
     * @return the decision that was acted on, or the refusal that stopped it
     */
    public StartModeService.Decision startNow(StartMode requested) throws IOException {
        run.lockForCommand();
        try {
            var started = lifecycle.startNow(requested);
            if (started.continued() != null) continuedFrom(started.continued());
            return started.decision();
        } finally {
            run.release();
        }
    }

    /**
     * T4-CQ: the root goal of an adopted project, set by the operator ({@link ProjectLifecycle#setRootGoal}), under the
     * run lock and with a point written so a Continue finds the goal.
     *
     * @return the new root goal's id
     * @throws IllegalStateException when the run already has a root goal
     */
    public String setRootGoal(String goalText) {
        run.lockForCommand();
        try {
            String goalId = lifecycle.setRootGoal(goalText);
            pointOutsideACycle("a root goal was set");
            return goalId;
        } finally {
            run.release();
        }
    }

    /**
     * T4-EG: takes over what a Continue restored ({@link ProjectLifecycle.Continued}): the service's own decisions from
     * the point, the carried cycle context the next tick reads, and the halt flags. Only leaving is taken back: a
     * person's stop is lifted, so a loop that was running runs on; a halt the loop reached itself stays as it was.
     */
    private void continuedFrom(ProjectLifecycle.Continued continued) {
        List<String> failures = new java.util.ArrayList<>(continued.failures());
        restoreOwnDecisions(continued.point(), failures);
        boolean stoppedByAPerson = run.continueFrom(continued.restored());
        rootConvergenceTracker.resyncAfterRewind();
        log.warn("T4-EG: continued from {} as it was left{}{}", continued.at(),
                stoppedByAPerson ? " -- the stop lifted" : run.isPaused() ? " -- halted, as it was" : "",
                failures.isEmpty() ? "" : "; " + failures);
    }

    /**
     * T4-EG: this service's own decisions, from the point. At boot a Continue runs inside this bean's creation
     * ({@code init} starts the first cycle), and the state manifest cannot hand over a bean that is still being created
     * (field, 2026-11-04: "autobuilderService: unresolvable -- currently in creation"), so the service took its pause
     * flags and streaks fresh and re-ran a fulfilled terminal. Restored here, and the rewind's reports about it are
     * dropped once what was restored equals what the point recorded.
     */
    private void restoreOwnDecisions(com.walpro.autobuilder.run.checkpoint.CheckpointRecord point, List<String> failures) {
        Object own = point.holders() == null ? null : point.holders().get(stateKey());
        if (own == null) return;
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode recorded = mapper.valueToTree(own);
        restoreState(recorded, mapper);
        // As values, not as JSON: the point writes a NaN score as the string "NaN", a fresh tree as a number.
        if (mapper.convertValue(recorded, Snapshot.class).equals(captureState())) {
            failures.removeIf(f -> f.startsWith("autobuilderService: unresolvable") || f.endsWith("holder:" + stateKey())
                    || f.endsWith("holder:autobuilderService"));
        }
    }


    public void bootstrapOnce() {
        // T1-FD: bootstrap resets/seeds filesystem + goal state — serialize behind any running
        // cycle (same blocking semantics as forceReset; a deliberate heavyweight user action).
        run.lockForCommand();
        try {
            init(); // respects reset-on-start flag and existing bootstrap logic
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            run.release();
        }
    }

    /**
     * Force a full system reset: purges the goal graph, wipes mutation/output/snapshot folders,
     * re-reads {@code bootstrap/seed.txt} as the new root goal, then runs a fresh cycle. Used by
     * the graph browser's "Reset" button so the loop can be restarted without restarting the JVM.
     */
    public void forceReset() {
        run.lockForCommand();
        try {
            lifecycle.resetOnDisk();

            stopPolicy.restore(null);
            cycles.restoreLastEvaluatedScore(Double.NaN);
            run.reset();
            run.requestedCycle();   // reentrant: the fresh cycle runs under the lock the reset took
        } catch (IOException e) {
            throw new RuntimeException(e);
        } finally {
            run.release();
        }
    }

    /**
     * Runs a coverage retrospective against the root goal and injects any missing features
     * as new first-wave subgoals.  If gaps are found, clears SYSTEM_PAUSED and GOAL_EXHAUSTED
     * from the cycle context so the scheduler can resume.
     *
     * @return list of injected feature descriptions; empty if no gaps found
     */
    /**
     * T4-EC slice 4: a project brought in between cycles, under the lock a cycle holds. T4-EG: it lands pending, and the
     * loop holds until it is kept (then goes on from the new state) or cancelled.
     */
    public com.walpro.autobuilder.core.merge.ProjectInputService.Report bringInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs,
            com.walpro.autobuilder.core.merge.ProjectInputService.Request request) throws IOException {
        run.lockForCommand();
        try {
            var report = inputs.bring(request);
            pointOutsideACycle("an input was brought in");
            return report;
        } finally {
            run.release();
        }
    }

    /**
     * T4-ES: the project's next input, stated in words, taken between cycles under the lock a cycle holds. It lands at
     * once (it moves no file): the loop goes on from the goal tree as it then stands.
     */
    public com.walpro.autobuilder.core.coldread.StatedInputService.Report takeStatedInput(
            com.walpro.autobuilder.core.coldread.StatedInputService inputs, String text, String by) throws IOException {
        run.lockForCommand();
        try {
            var report = inputs.take(text, by);
            rootConvergenceTracker.inputArrived();
            pointOutsideACycle("an input was stated");
            return report;
        } finally {
            run.release();
        }
    }

    /** T4-EG: a pending import cancelled between cycles, under the lock a cycle holds. */
    public com.walpro.autobuilder.run.goal.InputEvent cancelInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String by) throws IOException {
        run.lockForCommand();
        try {
            var event = inputs.cancel(id, by);
            rootConvergenceTracker.inputArrived();
            run.resumeAfterInput();
            pointOutsideACycle("an import was cancelled");
            return event;
        } finally {
            run.release();
        }
    }

    /** T4-EC slice 5: a conflict decided between cycles, under the lock a cycle holds. */
    public com.walpro.autobuilder.run.goal.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by) throws IOException {
        return decideConflict(inputs, id, decision, by, null);
    }

    /** T4-ED: as above, with the operator's own resolution for an {@code own} decision. */
    public com.walpro.autobuilder.run.goal.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution) throws IOException {
        return decideConflict(inputs, id, decision, by, resolution, null);
    }

    /** T4-EY: as above, with whose words the decision is (the model's suggestion taken unedited, or the operator's). */
    public com.walpro.autobuilder.run.goal.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution, Boolean suggested) throws IOException {
        return decideConflict(inputs, id, decision, by, resolution, suggested, null);
    }

    /** T1-GX: as above, with the side an own merge of a file both projects have starts from (null: a combination). */
    public com.walpro.autobuilder.run.goal.InputEvent decideConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String decision, String by,
            String resolution, Boolean suggested, String base) throws IOException {
        run.lockForCommand();
        try {
            var event = inputs.decide(id, decision, by, resolution, suggested, base);
            run.resumeAfterInput();
            pointOutsideACycle("a conflict was decided");
            return event;
        } finally {
            run.release();
        }
    }

    /**
     * T4-EY: a decision of a pending import opened again, between cycles under the lock a cycle holds (T4-ML: it took
     * only the input service's own monitor, and wrote no point, so a Continue found the decision still made).
     */
    public com.walpro.autobuilder.run.goal.InputEvent reopenConflict(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String by) throws IOException {
        run.lockForCommand();
        try {
            var event = inputs.reopen(id, by);
            pointOutsideACycle("a conflict decision was reopened");
            return event;
        } finally {
            run.release();
        }
    }

    /** T4-EG: a pending import kept, between cycles, under the lock a cycle holds; the project is continued from here. */
    public com.walpro.autobuilder.run.goal.InputEvent keepInput(
            com.walpro.autobuilder.core.merge.ProjectInputService inputs, String id, String by) {
        run.lockForCommand();
        try {
            var event = inputs.keep(id, by);
            // Kept, it is the project: the loop goes on from the new state, a finished project included.
            rootConvergenceTracker.inputArrived();
            run.resumeAfterInput();
            pointOutsideACycle("an import was kept");
            return event;
        } finally {
            run.release();
        }
    }

    /**
     * T4-EG: the state changed outside a cycle, so a Continue must find it as it is now: a point, with the carried
     * context the next tick reads. Without one the newest point is the end of the last cycle, from before the change.
     */
    private void pointOutsideACycle(String why) {
        checkpointService.writePoint(run.getContext().orElse(null), why);
    }

    public CoverageReviewResult triggerCoverageReview() {
        run.lockForCommand();
        try {
            CoverageReviewResult result = workItemIntake.triggerManualCoverageReview();
            if (!result.injected().isEmpty() && run.getContext().isPresent()) {
                run.clearHaltsForInjectedWork();
                log.info("coverage-review: cleared SYSTEM_PAUSED + goal-exhausted reason — loop will resume on next cycle");
            }
            return result;
        } finally {
            run.release();
        }
    }
}
