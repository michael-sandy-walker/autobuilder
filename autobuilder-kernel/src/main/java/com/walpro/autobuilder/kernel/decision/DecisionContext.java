package com.walpro.autobuilder.kernel.decision;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;

/**
 * Supplies the actor, decision time and policy references used to attribute a
 * decision. A future dispatcher must assemble these from trusted runtime data.
 */
public record DecisionContext(
        ActorId actor,
        Instant decisionTime,
        Set<PolicyReference> evaluatedPolicies
) {

    public DecisionContext {
        evaluatedPolicies =
                Set.copyOf(evaluatedPolicies);
    }
}