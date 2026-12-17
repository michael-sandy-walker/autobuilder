package com.walpro.autobuilder.core.lifecycle;

import com.walpro.autobuilder.platform.CheckpointableState;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;

import com.walpro.autobuilder.goal.GoalPlannerService;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.walpro.autobuilder.run.CycleContextData;
/**
 * T4-I (root-scoped slice): the convergence brake — detects <i>activity without convergence</i>.
 *
 * <p>Every existing termination brake is activity-based and resets on any merge, injection, or
 * fresh subgoal (T1-EB zero-work, T1-EI planner-empty-output, per-parent exhaustion). A run in
 * productive churn — merges landing, files written, real subgoals injected each replan, but no
 * net progress sticking at the root — resets all of them forever (observed 2026-06-08: 9 merges,
 * build flapping 43 OK / 145 ERROR, Loans never converged, no brake fired).
 *
 * <p>This tracker watches the one measure the planner cannot reset by renaming or re-decomposing
 * work: {@link GoalPlannerService#countCompletedSubgoalsWithMerges()} — completed subgoals that
 * carried at least one merge. A merge alone does <b>not</b> reset the stall counter; only that
 * count increasing does. When the count fails to increase for
 * {@code autobuilder.deadlock.root-convergence-cycle-limit} consecutive cycles, the loop halts
 * through the existing {@code GOAL_EXHAUSTED + SYSTEM_PAUSED} path (same shape as the T1-EB and
 * T1-EI halts).
 *
 * <p>A decrease in the count (goal-tree reset, new session in the same JVM) resynchronises the
 * baseline without firing.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@StateHolder(value = StateBucket.CAPTURE,
        note = "the progress counters and cycle/minute budgets decide when the run gives up")
public class RootConvergenceTracker implements CheckpointableState {

    /** Public so the cycle owner can recognise this brake's halt and offer the T4-DQ rewind. */
    public static final String HALT_SOURCE = "root-convergence-stall";

    private final GoalPlannerService goalPlannerService;
    private final com.walpro.autobuilder.goal.GoalProgression goalProgression;

    /** T2-EQ: optional — absent means packaging is not verified before the halt (prior behaviour). */
    @Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.build.PreHaltPackagingCheck preHaltPackagingCheck;

    /** T4-DY slice B: a flat root is reported to the one home for "stuck"; optional in narrow tests. */
    @Setter
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.stuck.StuckLayer stuckLayer;

    /** Consecutive cycles without root progress before the loop halts for review. */
    @Setter
    @Value("${autobuilder.deadlock.root-convergence-cycle-limit:20}")
    private int cycleLimit = 20;

    /**
     * T2-FH: the run's declared time budget in minutes, so the brake can tell "stop this waste"
     * from "stop this run with most of its budget unspent". Zero means no budget was declared and
     * the brake makes no claim about time — the trend test still applies.
     */
    @Setter
    @Value("${autobuilder.run.budget-minutes:0}")
    private int budgetMinutes = 0;

    /**
     * T4-DQ: how much wider the mid-run grind window is than the brake's own. See
     * {@link #grinding()} for the field run that set it.
     */
    @Setter
    @Value("${autobuilder.rewind.mid-run-window-factor:1.5}")
    private double midRunWindowFactor = 1.5;

    private int lastProgressCount = 0;
    private int lastInjectionCount = 0;
    private int cyclesSinceProgress = 0;

    /**
     * T4-EC slice 7: an input arrived. The streak counted cycles without progress toward the purpose as it was; that stops
     * here by itself, as the rest of a run's record fades (refusals and recurrences are keyed to what they saw, and new
     * work has new keys). The budget and the merges per cycle stand: the run is the same run.
     */
    public void inputArrived() {
        cyclesSinceProgress = 0;
    }

    /** T2-FH: merges per cycle, the one measure that still varies inside a root-progress drought. */
    private final java.util.List<Integer> mergesPerCycle = new java.util.ArrayList<>();

    /** Wall clock, overridable so a test can spend a budget without spending the time. */
    @Setter
    private java.util.function.LongSupplier clock = System::currentTimeMillis;
    private long firstCycleAt = 0L;
    private int extensionsGranted = 0;

    /**
     * T4-DQ slice 3: the drought belonged to a path the run has just backed out of, so the
     * counters resync against the state it returned to rather than carrying the abandoned stretch
     * forward. Called by the cycle owner after a rewind — this class judges whether the run is
     * grinding and says so; what to DO about a halt is not its decision.
     */
    /**
     * T4-DQ: is this run grinding RIGHT NOW — a full window of cycles with nothing landing?
     *
     * <p>Separate from the halt edge on purpose, and the separation was earned in the field. The
     * brake asks its question only when it is about to stop the run, and measured over 115
     * recorded runs only 14 of them (12%) ever reach that point: 55 are killed by the harness
     * deadline, which runs no terminal code at all, and the rest end on exhaustion, a dead JVM or
     * a fulfilled goal. **None of the three runs T4-DQ was filed for reached the convergence
     * halt.** A response wired only to that halt is a response those runs would never have got.
     *
     * <p>The predicate requires a FULL window of history, which is what stops a rewind from
     * firing again on the cycle after one: {@code resyncAfterRewind} clears the series, so a fresh
     * path gets a whole window to prove itself before it can be judged. Without that requirement
     * an empty series would read as "nothing landing" and the loop would rewind every cycle.
     *
     * <p><b>The mid-run window is deliberately WIDER than the brake's own, and one field run
     * bought that margin.</b> Run {@code 2026-09-02_23-42-24} scored 23/23 — a complete artifact —
     * and its longest merge drought was NINETEEN cycles: its tail was closure and verification
     * work, which lands no merges and looks exactly like a grind from the merge series alone. At
     * the brake's window of 20 that run sat ONE cycle away from being rewound. The measured
     * populations are 13 and 19 cycles for runs that finished healthily against 42 and 60 for the
     * runs that ground to death, so the gap is real but the healthy side runs much closer to the
     * line than the first four-run reading suggested.
     *
     * <p>The factor keeps the trigger relative to the run's own configured environment rather than
     * introducing a second independent constant ([[feedback-relative-thresholds]]): it is a
     * multiple of the brake's window, not a number of its own. It is deliberately conservative in
     * one direction — a mid-run rewind spends cycles the run still has, where the halt-edge one
     * spends cycles it has already lost — so the halt-edge case stays at the brake's own window.
     */
    public boolean grinding() {
        int window = midRunWindow();
        if (mergesPerCycle.size() < window) return false;
        return ConvergenceTrend.assess(mergesPerCycle, window).windowMerges() == 0;
    }

    /**
     * The window the mid-run grind judgement is taken over — wider than the brake's, see
     * {@link #grinding()}.
     */
    public int midRunWindow() {
        return Math.max(cycleLimit, (int) Math.ceil(cycleLimit * midRunWindowFactor));
    }

    /** How long the run has been stalled — read by the halt-edge rewind decision for its trace. */
    public int cyclesSinceProgress() {
        return cyclesSinceProgress;
    }

    public void resyncAfterRewind() {
        lastProgressCount = goalPlannerService.countCompletedSubgoalsWithMerges();
        lastInjectionCount = goalPlannerService.countClosureEdgeInjections();
        cyclesSinceProgress = 0;
        mergesPerCycle.clear();
    }

    // ---------------------------------------------------------------------------------
    // T4-DQ: checkpoint / rewind
    // ---------------------------------------------------------------------------------

    /**
     * The brake's own accounting. {@code cycleLimit}, {@code budgetMinutes} and {@code clock} are
     * absent: the first two are configuration and identical either side of a rewind, and the third
     * is wall clock, which a rewind does not turn back — rewound time IS spent, and a brake that
     * forgot it would let a stuck run buy itself unlimited extensions by rewinding.
     */
    public record Snapshot(int lastProgressCount, int lastInjectionCount, int cyclesSinceProgress,
                           java.util.List<Integer> mergesPerCycle, int extensionsGranted) {}

    @Override
    public String stateKey() {
        return "rootConvergence";
    }

    @Override
    public Object captureState() {
        return new Snapshot(lastProgressCount, lastInjectionCount, cyclesSinceProgress,
                java.util.List.copyOf(mergesPerCycle), extensionsGranted);
    }

    @Override
    public void restoreState(com.fasterxml.jackson.databind.JsonNode state,
                             com.fasterxml.jackson.databind.ObjectMapper mapper) {
        lastProgressCount = 0;
        lastInjectionCount = 0;
        cyclesSinceProgress = 0;
        mergesPerCycle.clear();
        extensionsGranted = 0;
        if (state == null || state.isNull()) return;
        Snapshot snapshot = mapper.convertValue(state, Snapshot.class);
        lastProgressCount = snapshot.lastProgressCount();
        lastInjectionCount = snapshot.lastInjectionCount();
        cyclesSinceProgress = snapshot.cyclesSinceProgress();
        if (snapshot.mergesPerCycle() != null) mergesPerCycle.addAll(snapshot.mergesPerCycle());
        extensionsGranted = snapshot.extensionsGranted();
    }

    /**
     * Post-cycle hook. Returns the context unchanged while the root is progressing; returns it
     * with {@code GOAL_EXHAUSTED + SYSTEM_PAUSED} once the stall limit is reached.
     */
    public CycleContextData track(CycleContextData context) {
        if (firstCycleAt == 0L) firstCycleAt = clock.getAsLong();
        mergesPerCycle.add(context.merged() ? 1 : 0);
        int progressNow = goalPlannerService.countCompletedSubgoalsWithMerges();
        int injectionsNow = goalPlannerService.countClosureEdgeInjections();

        if (progressNow != lastProgressCount) {
            // Increase = real root progress. Decrease = tree reset/shrunk — resync, don't fire.
            // The injection baseline resyncs too: a same-cycle injection must not linger as a
            // stale delta that false-resets a genuine stall many cycles later.
            lastProgressCount = progressNow;
            lastInjectionCount = injectionsNow;
            cyclesSinceProgress = 0;
            return context;
        }

        // Second progress class: the closure edge injected fresh required work. A gate injection
        // is measured distance-to-done (the ledger was otherwise clean and a gate named exactly
        // what is missing) — unfakeable by the planner, and about to be worked. Run 1 of
        // 2026-07-03 was paused 34 s after the package gate injected the entry-point work item;
        // the identical injection in run 4b was fixed in-loop and led to fulfillment. Bounded:
        // T1-DE drops GIVEN_UP-paraphrase re-injections, so a failing item cannot reset forever.
        if (injectionsNow != lastInjectionCount) {
            log.info("T4-I: closure edge injected {} new work item(s) since the last check — counting as root progress, not stall.",
                    injectionsNow - lastInjectionCount);
            lastInjectionCount = injectionsNow;
            cyclesSinceProgress = 0;
            return context;
        }

        cyclesSinceProgress++;
        if (cyclesSinceProgress >= cycleLimit) {
            // T2-EH / T4-I tuning: verify-before-pause. Before guillotining a near-complete
            // artifact, re-verify the active subgoals against the current code and promote those
            // that pass, then attempt root completion. If that completes the root or promotes any
            // subgoal (real progress the stall had been hiding), resync and continue rather than
            // halt — the fixed limit stops being a hard guillotine and becomes a verify checkpoint.
            com.walpro.autobuilder.goal.GoalProgression.VerifyBeforePauseResult verify =
                    goalProgression.verifyAndPromoteBeforePause(context);
            if (verify.madeProgress()) {
                int progressAfter = goalPlannerService.countCompletedSubgoalsWithMerges();
                // A promotion only breaks the stall if it moved the one measure the planner cannot
                // fake by re-promoting: the root completed, or a new completed-with-merge subgoal
                // appeared. A bare re-promotion that leaves the count flat is the non-halt
                // signature — the same leaf re-promoted every stall window while a structural
                // gate refuses closure, "completed-with-merge N -> N" (2026-07-07: this spun ~63
                // min before it was stopped by hand). Genuine promotion-driven progress is already
                // caught above when the count advances, so reaching here flat means there is
                // nothing to promote toward; fall through to the injection re-check and pause.
                if (verify.rootCompleted() || progressAfter > progressNow) {
                    log.info("T2-EH: verify-before-pause broke the convergence stall (rootCompleted={}, promoted={}, completed-with-merge {} -> {}) — not halting.",
                            verify.rootCompleted(), verify.promoted(), progressNow, progressAfter);
                    lastProgressCount = progressAfter;
                    lastInjectionCount = goalPlannerService.countClosureEdgeInjections();
                    cyclesSinceProgress = 0;
                    return context;
                }
                log.warn("T2-EH: verify-before-pause promoted {} subgoal(s) but the root metric is flat (completed-with-merge {} -> {}) — not a stall break; the promotion did not move the root (non-halt guard).",
                        verify.promoted(), progressNow, progressAfter);
            }
            // Verify-before-pause runs the completion edge, whose gates may have injected fresh
            // work items just now — madeProgress() only sees promotions, so re-check the
            // injection counter before halting on work the loop was handed this very cycle.
            injectionsNow = goalPlannerService.countClosureEdgeInjections();
            if (injectionsNow != lastInjectionCount) {
                log.info("T4-I: verify-before-pause promoted nothing, but the closure edge injected {} new work item(s) — not halting.",
                        injectionsNow - lastInjectionCount);
                lastInjectionCount = injectionsNow;
                cyclesSinceProgress = 0;
                return context;
            }
            // T2-EQ: last check before the run dies — can the build tool package this artifact at
            // all? The closure path owns that question, but it early-returns while any subgoal is
            // ACTIVE, which is precisely this state, so a stalling run never asked it (measured: 0
            // gate invocations in 65 cycles). A failure here is gate-measured, unfakeable work of
            // exactly the class already treated as progress above, so hand it to the loop and keep
            // going. Self-bounding: nothing is created while a build-fix item is already open.
            if (preHaltPackagingCheck != null
                    && preHaltPackagingCheck.rescueIfNotPackageable(context.cycleName())) {
                log.info("T2-EQ: the artifact does not package — repair work item injected at the halt edge; not halting.");
                lastInjectionCount = goalPlannerService.countClosureEdgeInjections();
                cyclesSinceProgress = 0;
                return context;
            }
            // T2-FH: the drought is real, but is the run grinding or still working? Root progress
            // is zero here by construction, so the question is asked of the measure that still
            // varies: merges landing in the window just elapsed, against the run's own history.
            ConvergenceTrend.Assessment trend = ConvergenceTrend.assess(mergesPerCycle, cycleLimit);
            if (trend.stillLandingWork() && budgetAllowsAnotherWindow()) {
                extensionsGranted++;
                log.warn("T2-FH: root progress is stalled at {} for {} cycles, but work is still landing — {} merge(s) in the window ({} per cycle, against {} per cycle earlier). Granting another window (extension {}); not halting.",
                        progressNow, cyclesSinceProgress, trend.windowMerges(),
                        String.format("%.2f", trend.windowRate()), String.format("%.2f", trend.earlierRate()),
                        extensionsGranted);
                cyclesSinceProgress = 0;
                return context;
            }
            log.error("T4-I: root convergence stall — {} consecutive cycles without a new completed-with-merge subgoal (count frozen at {}); verify-before-pause found nothing to promote. T2-FH: {} merge(s) landed in that window ({} per cycle, against {} per cycle earlier){}. Pausing for review.",
                    cyclesSinceProgress, progressNow, trend.windowMerges(),
                    String.format("%.2f", trend.windowRate()), String.format("%.2f", trend.earlierRate()),
                    trend.stillLandingWork() ? " — work was still landing, but the budget cannot fund another window" : "");
            // T5-BF follow-up: the system_paused behaviour event is emitted at the single
            // AutobuilderService home (post-cycle, same tick) off the pausedReason below.
            return context
                    .withGoalExhaustedReason(HALT_SOURCE)
                    .withPausedReason(HALT_SOURCE);
        }
        if (cyclesSinceProgress * 2 >= cycleLimit) {
            log.warn("T4-I: no root progress for {} cycles (limit {}); completed-with-merge subgoals frozen at {}",
                    cyclesSinceProgress, cycleLimit, progressNow);
            // T4-DY slice B: half the window is spent -- the operator hears it now, while the run can
            // still act on an answer, not only at the halt.
            if (stuckLayer != null) {
                stuckLayer.report(com.walpro.autobuilder.run.StuckObservation.Source.FLAT_ROOT,
                        "the root has not moved for half its window: completed subgoals frozen at " + progressNow,
                        java.util.List.of());
            }
        }
        return context;
    }

    /**
     * T2-FH: whether the run can still pay for another window, measured in its OWN cycle
     * durations rather than a fixed number of minutes — a slow run's window costs more wall time
     * than a fast one's, and the brake must not pretend otherwise
     * ([[feedback-relative-thresholds]]).
     *
     * <p>An undeclared budget grants the window: the loop was given no deadline to respect, and
     * inventing one here would be the fixed constant this ticket exists to remove.
     */
    private boolean budgetAllowsAnotherWindow() {
        if (budgetMinutes <= 0) return true;
        if (mergesPerCycle.isEmpty()) return false;
        long elapsedMs = clock.getAsLong() - firstCycleAt;
        long remainingMs = budgetMinutes * 60_000L - elapsedMs;
        long meanCycleMs = elapsedMs / mergesPerCycle.size();
        long windowCostMs = meanCycleMs * cycleLimit;
        if (remainingMs > windowCostMs) return true;
        log.info("T2-FH: work is still landing, but {} min of budget leaves no room for another {}-cycle window at this run's own pace ({} s per cycle).",
                remainingMs / 60_000L, cycleLimit, meanCycleMs / 1000);
        return false;
    }
}
