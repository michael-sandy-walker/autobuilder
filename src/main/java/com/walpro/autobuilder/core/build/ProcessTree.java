package com.walpro.autobuilder.core.build;

import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * T4-MI: stops a process this package started together with every process it started -- a build tool's forked test
 * JVMs, a launcher's child. {@link Process#destroyForcibly()} ends only the process itself; its children are handed to
 * init and keep running, holding the output pipe open and the machine busy (measured: a timed-out or cancelled build
 * left both of its children running).
 *
 * <p>The descendants are read while the process still lives: once it is gone they are no longer its descendants.
 */
final class ProcessTree {

    private ProcessTree() {
    }

    /** Ends the process and its descendants at once and waits up to five seconds for the process. */
    static void destroyForcibly(Process process) {
        if (process == null) return;
        List<ProcessHandle> started = process.descendants().toList();
        started.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
        awaitExit(process, 5_000);
    }

    /** Asks the process and its descendants to end, and ends whatever is still running after {@code graceMs}. */
    static void stop(Process process, long graceMs) {
        if (process == null) return;
        List<ProcessHandle> started = process.descendants().toList();
        process.destroy();
        started.forEach(ProcessHandle::destroy);
        if (!awaitExit(process, graceMs)) process.destroyForcibly();
        started.stream().filter(ProcessHandle::isAlive).forEach(ProcessHandle::destroyForcibly);
    }

    private static boolean awaitExit(Process process, long ms) {
        try {
            return process.waitFor(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return !process.isAlive();
        }
    }
}
