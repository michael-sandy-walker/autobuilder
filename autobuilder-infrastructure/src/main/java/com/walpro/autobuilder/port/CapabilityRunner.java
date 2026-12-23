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
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;

/** Asking a capability that proposes no change itself: a planner, an evaluator, a verifier, a merger, an interpreter. */
public interface CapabilityRunner {

    /**
     * What a call is made for.
     *
     * @param cycle the loop cycle, as the run's logs name it
     * @param goals the goal the call serves, then the ones above it; the first still active is the attempt's
     */
    record Scope(String cycle, List<String> goals) {
        public Scope {
            goals = List.copyOf(goals);
        }

        /** The cycle's current subgoal, and the goal above it. */
        public static Scope of(CycleContextData cycle) {
            return new Scope(cycle.cycleName(), Stream.of(cycle.currentSubGoalId(), cycle.currentGoalId())
                    .filter(Objects::nonNull).toList());
        }
    }

    /**
     * The capability's answer to {@code request}, asked for {@code scope}.
     *
     * @param usable whether an answer can be used; one that cannot is recorded as a failed attempt and still returned
     */
    <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope, Predicate<O> usable);

    /** Why the project journal does not let {@code capability} be asked, as after a revocation; empty when it does. */
    default Optional<String> withheld(Capability<?, ?> capability) {
        return Optional.empty();
    }

    /** Asks the capability and records nothing: where there is no project journal. */
    static CapabilityRunner unrecorded() {
        return new CapabilityRunner() {
            @Override
            public <I, O> CapabilityResult<O> run(Capability<I, O> capability, I request, Scope scope,
                                                  Predicate<O> usable) {
                return capability.execute(request, new ExecutionContext(InvocationId.random(),
                        new ExecutionAttemptId(identity("attempt:" + scope.cycle())), null,
                        new ActorId(identity("agent:" + capability.descriptor().reference())), Instant.MAX,
                        new ResourceBudget(Duration.ofSeconds(Long.MAX_VALUE), Long.MAX_VALUE, Long.MAX_VALUE)));
            }

            private static UUID identity(String value) {
                return UUID.nameUUIDFromBytes(value.getBytes(StandardCharsets.UTF_8));
            }
        };
    }
}
