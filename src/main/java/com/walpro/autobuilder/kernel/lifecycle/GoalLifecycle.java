package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;

/**
 * Defines permitted transitions between goal statuses. Completion eligibility
 * is evaluated separately by {@link GoalCompletionEvaluator}.
 */
public final class GoalLifecycle {

    private GoalLifecycle() {}

    public static boolean permits(
            GoalStatus from,
            GoalStatus to
    ) {

        return switch (from) {

            case CREATED ->
                    to == GoalStatus.ACTIVE
                            || to == GoalStatus.CANCELLED;

            case ACTIVE ->
                    to == GoalStatus.SUSPENDED
                            || to == GoalStatus.FULFILLED
                            || to == GoalStatus.FAILED
                            || to == GoalStatus.CANCELLED;

            case SUSPENDED ->
                    to == GoalStatus.ACTIVE
                            || to == GoalStatus.CANCELLED;

            case FULFILLED, FAILED, CANCELLED, SUBSUMED ->
                    false;
        };
    }
}
