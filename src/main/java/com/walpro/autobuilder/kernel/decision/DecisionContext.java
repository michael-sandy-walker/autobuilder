package com.walpro.autobuilder.kernel.decision;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.policy.PolicyReference;

import java.time.Instant;
import java.util.Set;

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