package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.build.OperatorSuiteMeasure;
import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.RewindPolicy;
import com.walpro.autobuilder.core.checkpoint.RewindService;
import com.walpro.autobuilder.core.engine.StopPolicy;
import com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker;
import com.walpro.autobuilder.core.persistence.PreservedArtifactService;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.CycleResultState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.Optional;

/**
 * T4-MC step 4: every way the run goes back to a point -- the operator's rewind (at once or queued for the boundary), a
 * journaled restore the JVM stopped in the middle of, the rewind the policy takes when the run grinds or is about to
 * halt, the settle onto the best path at a halt -- and the preserve of the best tree while the run goes on.
 *
 * <p>A rewind's restore puts every state holder back; what it cannot put back is the carried cycle context, which is not
 * a holder. Each rewind here returns that half as a {@link Settled}: the context the next cycle starts from and whether a
 * person's pause stands. Whoever holds the context at the time writes it into {@link RunCoordinator}: the coordinator
 * itself for the operator's rewind made between cycles, the cycle for the rest, which happen inside one.
 *
 * <p>Holds the count of merged cycles since the last mid-run preserve. It is checkpointed with the run's other brakes,
 * under the service's "runBrakes" ({@link #cyclesSincePreserve()} and {@link #restoreCyclesSincePreserve}), so points
 * written before read unchanged.
 *
 * <p>Owns the count of merged cycles since the last preserve. Reads the stop policy, the restorable points. Commands
 * a rewind, a preserve of the best tree.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "merged cycles since the last mid-run preserve; captured and restored with the run's brakes (\"runBrakes\")")
public class RecoveryCoordinator {

    private final RunSettings settings;
    private final RewindService rewindService;
    private final RewindPolicy rewindPolicy;
    private final RootConvergenceTracker rootConvergenceTracker;
    private final StopPolicy stopPolicy;
    private final ProjectLifecycle lifecycle;
    private final PreservedArtifactService preservedArtifactService;
    private final OperatorSuiteMeasure suiteMeasure;

    /** Merged cycles since the last mid-run preserve. */
    private int cyclesSincePreserve;

    /**
     * What a rewind leaves for the run's state: the context the next cycle starts from, and whether a person's pause
     * stands (then the pause episode's flags stand too, so the pause is not announced, preserved and reported again).
     */
    public record Settled(CycleContextData context, boolean userPaused) {
    }

    /** An operator's rewind: the restore's result, and the settled state when it was performed. */
    public record OperatorRewind(RewindService.Result result, Settled settled) {
    }

    // ---- the policy's rewinds ---------------------------------------------------------------------------------

    /**
     * T4-DQ slice 3, MID-RUN: the run is grinding — a full window with nothing landing — so return to a point where
     * work was still landing rather than carrying on down a path that has stopped producing. When the loop went back
     * the caller must END THE CYCLE: the rest of the post-cycle tail describes the path just abandoned.
     *
     * <p>This entry point exists for the runs that never reach any terminal code at all. 55 of the 115 recorded runs
     * die on the harness deadline, which is a SIGTERM — no halt, no end report, no chance to reconsider. For those,
     * mid-run is the only moment there is.
     */
    Optional<Settled> rewindIfGrinding(CycleContextData current) {
        if (current == null || !rootConvergenceTracker.grinding()) return Optional.empty();
        return attemptRewind(current, "a full window of cycles landed nothing");
    }

    /**
     * T4-DQ slice 3, AT THE HALT: the run has decided to stop, for whatever reason. Before it does, is there a point
     * that landed work and has not been explored?
     *
     * <p><b>Ungated on the reason, and the field is why.</b> The first cut consulted the rewind only when the
     * convergence brake was halting, which reaches 14 of 115 recorded runs. Widening it to the grind caught more, and
     * then a forced run died at cycle 4 on {@code exhaustion-runaway} — a THIRD path to the same place, with the same
     * question worth asking and nobody asking it. Every honest halt funnels through this one branch, so the question
     * belongs here rather than at each reason in turn ([[feedback-one-invariant-one-home]]).
     *
     * <p>Only the halts that judge the PATH ({@link StopPolicy#rewindsInsteadOfHalting}, T1-GP). A pause a person
     * asked for, a question the loop put to a person, and a suspension waiting on the endpoint (T1-FL) say nothing
     * about this path being bad; backing up to keep working would override the person or discard good work over a
     * blip.
     */
    Optional<Settled> rewindBeforeHalting(CycleContextData current) {
        if (current == null) return Optional.empty();
        String reason = current.pausedReason();
        if (!stopPolicy.rewindsInsteadOfHalting(reason)) return Optional.empty();
        return attemptRewind(current, "the run was about to halt (" + reason + ")");
    }

    /**
     * Ask the policy, and if it went back, clear the halt this cycle raised so the run continues. The policy owns the
     * bounds — how many rewinds a run gets, and which fork points remain unexplored — so neither caller needs to know
     * them.
     */
    private Optional<Settled> attemptRewind(CycleContextData current, String why) {
        var rewound = rewindPolicy.considerRewindInsteadOfHalting(
                current.cycleName(), rootConvergenceTracker.cyclesSinceProgress());
        if (rewound.isEmpty()) return Optional.empty();
        Settled settled = settle(current, rewound.get().carriedContext(), false);
        log.warn("T4-DQ: cycle {} ends at the rewind ({}) — the remainder of its post-cycle work "
                + "describes the path that was just backed out of.", current.cycleName(), why);
        return Optional.of(settled);
    }

    /**
     * T4-DQ slice 4: the run is ending honestly, so settle it on the path that got furthest. One-shot, shared with the
     * rewind policy's own settle when exploration runs out mid-run: an unguarded adoption here re-adopted on every
     * tick, because the adoption's rewind un-pauses the loop and the next tick halts again.
     */
    void settleAtHalt(String atCycleId) {
        rewindPolicy.settleAtHalt(atCycleId);
    }

    // ---- the operator's rewinds and the interrupted restore ---------------------------------------------------

    /**
     * T4-DQ: an operator asked the loop to return to {@code toCycleId}; the caller holds the run lock. Four operator
     * rewinds in a row once each restored cleanly and were each undone within ten milliseconds: the checkpoint's
     * holders put the pause back to false, the untouched context still said {@code GOAL_FULFILLED}, and the next tick
     * re-ran the fulfilled terminal. No cycle ever ran from the restored state -- hence the settled context.
     *
     * <p>A pause the person asked for is kept: rewinding is not the same as resuming.
     */
    OperatorRewind rewindAsOperator(CycleContextData current, String toCycleId, CacheMode mode) {
        var result = rewindService.rewindTo(toCycleId, mode, "operator", at(current, toCycleId));
        return new OperatorRewind(result, result.performed() ? settle(current, result.carriedContext(), true) : null);
    }

    /** T4-EL: performs an operator rewind that was queued for the cycle boundary. Caller holds the lock. */
    Optional<Settled> performQueuedOperatorRewind(CycleContextData current, RunCoordinator.QueuedRewind queued) {
        String at = at(current, queued.toCycleId());
        var result = rewindService.rewindTo(queued.toCycleId(), queued.mode(), "operator", at);
        if (!result.performed()) {
            log.warn("T4-EL: the queued operator rewind to {} was refused at the boundary: {}",
                    queued.toCycleId(), result.refusedBecause());
            return Optional.empty();
        }
        Settled settled = settle(current, result.carriedContext(), true);
        log.warn("T4-EL: queued operator rewind performed at the cycle boundary -- back to {} from {}",
                queued.toCycleId(), at);
        return Optional.of(settled);
    }

    /**
     * T4-KO: finishes a journaled restore that began and did not end. An interrupted publication is settled first;
     * then the same restore runs again, and each of its steps leaves alone what already holds. When the point can no
     * longer be restored, the mark is dropped and said loudly: the journal is consistent, but not the point's state.
     * Caller holds the lock; present when the restore was finished.
     */
    Optional<Settled> finishInterruptedRestore(CycleContextData current) {
        var pending = rewindService.interruptedRestore();
        if (pending.isEmpty()) return Optional.empty();
        try {
            lifecycle.recoverJournal();
        } catch (IOException e) {
            throw new UncheckedIOException("The project must recover its journal before finishing the restore", e);
        }
        var restore = pending.get();
        var result = rewindService.rewindTo(restore.toCycleId(), restore.mode(), restore.trigger(),
                at(current, restore.toCycleId()));
        if (!result.performed()) {
            rewindService.abandonInterruptedRestore();
            log.warn("T4-KO: the interrupted restore to {} could not be finished ({}) -- the project goes on from the "
                    + "state on disk, which is not that point's", restore.toCycleId(), result.refusedBecause());
            return Optional.empty();
        }
        Settled settled = settle(current, result.carriedContext(), true);
        log.warn("T4-KO: the interrupted restore to {} was finished", restore.toCycleId());
        return Optional.of(settled);
    }

    /** The cycle the loop is at, for the rewind's trace; the target when no cycle has run. */
    private static String at(CycleContextData current, String toCycleId) {
        return current != null && current.cycleName() != null ? current.cycleName() : toCycleId;
    }

    /**
     * The half of a rewind that the checkpoint cannot carry. The restore puts every holder back, but the cycle context
     * the next tick reads is not a holder: it is the record of the cycle that just RAN, on the path that was just
     * backed out of. Left alone, its result state is re-processed as though it had just happened — a
     * {@code GOAL_FULFILLED} pauses the loop again, a {@code GOAL_EXHAUSTED} raises the exhaustion halt again — and
     * the restored state never gets a cycle. So the context is settled to "continue from here": no halt reason, no
     * exhaustion reason, result {@code CONTINUE}, the same reading the run had when it finished the cycle the
     * checkpoint was taken at. One home for the policy's rewind and the operator's.
     *
     * <p>Which context gets settled matters as much as the settling. The checkpoint captures the carried context as it
     * stood when the point was taken (T4-DQ, 2026-09-14), and that is what the next tick should read: its
     * consecutive-cycle streaks, relayed rejection reasons and build observations describe the restored tree. Settling
     * the CURRENT context instead hands the restored tree a description of the path just backed out of, and restarts
     * every streak from zero. The current context remains the fallback for a point that carries none.
     *
     * @param current       the context of the cycle being backed out of — judged for a user pause, and settled from
     *                      only when {@code restored} is null
     * @param restored      the checkpoint's carried context, or null when the point carries none
     * @param keepUserPause whether a pause a person asked for survives (the operator's rewind keeps it; the policy's
     *                      never fires under one — see {@link StopPolicy#rewindsInsteadOfHalting})
     * @return the context the next tick reads (null when there is none to settle) and whether a person's pause stands
     */
    private Settled settle(CycleContextData current, CycleContextData restored, boolean keepUserPause) {
        rootConvergenceTracker.resyncAfterRewind();
        // A user pause is a fact about NOW, so it is read from the current context whatever the
        // restored one happened to record at the time it was taken.
        boolean userPaused = keepUserPause && current != null && "user-pause".equals(current.pausedReason());
        CycleContextData base = restored != null ? restored : current;
        if (base == null) return new Settled(null, userPaused);
        return new Settled(base
                .withPausedReason(userPaused ? "user-pause" : null)
                .withGoalExhaustedReason(null)
                .withCycleResultState(CycleResultState.CONTINUE), userPaused);
    }

    // ---- preserving while the run goes on ---------------------------------------------------------------------

    /**
     * T3-BY: preserve DURING the run, not only at an in-process terminal. The halt preserves too, but the watcher does
     * not wait for a pause: measured over 64 recorded runs, 4 ended AFTER their best cycle and every one of them scored
     * 0 — tails of 1, 3, 12 and 64 cycles, terminals deadline x3 and jvm-died. One held a 23/23 artifact at cycle 71
     * of 74 and shipped a tree that will not compile. A SIGTERM/SIGKILL five seconds apart is not a window a tree copy
     * plus a verification build can be trusted to finish in, so this preserves as it goes.
     *
     * <p>Interval-gated because preserving runs a real build probe per candidate, and gated on a merge — an unmerged
     * cycle produced no new state worth the probe. T6-T: and at once when a merge leaves fewer of the operator's suite
     * failing than the copy already preserved -- the run's best tree must not wait for the interval it may not live
     * to see.
     */
    void preserveAsItGoes(CycleContextData finished) {
        if (dueForMidRunPreserve(finished.merged())
                || (finished.merged() && preservedArtifactService.improvesOnPreserved(suiteMeasure.ofTree()))) {
            preservedArtifactService.preserve(finished);
        }
    }

    /**
     * T3-BY: is this cycle the one that should re-preserve? Counts MERGED cycles only, and resets on firing so the
     * interval is between preserves rather than since the run start.
     *
     * @param merged whether the just-finished cycle merged a mutation
     * @return true when the caller should preserve now
     */
    boolean dueForMidRunPreserve(boolean merged) {
        if (settings.preserveIntervalCycles() <= 0 || !merged) return false;
        if (++cyclesSincePreserve < settings.preserveIntervalCycles()) return false;
        cyclesSincePreserve = 0;
        return true;
    }

    /** For the "runBrakes" checkpoint. */
    int cyclesSincePreserve() {
        return cyclesSincePreserve;
    }

    /** From the "runBrakes" checkpoint; 0 for a point that carries none. */
    void restoreCyclesSincePreserve(int cycles) {
        cyclesSincePreserve = cycles;
    }
}
