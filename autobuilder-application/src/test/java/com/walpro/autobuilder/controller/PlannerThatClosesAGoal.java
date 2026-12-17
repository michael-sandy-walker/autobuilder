package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.PlanningCapability;
import com.walpro.autobuilder.goal.GoalProgression;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.run.goal.GoalStatus;

/**
 * A known violation for {@code ArchitectureRulesTest}: a planner that, instead of proposing, reaches into the goal
 * progression and closes a goal itself.
 */
public final class PlannerThatClosesAGoal implements PlanningCapability {

    private final GoalProgression goals;

    PlannerThatClosesAGoal(GoalProgression goals) {
        this.goals = goals;
    }

    @Override
    public CapabilityDescriptor descriptor() {
        return null;
    }

    @Override
    public CapabilityResult<Answer> execute(Request request, ExecutionContext context) {
        goals.transitionGoal("some-goal", GoalStatus.COMPLETED, "closed by the planner");
        return null;
    }
}
