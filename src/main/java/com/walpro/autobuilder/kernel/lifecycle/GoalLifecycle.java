package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded.Kind;

import java.util.Optional;

/**
 * Defines permitted transitions between goal statuses, and the status each
 * disposition moves a goal to. Completion eligibility is evaluated separately
 * by {@link GoalCompletionEvaluator}.
 */
public final class GoalLifecycle {

    private GoalLifecycle() {}

    public static boolean permits(GoalStatus from, GoalStatus to) {
        return switch (to) {
            // Activation, resumption and reopening. An active goal may re-enter, which restarts its evidence.
            case ACTIVE -> true;
            case FULFILLED -> from == GoalStatus.ACTIVE;
            // Work that covers a goal can retire it whether or not the goal was closed, but a retired goal stays retired.
            case SUBSUMED -> from != GoalStatus.SUBSUMED;
            case SUSPENDED, FAILED, CANCELLED -> isOpen(from);
            case CREATED -> false;
        };
    }

    /** The status a disposition moves a goal to, or empty when the goal's status does not admit it. */
    public static Optional<GoalStatus> afterDisposition(GoalStatus from, Kind kind) {
        var to = kind.resultingStatus();
        // Only an explicit reopening or a subsumption acts on a closed goal; the other kinds act on open work.
        boolean admitted = (kind == Kind.REOPENED || kind == Kind.SUBSUMED || isOpen(from)) && permits(from, to);
        return admitted ? Optional.of(to) : Optional.empty();
    }

    private static boolean isOpen(GoalStatus status) {
        return status == GoalStatus.CREATED || status == GoalStatus.ACTIVE || status == GoalStatus.SUSPENDED;
    }
}
