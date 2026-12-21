package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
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
 * <p>The cycle itself is still {@link AutobuilderService}'s ({@code runCycle}), and so are the carried cycle context,
 * the halt flags and the operator requests that edit them; they move here and to {@code CycleCoordinator} with step 5
 * (see {@code docs/architecture/T4-MC.md}, "What step 5 takes over from step 2"). The service is looked up when the
 * first cycle starts, because it takes the lock from this coordinator.
 */
@Slf4j
@Component
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "the run lock, the requests waiting for the cycle boundary and an operator rewind queued for it: "
                + "what is under way now, never part of a point a run goes back to")
public class RunCoordinator {

    private final RunSettings settings;
    private final Supplier<AutobuilderService> cycles;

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
    public RunCoordinator(RunSettings settings, ObjectProvider<AutobuilderService> cycles) {
        this(settings, (Supplier<AutobuilderService>) cycles::getObject);
    }

    /** With the cycle's owner given directly (tests build the two together). */
    public RunCoordinator(RunSettings settings, Supplier<AutobuilderService> cycles) {
        this.settings = settings;
        this.cycles = cycles;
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
}
