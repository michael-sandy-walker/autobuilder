package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.decision.Violation;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Captures the outcome of each evaluated policy and any violations that block
 * the command. The evaluated references are available for decision provenance.
 */
public record PolicyEvaluationReport(
        Map<PolicyReference, PolicyDecision> outcomes,
        List<Violation> violations
) {
    public PolicyEvaluationReport {
        outcomes = Map.copyOf(outcomes);
        violations = List.copyOf(violations);
    }

    public Set<PolicyReference> evaluatedPolicies() {
        return outcomes.keySet();
    }
}
