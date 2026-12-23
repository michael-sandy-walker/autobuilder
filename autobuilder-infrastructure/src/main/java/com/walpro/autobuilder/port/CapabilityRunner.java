package com.walpro.autobuilder.port;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.run.CycleContextData;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Predicate;

/** Asking a capability that writes nothing itself: a planner, an evaluator, a merger, an interpreter. */
public interface CapabilityRunner {

    /**
     * The capability's answer to {@code request}, asked for the cycle's current goal.
     *
     * @param usable whether an answer can be used; one that cannot is recorded as a failed attempt and still returned
     */
    <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, CycleContextData cycle, Predicate<O> usable);

    /** Asks the capability and records nothing: where there is no project journal. */
    static CapabilityRunner unrecorded() {
        return new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, CycleContextData cycle,
                                                  Predicate<O> usable) {
                var attempt = cycle.lastAttemptId() == null ? cycle.cycleName() : cycle.lastAttemptId();
                return capability.execute(request, new ExecutionContext(InvocationId.random(),
                        new ExecutionAttemptId(identity("attempt:" + attempt)), null,
                        new ActorId(identity("agent:" + capability.descriptor().reference())), Instant.MAX,
                        new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE)));
            }

            private static UUID identity(String value) {
                return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
            }
        };
    }
}
