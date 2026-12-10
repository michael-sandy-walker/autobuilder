package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.capability.adapter.AgentCapability;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import com.walpro.autobuilder.run.ExecutionAgent;
/** Executes the role chosen by orchestration through its versioned input and result contract. */
final class AgentCapabilityExecutor {
    CycleContextData execute(ExecutionAgent agent, CycleContextData input) {
        return execute(agent.role(), new AgentCapability(agent), input);
    }

    CycleContextData execute(String role, Capability<CycleContextData, CycleContextData> capability, CycleContextData input) {
        var descriptor = capability.descriptor();
        if (!descriptor.provides().contains(AgentCapability.role(role))
                || !descriptor.contracts().contains(AgentCapability.CYCLE)) {
            throw new IllegalArgumentException("Incompatible cycle capability for role " + role);
        }
        var goal = input.currentSubGoalId() == null ? input.currentGoalId() : input.currentSubGoalId();
        var attempt = input.lastAttemptId() == null ? input.cycleName() : input.lastAttemptId();
        var invocation = new ExecutionContext(InvocationId.random(), new ExecutionAttemptId(identity("attempt", attempt)),
                goal == null ? null : new GoalId(identity("goal", goal)),
                new ActorId(identity("agent", descriptor.reference().toString())), Instant.MAX,
                new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE));
        return switch (capability.execute(input, invocation)) {
            case CapabilityResult.Success<CycleContextData> success -> success.output();
            case CapabilityResult.Failure<CycleContextData> failure -> throw new IllegalStateException(
                    "Capability " + descriptor.reference() + " failed: " + failure.explanation());
        };
    }

    private static UUID identity(String kind, String value) {
        return UUID.nameUUIDFromBytes((kind + ":" + value).getBytes(StandardCharsets.UTF_8));
    }
}
