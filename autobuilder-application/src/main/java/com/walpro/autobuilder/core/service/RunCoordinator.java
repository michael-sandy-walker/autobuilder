package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.CheckpointService;
import com.walpro.autobuilder.goal.purpose.PurposeService;
import com.walpro.autobuilder.core.checkpoint.RewindService;
import com.walpro.autobuilder.core.engine.Continuation;
import com.walpro.autobuilder.core.persistence.RunEndReportService;
import com.walpro.autobuilder.core.coldread.ReverseEngineeringJob;
import com.walpro.autobuilder.core.propose.ProposeStep;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.CycleResultState;
import com.walpro.autobuilder.run.ParticipationWindow;
import com.walpro.autobuilder.run.SignalType;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

/**
 * T4-MC step 2: the one way into a cycle, and the run lock every change to the run's state takes. A cycle starts only
 * here -- the scheduler's tick and a cycle someone asked for ({@code /evolve}, {@code /cycle}, {@code /reset}) -- and
 * holds the lock from start to end. A command made between cycles waits for the lock (at most
 * {@link RunSettings#commandWaitSeconds}); a request about how the loop goes on (pause, a signal, a switch) is applied
 * at once when no cycle runs and at the end of the cycle under way otherwise; an operator rewind asked for during a
 * cycle waits here for the next boundary.
 *
 * <p>T4-MC step 5b: the run's state between cycles is here -- the carried cycle context the next cycle starts from, and
 * the pause episode: whether the run stands paused, the pause taken at once with the scheduler off (T1-GO), and that the
 * pause was announced and its end report written, each once. The operator's requests edit it, and the run's readers
 * (status, the home screen, the goal explorer) read it from here.
 *
 * <p>T4-MC step 5c: before a cycle, the guards that keep one from starting (a held or goal-less start, a pending
 * import, T1-GO's immediate pause) and the restores that end it at once (an interrupted restore, a queued operator
 * rewind); then {@link CycleCoordinator#run} with the carried context, and what it reports back is applied here: the
 * next context, the pause that ended or began (its event, end report and point), what a rewind settled.
 *
 * <p>Owns the run lock, the cycle context carried between cycles, the pause episode, the queue of operator requests.
 * Reads how the run began, the checkpoints. Commands cycles, rewinds, the root goal, the coverage review; the stop
 * counters at a reset.
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.CAPTURE,
        note = "the run's brakes (\"runBrakes\"): the pause episode, and the stop counters, the mid-run preserve count "
                + "and the plateau score it captures and restores for their owners; the carried context has its own "
                + "home (mutations/<cycleId>/meta.json, which a point references); the lock, the boundary requests and "
                + "a queued rewind are under way now, never part of a point")
public class RunCoordinator implements com.walpro.autobuilder.platform.CheckpointableState {

    /** The pause reason and end-report reason of a run that reached its goal (also read by the home screen). */
    public static final String GOAL_FULFILLED_REASON = "goal-fulfilled";

    private final RunSettings settings;
    private final CycleCoordinator cycles;
    private final ProjectLifecycle lifecycle;
    private final Continuation continuation;
    private final com.walpro.autobuilder.goal.WorkItemIntake workItemIntake;
    private final com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker rootConvergenceTracker;
    private final PurposeService purposeService;
    private final CheckpointService checkpointService;
    private final RecoveryCoordinator recovery;
    private final BehaviourLogger behaviourLogger;

    /** T4-CD slice 2: the run end report, written once per pause episode. */
    private final RunEndReportService runEndReportService;

    /**
     * T4-FC: after each end report, Autobuilder drafts what its own code should change from this run, checks the
     * drafts and records them (off the cycle thread).
     */
    private final ProposeStep proposeStep;
    private final ReverseEngineeringJob reverseEngineering;

    /** The carried cycle context the next cycle starts from; null before the first cycle ran. */
    private volatile CycleContextData context;

    /** Whether the run stands paused: an honest halt, a fulfilled goal, a person's pause. */
    private boolean systemPaused;

    /** T1-GO: the reason of a pause taken at once because the scheduler is off, or null. */
    private String pausedWithoutScheduler;

    /** T5-BF follow-up: one {@code system_paused} behaviour event per pause episode. */
    private boolean pauseEventEmitted;

    /** T4-CD slice 2: one end report per pause episode. */
    private boolean endReportWrittenThisEpisode;

    /**
     * The run lock: a cycle holds it from start to end, and every operator command takes it. Fair (T4-ML), so a command
     * waiting for it gets it at the next cycle boundary, ahead of the next tick; unfair, a back-to-back tick took it
     * again first and a waiting command never got in (the {@code fast} profile, 2026-11-08).
     */
    private final ReentrantLock lock = new ReentrantLock(true);

    /** T4-ML: pause, resume and signal requests that arrived while a cycle ran, applied when it ends. */
    private final Queue<Runnable> boundaryRequests = new ConcurrentLinkedQueue<>();

    /**
     * T4-EL: an operator rewind that arrived while a cycle held the lock, performed at the start of the next tick. A
     * second request before then replaces the first: the operator's latest choice of where to go back to counts.
     */
    private final AtomicReference<QueuedRewind> queuedRewind = new AtomicReference<>();

    public record QueuedRewind(String toCycleId, CacheMode mode) {
    }

    /**
     * T4-ML: an operator command was refused because the cycle under way did not end within
     * {@link RunSettings#commandWaitSeconds}; nothing was applied, and nothing will be later.
     */
    public static final class CycleStillRunning extends RuntimeException {
        public CycleStillRunning(long waitedSeconds) {
            super("A cycle is running and did not end within " + waitedSeconds
                    + " s; nothing was applied. Try again.");
        }
    }

    /** A goal refused because the project is being reverse-engineered, which ends by giving it one. */
    public static final class BeingReverseEngineered extends IllegalStateException {
        public BeingReverseEngineered() {
            super("The project is being reverse-engineered; set its goal once that is done.");
        }
    }

    public RunCoordinator(RunSettings settings, CycleCoordinator cycles, ProjectLifecycle lifecycle,
                          Continuation continuation, com.walpro.autobuilder.goal.WorkItemIntake workItemIntake,
                          com.walpro.autobuilder.core.lifecycle.RootConvergenceTracker rootConvergenceTracker,
                          PurposeService purposeService, CheckpointService checkpointService,
                          RecoveryCoordinator recovery, BehaviourLogger behaviourLogger,
                          RunEndReportService runEndReportService, ProposeStep proposeStep,
                          ReverseEngineeringJob reverseEngineering) {
        this.settings = settings;
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.continuation = continuation;
        this.workItemIntake = workItemIntake;
        this.rootConvergenceTracker = rootConvergenceTracker;
        this.purposeService = purposeService;
        this.checkpointService = checkpointService;
        this.recovery = recovery;
        this.behaviourLogger = behaviourLogger;
        this.runEndReportService = runEndReportService;
        this.proposeStep = proposeStep;
        this.reverseEngineering = reverseEngineering;
    }

    // ---- the way into a cycle -------------------------------------------------------------------------------

    /**
     * The scheduler's tick: a cycle, unless the scheduler switch is off (the cycle checks it) or a context-failure
     * backoff is in force. T1-GC: the backoff is read BEFORE the lock and before any work -- the point is to do nothing
     * at all, including not re-entering the code whose own ERROR line produced most of the 231 MB.
     */
    @Scheduled(fixedDelayString = "${autobuilder.scheduler.inter-cycle-delay-ms:1000}")
    public void tick() {
        if (cycles.backingOff()) return;
        lock.lock();
        try {
            runCycle(false);
        } finally {
            release();
        }
    }

    /**
     * The first cycle, once every bean exists, when the start owes one ({@link ProjectLifecycle}). It used to run at the
     * end of the service's {@code init}, inside that bean's own creation, so the state manifest could not hand the
     * service over: the first cycle's checkpoint was written without its decisions (field, 2026-11-04: "checkpoint was
     * incomplete when taken: autobuilderService: unresolvable -- currently in creation"), and a Continue from that point
     * re-ran a fulfilled terminal.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void runFirstCycle() {
        if (lifecycle.takeFirstCycle()) tick();
    }

    /**
     * T4-MC: a cycle someone asked for. It runs with the scheduler off -- the scheduler switch stops cycles nobody
     * asked for, not requested ones -- and under every other guard the tick has: a held or goal-less start, a pending
     * import, a pause, the open LLM breaker. It waits like every command made between cycles.
     *
     * @return whether a cycle ran; false when one of those guards held it back
     */
    public boolean requestedCycle() {
        lockForCommand();
        try {
            return runCycle(true);
        } finally {
            release();
        }
    }

    /**
     * One cycle under the lock the caller holds: the guards first, then the cycle, then what it reports back.
     *
     * @return whether a context was prepared and executed
     */
    private boolean runCycle(boolean requested) {
        // T4-DP: the start was refused, so nothing on disk was confirmed. Cycling here would undo
        // the point of the refusal, which is that the tree is left exactly as it was found.
        // T4-CQ: adopted with no goal is the same restraint for a different reason — there is
        // nothing to work towards, and the planner's fallback would invent goals that do not exist.
        if (lifecycle.held() || lifecycle.awaitingGoal() || importPending()) return false;
        // T4-KO: a restore through the journal that the JVM stopped in the middle of is finished first, from the same
        // point, before anything else reads the half-restored state -- also under a pause, which a restore keeps.
        var finished = recovery.finishInterruptedRestore(context);
        if (finished.isPresent()) {
            settle(finished.get());
            return false;
        }
        // T1-GO: a stop taken at once because the scheduler is off. The tick still fires with the scheduler
        // off (the cycle returns early) and would otherwise clear the halt on its way there.
        // Every path that resumes a run clears the pause, so the guard reads both.
        if (pausedWithoutScheduler != null && systemPaused) return false;
        // T4-EL: a rewind the operator asked for while the previous cycle ran. Done here, at the
        // boundary, under the lock this tick already holds -- and then the tick ends, so the next one
        // starts from the restored state exactly as an immediate operator rewind would leave it.
        QueuedRewind queued = takeQueuedRewind();
        if (queued != null) {
            var rewound = recovery.performQueuedOperatorRewind(context, queued);
            if (rewound.isPresent()) {
                settle(rewound.get());
                return false;
            }
        }
        CycleCoordinator.Outcome outcome;
        try {
            outcome = cycles.run(context, systemPaused, requested);
        } catch (CycleCoordinator.AfterCycleFailure failure) {
            apply(failure.outcome());
            throw failure.failure();
        }
        apply(outcome);
        return outcome.ran();
    }

    /**
     * T4-EG: an import waits to be kept or cancelled, so the loop holds: it does not work on a project that may not stay
     * as it is (user, 2026-11-04). Read from the ledger each tick, so a hold cannot outlive its import. Not a halt -- a
     * halt settles on the furthest branch, and that rewind would take the pending import away with it.
     */
    private boolean importPending() {
        return purposeService != null && !purposeService.pendingImports().isEmpty();
    }

    /**
     * What a cycle reported back. Got past the switches before it: the pause episode is over. A pause raised during
     * it: announced once. The run halts: paused, announced once, its end report written once, and a point with the
     * context it stopped on. Ended at a rewind: the run's state as the rewind settled it.
     */
    private void apply(CycleCoordinator.Outcome outcome) {
        CycleContextData next = outcome.context();
        if (outcome.resumed()) running();
        if (outcome.announced() != null) {
            announcePauseOnce(next.cycleName(), outcome.announced().reason(), outcome.announced().streak());
        }
        if (outcome.halted() != null) {
            systemPaused = true;
            announcePauseOnce(next.cycleName(), outcome.halted().reason(), 0);
            writeEndReportOnce(next, outcome.halted().reason());
            checkpointService.writePoint(next, outcome.halted().why());
        }
        if (outcome.rewound() != null) settle(outcome.rewound());
        context = next;
    }

    /** T5-Q: true while a cycle (or a command) holds the run lock; retention reads it before deleting files. */
    public boolean isCycleInProgress() {
        return lock.isLocked();
    }

    // ---- commands and requests between cycles ---------------------------------------------------------------

    /**
     * T1-FD: runs a goal-state change from outside under the run lock, so it cannot interleave with a cycle's own goal
     * transitions. T4-ML: it waits like every command made between cycles; empty means "not applied, a cycle is still
     * running; retry". Reentrant from within a cycle. Being paused is deliberately NOT a refusal: editing goals while
     * the loop is paused is the normal recovery workflow.
     */
    public <T> Optional<T> exclusively(Supplier<T> action) {
        try {
            lockForCommand();
        } catch (CycleStillRunning e) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(action.get());
        } finally {
            release();
        }
    }

    /**
     * T4-ML: takes the run lock for a change made between cycles: at once when no cycle runs, at the end of the cycle
     * under way when that comes within {@link RunSettings#commandWaitSeconds}, else refused. Reentrant from within a
     * cycle. Every call is paired with {@link #release()} in a {@code finally}.
     */
    void lockForCommand() {
        try {
            if (lock.tryLock(settings.commandWaitSeconds(), TimeUnit.SECONDS)) return;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        throw new CycleStillRunning(settings.commandWaitSeconds());
    }

    /** T4-EL: the run lock if it is free now, else false -- for what is done at once or not at all. */
    boolean lockIfFree() {
        return lock.tryLock();
    }

    /**
     * T4-ML: releases the run lock, first applying the requests that arrived while it was held -- whoever held it, a
     * cycle or a command, the requests land the moment it is free.
     */
    void release() {
        try {
            for (Runnable request; (request = boundaryRequests.poll()) != null; ) request.run();
        } finally {
            lock.unlock();
        }
    }

    /**
     * T4-ML: a request about how the loop goes on (pause, resume, a signal) is applied at once when no cycle runs, and
     * at the end of the cycle under way otherwise -- the caller never waits on a cycle. True when applied at once.
     */
    boolean atCycleBoundary(Runnable request) {
        if (lock.tryLock()) {
            try {
                request.run();
            } finally {
                release();
            }
            return true;
        }
        boundaryRequests.add(request);
        return false;
    }

    /** T4-EL: queues an operator rewind for the next boundary; returns the one it replaces, or null. */
    QueuedRewind queueRewind(QueuedRewind rewind) {
        return queuedRewind.getAndSet(rewind);
    }

    /** T4-EL: the queued operator rewind, taken off the queue, or null. Caller holds the lock. */
    QueuedRewind takeQueuedRewind() {
        return queuedRewind.getAndSet(null);
    }

    // ---- the run's state, read ------------------------------------------------------------------------------

    /**
     * T4-DQ: whether the loop is halted. Read by the operator rewind endpoint, which refuses to replace {@code output/}
     * and rewrite goal state underneath a cycle that is still running.
     */
    public boolean isPaused() {
        return systemPaused;
    }

    /** The carried cycle context: the last cycle's, as the next one starts from it. */
    public Optional<CycleContextData> getContext() {
        return Optional.ofNullable(context);
    }

    /**
     * T4-ED: why the loop has stopped, when it has -- a terminal or a person's pause. Empty while it runs, and while it
     * only waits for the model endpoint to come back, which is not an end.
     */
    public Optional<String> haltReason() {
        if (!systemPaused) return Optional.empty();
        if (context == null) return Optional.ofNullable(pausedWithoutScheduler);
        // A fulfilled run carries no pausedReason (see the GOAL_FULFILLED branch of the cycle).
        if (context.cycleResultState() == CycleResultState.GOAL_FULFILLED) return Optional.of(GOAL_FULFILLED_REASON);
        String reason = context.pausedReason();
        if (StopPolicy.LLM_BREAKER_PAUSE_REASON.equals(reason)) return Optional.empty();
        return Optional.of(reason == null || reason.isBlank() ? "paused" : reason);
    }

    /** T4-DQ: whether the loop stands paused by a person right now (survives an operator rewind). */
    public boolean userPaused() {
        return context != null && "user-pause".equals(context.pausedReason());
    }

    // ---- the operator's requests ----------------------------------------------------------------------------

    /**
     * T4-BZ-3 (Q-d): operator/REST injection for request-family kinds -- enqueues on the request channel instead of
     * writing the stored signal map. Same boundary and no-context contract as {@link #pause}.
     */
    public boolean injectRequest(ChannelRequest request) {
        if (request == null) return true;
        return atCycleBoundary(() -> {
            if (context == null) {
                log.debug("injectRequest {} ignored — no context yet", request.kind());
                return;
            }
            context = context.issueRequest(request);
            log.info("injectRequest: {} urgency={} source={}", request.kind(), request.urgency(), request.source());
        });
    }

    /**
     * T4-BZ-4 (Q-d): operator/REST grant of a role's participation window -- WINDOW-family names grant/refresh instead
     * of writing the stored signal map. Same boundary and no-context contract as {@link #pause}.
     */
    public boolean injectWindow(ParticipationWindow window) {
        if (window == null) return true;
        return atCycleBoundary(() -> {
            if (context == null) {
                log.debug("injectWindow {} ignored — no context yet", window.role());
                return;
            }
            context = context.grantWindow(window);
            log.info("injectWindow: {} boost={} source={}", window.role(), window.boost(), window.source());
        });
    }

    /**
     * T4-BZ-5: the pause toggle -- REST pause and TOGGLE-family injection set a recorded reason; {@link #clearHaltSignals}
     * clears it.
     */
    public boolean pause(String reason) {
        return atCycleBoundary(() -> {
            if (!settings.schedulerEnabled()) {
                // T1-GO: the cycle turns a recorded pause into a halt, and with the scheduler off no cycle
                // ever does -- the stop was asked for and the run never ended. Holding the lock means no
                // cycle is under way, and none will start on its own, so the halt is now.
                String why = reason != null ? reason : "user-pause";
                if (context != null) context = context.withPausedReason(why);
                pausedWithoutScheduler = why;
                systemPaused = true;
                log.info("pause: reason={} -- the scheduler is off, so the run halts at once", why);
                if (context != null) announcePauseOnce(context.cycleName(), why, 0);
                return;
            }
            if (context == null) {
                log.debug("pause({}) ignored — no context yet", reason);
                return;
            }
            context = context.withPausedReason(reason != null ? reason : "user-pause");
            log.info("pause: reason={}", reason);
        });
    }

    /** T4-BZ-5: operator switch (formerly the REST-injected STEERING_SUPPRESS signal). */
    public boolean setOperatorSwitch(SignalType type, boolean on) {
        return atCycleBoundary(() -> {
            if (context == null) {
                log.debug("setOperatorSwitch({}, {}) ignored — no context yet", type, on);
                return;
            }
            if (BasicSignals.STEERING_SUPPRESS.equals(type)) {
                context = context.withSteeringSuppressed(on);
            }
            log.info("setOperatorSwitch: {} = {}", type.name(), on);
        });
    }

    /** Removes a single signal by type from the carried cycle context. No-op when no context exists. */
    public boolean removeSignal(SignalType type) {
        if (type == null) return true;
        return atCycleBoundary(() -> {
            if (context == null) {
                log.debug("removeSignal {} ignored — no context yet", type);
                return;
            }
            // T4-BZ-3: consumeRequest clears both carriers (open request + stored twin), so
            // DELETE keeps working for every family during the migration. T4-BZ-4: a ROLE_*
            // name additionally revokes the participation window (all carriers clear).
            context = context.consumeRequest(type);
            String role = BasicSignals.roleNameFor(type);
            if (role != null) {
                context = context.revokeWindow(role);
            }
            // T4-BZ-5: toggles clear their carriers too.
            if (BasicSignals.SYSTEM_PAUSED.equals(type)) {
                context = context.withPausedReason(null);
            } else if (BasicSignals.STEERING_SUPPRESS.equals(type)) {
                context = context.withSteeringSuppressed(false);
            }
            log.info("removeSignal: {} removed", type);
        });
    }

    /**
     * Clears the halt signals ({@code SYSTEM_PAUSED} and {@code GOAL_EXHAUSTED}) from the carried cycle context and
     * flips the result state back to {@code CONTINUE} so the next cycle runs. No-op when no context exists. The "resume
     * loop" action in the UI, and the goal explorer after an edit to a finished run.
     */
    public boolean clearHaltSignals() {
        return atCycleBoundary(() -> {
            if (pausedWithoutScheduler != null) {
                // T1-GO: the halt pause() set at once is lifted here, since no cycle will lift it.
                pausedWithoutScheduler = null;
                systemPaused = false;
                pauseEventEmitted = false;
            }
            if (context == null) {
                log.debug("clearHaltSignals ignored — no context yet");
                return;
            }
            context = clearedOfHalts(context);
            log.info("clearHaltSignals: pause + goal-exhausted reasons cleared — loop will resume on next cycle");
        });
    }

    /**
     * T4-DQ: an operator asked the loop to return to {@code toCycleId}. Done at once under the run lock when no cycle
     * holds it (empty otherwise), and the carried context and pause episode are settled from what the rewind restored.
     * A pause the person asked for is kept: rewinding is not the same as resuming, and the response says which state
     * the loop is left in.
     */
    public Optional<RewindService.Result> rewindAsOperator(String toCycleId, CacheMode mode) {
        if (!lockIfFree()) return Optional.empty();
        try {
            var rewind = recovery.rewindAsOperator(context, toCycleId, mode);
            if (rewind.settled() != null) settle(rewind.settled());
            return Optional.of(rewind.result());
        } finally {
            release();
        }
    }

    /**
     * T4-EL: what became of an operator's rewind request -- performed at once ({@code result} set), queued for the next
     * cycle boundary ({@code queued}), or not possible here (neither: no checkpointing in this context).
     */
    public record OperatorRewindRequest(RewindService.Result result, boolean queued) {
    }

    /**
     * T4-EL: the operator's rewind as the endpoint asks for it. Performed at once when the loop is between cycles (idle,
     * paused, or the brief gap between ticks); otherwise QUEUED and performed at the start of the next cycle. Before
     * this, a request made while a cycle ran was refused, and in a run whose ticks follow each other within a
     * millisecond (the {@code fast} profile every preflight run uses) that was every request: a 3-second retry loop
     * failed for four minutes, and the refusal's advice -- pause first -- ends a preflight run as an operator stop
     * (2026-11-08).
     */
    public OperatorRewindRequest requestOperatorRewind(String toCycleId, CacheMode mode) {
        var now = rewindAsOperator(toCycleId, mode);
        if (now.isPresent()) return new OperatorRewindRequest(now.get(), false);
        QueuedRewind previous = queueRewind(new QueuedRewind(toCycleId, mode));
        log.info("T4-EL: operator rewind to {} queued for the next cycle boundary{}", toCycleId,
                previous == null ? "" : " (replaces the queued rewind to " + previous.toCycleId() + ")");
        return new OperatorRewindRequest(null, true);
    }

    // ---- the run's state, written by the commands and what a cycle reports (caller holds the lock) ----------

    /** The cycle is running, so whatever pause there was is over: a new episode may announce and report again. */
    private void running() {
        systemPaused = false;
        pauseEventEmitted = false;
        endReportWrittenThisEpisode = false;
    }

    /**
     * An input or a decision about one changed the project, so the run goes on from it: the halt and exhaustion reasons
     * are cleared and the pause lifted (T4-EG, T4-EC). The episode's flags stay: the next cycle resets them.
     */
    void resumeAfterInput() {
        if (context != null) context = clearedOfHalts(context);
        systemPaused = false;
    }

    /** A coverage review injected work, so the halt and exhaustion reasons are cleared; the pause flag stays. */
    void clearHaltsForInjectedWork() {
        if (context != null) context = clearedOfHalts(context);
    }

    /** The graph browser's reset: no carried context, no pause; the next cycle starts fresh. */
    void reset() {
        systemPaused = false;
        context = null;
    }

    /**
     * Takes over what a rewind settled ({@link RecoveryCoordinator.Settled}): the context the next cycle reads, and the
     * pause episode's flags. The holder restore set those flags from the checkpoint; this makes the outcome not depend
     * on which cycle the checkpoint happened to be written on. A kept user pause keeps its episode flags too, so the
     * next cycle does not re-announce, re-preserve and re-report a pause the person already has.
     */
    void settle(RecoveryCoordinator.Settled settled) {
        if (settled.context() == null) return;
        context = settled.context();
        systemPaused = settled.userPaused();
        pauseEventEmitted = settled.userPaused();
        endReportWrittenThisEpisode = settled.userPaused();
    }

    /**
     * T4-EG: takes over what a Continue restored: the carried context and, when a person had stopped the run, the stop
     * lifted -- a loop that was running runs on; a halt the loop reached itself stays as it was.
     *
     * @return whether a person's stop was lifted
     */
    boolean continueFrom(CycleContextData restored) {
        boolean stoppedByAPerson = restored != null && "user-pause".equals(restored.pausedReason());
        if (restored != null) context = stoppedByAPerson ? restored.withPausedReason(null) : restored;
        if (stoppedByAPerson) running();
        return stoppedByAPerson;
    }

    /**
     * T5-BF follow-up: the single home for the {@code system_paused} behaviour event. Ten producers can pause the loop
     * but only three ever emitted the event (the 2026-07-16 afternoon halt via {@code empty-backlog-injection-limit}
     * was invisible to the stream); every pause path now funnels through here, and the guard makes it exactly one event
     * per pause episode regardless of how many producers and catch-alls see the same pause.
     */
    private void announcePauseOnce(String cycleId, String reason, int streak) {
        if (pauseEventEmitted) return;
        pauseEventEmitted = true;
        behaviourLogger.systemPaused(cycleId, reason != null ? reason : "paused", streak);
    }

    /** T4-CD slice 2: one end report per pause episode, at the terminal the episode settled on; then the drafts (T4-FC). */
    private void writeEndReportOnce(CycleContextData finished, String terminalReason) {
        if (endReportWrittenThisEpisode) return;
        endReportWrittenThisEpisode = true;
        runEndReportService.write(finished, terminalReason != null ? terminalReason : "paused");
        proposeStep.atRunEnd();
    }

    // ---- the pause episode in a point ("runBrakes") -------------------------------------------------------

    /** The pause episode's flags as a point records them. */
    record Episode(boolean systemPaused, boolean pauseEventEmitted, boolean endReportWrittenThisEpisode) {
    }

    Episode episode() {
        return new Episode(systemPaused, pauseEventEmitted, endReportWrittenThisEpisode);
    }

    /** From a point; null for a point that carries none. T1-GO's immediate pause is not part of a point. */
    void restoreEpisode(Episode episode) {
        pausedWithoutScheduler = null;
        systemPaused = episode != null && episode.systemPaused();
        pauseEventEmitted = episode != null && episode.pauseEventEmitted();
        endReportWrittenThisEpisode = episode != null && episode.endReportWrittenThisEpisode();
    }

    private static CycleContextData clearedOfHalts(CycleContextData context) {
        return context.withPausedReason(null).withGoalExhaustedReason(null)
                .withCycleResultState(CycleResultState.CONTINUE);
    }

    // ---- the start, the reset and the run's brakes in a point (T4-MC step 7) --------------------------------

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
    // T4-MC step 5: this snapshot has four owners -- the stop counters the strategy's (Continuation), cyclesSincePreserve
    // RecoveryCoordinator's, the plateau score CycleCoordinator's, the pause episode this coordinator's; points carry
    // them under "runBrakes" together, so this coordinator captures and restores them for all four.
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
        Continuation.Counters stop = continuation.counters();
        Episode episode = episode();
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
        continuation.restore(null);
        restoreEpisode(null);
        if (state == null || state.isNull()) return;
        Snapshot snapshot = mapper.convertValue(state, Snapshot.class);
        recovery.restoreCyclesSincePreserve(snapshot.cyclesSincePreserve());
        cycles.restoreLastEvaluatedScore(snapshot.lastEvaluatedScore());
        continuation.restore(new Continuation.Counters(snapshot.consecutiveZeroWorkCycles(),
                snapshot.consecutivePlannerEmptyOutputCycles(), snapshot.consecutiveStagnatingCyclesWithoutMerge(),
                snapshot.consecutiveSubgoalExhaustionsWithoutMerge(), snapshot.subgoalRetryCount()));
        restoreEpisode(new Episode(snapshot.systemPaused(), snapshot.pauseEventEmitted(),
                snapshot.endReportWrittenThisEpisode()));
    }

    /**
     * The start at boot: {@link ProjectLifecycle#start} decides and does it; what a Continue restored is taken over here:
     * the run's brakes from the point, the carried context and the pause.
     */
    @jakarta.annotation.PostConstruct
    public void init() throws java.io.IOException {
        lifecycle.start().ifPresent(this::continuedFrom);
    }

    /**
     * T4-DP slice 4: release a held run and start it in {@code requested} ({@link ProjectLifecycle#startNow}), under the
     * run lock, so a release cannot interleave with a pause, a rewind or an input that holds it.
     *
     * @return the decision that was acted on, or the refusal that stopped it
     */
    public com.walpro.autobuilder.core.init.StartModeService.Decision startNow(
            com.walpro.autobuilder.core.init.StartMode requested) throws java.io.IOException {
        lockForCommand();
        try {
            var started = lifecycle.startNow(requested);
            if (started.continued() != null) continuedFrom(started.continued());
            return started.decision();
        } finally {
            release();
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
        // T4-EK: the loop would start beside the job's builds, and the seed the job writes could no longer be confirmed.
        if (reverseEngineering.working()) throw new BeingReverseEngineered();
        lockForCommand();
        try {
            String goalId = lifecycle.setRootGoal(goalText);
            pointOutsideACycle("a root goal was set");
            return goalId;
        } finally {
            release();
        }
    }

    /**
     * T4-EG: takes over what a Continue restored ({@link ProjectLifecycle.Continued}): the run's brakes from the point,
     * the carried cycle context the next cycle reads, and the pause. Only leaving is taken back: a
     * person's stop is lifted, so a loop that was running runs on; a halt the loop reached itself stays as it was.
     */
    private void continuedFrom(ProjectLifecycle.Continued continued) {
        java.util.List<String> failures = new java.util.ArrayList<>(continued.failures());
        restoreOwnDecisions(continued.point(), failures);
        boolean stoppedByAPerson = continueFrom(continued.restored());
        rootConvergenceTracker.resyncAfterRewind();
        log.warn("T4-EG: continued from {} as it was left{}{}", continued.at(),
                stoppedByAPerson ? " -- the stop lifted" : isPaused() ? " -- halted, as it was" : "",
                failures.isEmpty() ? "" : "; " + failures);
    }

    /**
     * T4-EG: the run's brakes, from the point. At boot a Continue runs inside this bean's creation ({@code init}), and
     * the state manifest cannot hand over a bean that is still being created (field, 2026-11-04: "autobuilderService:
     * unresolvable -- currently in creation", the holder's name then), so the run took its pause flags and streaks fresh
     * and re-ran a fulfilled terminal. Restored here, and the rewind's reports about it are dropped once what was
     * restored equals what the point recorded.
     */
    private void restoreOwnDecisions(com.walpro.autobuilder.run.checkpoint.CheckpointRecord point, java.util.List<String> failures) {
        Object own = point.holders() == null ? null : point.holders().get(stateKey());
        if (own == null) return;
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        com.fasterxml.jackson.databind.JsonNode recorded = mapper.valueToTree(own);
        restoreState(recorded, mapper);
        // As values, not as JSON: the point writes a NaN score as the string "NaN", a fresh tree as a number.
        if (mapper.convertValue(recorded, Snapshot.class).equals(captureState())) {
            failures.removeIf(f -> f.startsWith("runCoordinator: unresolvable") || f.endsWith("holder:" + stateKey())
                    || f.endsWith("holder:runCoordinator"));
        }
    }


    public void bootstrapOnce() {
        // T1-FD: bootstrap resets/seeds filesystem + goal state — serialize behind any running
        // cycle (same blocking semantics as forceReset; a deliberate heavyweight user action).
        lockForCommand();
        try {
            init(); // respects reset-on-start flag and existing bootstrap logic
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        } finally {
            release();
        }
    }

    /**
     * Force a full system reset: purges the goal graph, wipes mutation/output/snapshot folders,
     * re-reads {@code bootstrap/seed.txt} as the new root goal, then runs a fresh cycle. Used by
     * the graph browser's "Reset" button so the loop can be restarted without restarting the JVM.
     */
    public void forceReset() {
        lockForCommand();
        try {
            lifecycle.resetOnDisk();

            continuation.restore(null);
            cycles.restoreLastEvaluatedScore(Double.NaN);
            reset();
            requestedCycle();   // reentrant: the fresh cycle runs under the lock the reset took
        } catch (java.io.IOException e) {
            throw new RuntimeException(e);
        } finally {
            release();
        }
    }

    /**
     * T2-AJ's manual coverage retrospective against the root goal: it injects the missing features as new first-wave
     * subgoals, and when it found gaps the halt and exhaustion reasons are cleared so the next cycle runs.
     *
     * @return the review's result; its injected list is empty when no gaps were found
     */
    public com.walpro.autobuilder.goal.CoverageReviewResult triggerCoverageReview() {
        lockForCommand();
        try {
            var result = workItemIntake.triggerManualCoverageReview();
            if (!result.injected().isEmpty() && context != null) {
                clearHaltsForInjectedWork();
                log.info("coverage-review: cleared SYSTEM_PAUSED + goal-exhausted reason — loop will resume on next cycle");
            }
            return result;
        } finally {
            release();
        }
    }

    /**
     * T4-EG: the state changed outside a cycle, so a Continue must find it as it is now: a point, with the carried
     * context the next cycle reads. Without one the newest point is the end of the last cycle, from before the change.
     * Caller holds the lock.
     */
    void pointOutsideACycle(String why) {
        checkpointService.writePoint(context, why);
    }
}
