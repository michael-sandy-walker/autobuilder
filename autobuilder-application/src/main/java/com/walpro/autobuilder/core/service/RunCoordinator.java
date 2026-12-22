package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.RewindService;
import com.walpro.autobuilder.core.engine.StopPolicy;
import com.walpro.autobuilder.core.persistence.RunEndReportService;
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
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
 * <p>The cycle itself is still {@link AutobuilderService}'s ({@code runCycle}): it takes the carried context, and what
 * it returns is carried to the next. It moves to {@code CycleCoordinator} with step 5c. The service is looked up when
 * the first cycle starts, because it takes the lock from this coordinator.
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.ALREADY_PERSISTED,
        note = "the run lock, the requests waiting for the cycle boundary and a queued operator rewind (under way now, "
                + "never part of a point); the carried context (its own home, mutations/<cycleId>/meta.json, which a "
                + "point references) and the pause episode's flags (captured and restored with the run's brakes, "
                + "\"runBrakes\")")
public class RunCoordinator {

    /** The pause reason and end-report reason of a run that reached its goal (also read by the home screen). */
    public static final String GOAL_FULFILLED_REASON = "goal-fulfilled";

    private final RunSettings settings;
    private final Supplier<AutobuilderService> cycles;
    private final ProjectLifecycle lifecycle;
    private final RecoveryCoordinator recovery;
    private final BehaviourLogger behaviourLogger;

    /** T4-CD slice 2: the run end report, written once per pause episode. */
    private final RunEndReportService runEndReportService;

    /**
     * T4-FC: after each end report, Autobuilder drafts what its own code should change from this run, checks the
     * drafts and records them (off the cycle thread).
     */
    private final ProposeStep proposeStep;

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

    @Autowired
    public RunCoordinator(RunSettings settings, ObjectProvider<AutobuilderService> cycles, ProjectLifecycle lifecycle,
                          RecoveryCoordinator recovery, BehaviourLogger behaviourLogger,
                          RunEndReportService runEndReportService, ProposeStep proposeStep) {
        this(settings, (Supplier<AutobuilderService>) cycles::getObject, lifecycle, recovery, behaviourLogger,
                runEndReportService, proposeStep);
    }

    /** With the cycle's owner given directly (tests build the two together). */
    public RunCoordinator(RunSettings settings, Supplier<AutobuilderService> cycles, ProjectLifecycle lifecycle,
                          RecoveryCoordinator recovery, BehaviourLogger behaviourLogger,
                          RunEndReportService runEndReportService, ProposeStep proposeStep) {
        this.settings = settings;
        this.cycles = cycles;
        this.lifecycle = lifecycle;
        this.recovery = recovery;
        this.behaviourLogger = behaviourLogger;
        this.runEndReportService = runEndReportService;
        this.proposeStep = proposeStep;
    }

    // ---- the way into a cycle -------------------------------------------------------------------------------

    /**
     * The scheduler's tick: a cycle, unless the scheduler switch is off (the cycle checks it) or a context-failure
     * backoff is in force. T1-GC: the backoff is read BEFORE the lock and before any work -- the point is to do nothing
     * at all, including not re-entering the code whose own ERROR line produced most of the 231 MB.
     */
    @Scheduled(fixedDelayString = "${autobuilder.scheduler.inter-cycle-delay-ms:1000}")
    public void tick() {
        AutobuilderService service = cycles.get();
        if (service.backingOff()) return;
        lock.lock();
        try {
            service.runCycle(false);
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
            return cycles.get().runCycle(true);
        } finally {
            release();
        }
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

    // ---- the run's state, written by the cycle and the commands (caller holds the lock) ---------------------

    /** What a cycle left: the context the next one starts from. */
    void carry(CycleContextData next) {
        context = next;
    }

    /** T1-GO: the reason of a pause taken at once with the scheduler off, or null. */
    String pausedWithoutScheduler() {
        return pausedWithoutScheduler;
    }

    /** The run halted: the pause episode begins. */
    void halted() {
        systemPaused = true;
    }

    /** The cycle is running, so whatever pause there was is over: a new episode may announce and report again. */
    void running() {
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
    void announcePauseOnce(String cycleId, String reason, int streak) {
        if (pauseEventEmitted) return;
        pauseEventEmitted = true;
        behaviourLogger.systemPaused(cycleId, reason != null ? reason : "paused", streak);
    }

    /** T4-CD slice 2: one end report per pause episode, at the terminal the episode settled on; then the drafts (T4-FC). */
    void writeEndReportOnce(CycleContextData finished, String terminalReason) {
        if (endReportWrittenThisEpisode) return;
        endReportWrittenThisEpisode = true;
        runEndReportService.write(finished, terminalReason != null ? terminalReason : "paused");
        proposeStep.atRunEnd();
    }

    // ---- the pause episode in a point ("runBrakes", written by AutobuilderService) -------------------------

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
}
