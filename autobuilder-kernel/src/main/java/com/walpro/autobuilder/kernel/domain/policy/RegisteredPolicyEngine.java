package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/** Evaluates the active, applicable versions from a fixed policy registry. */
public final class RegisteredPolicyEngine implements PolicyEngine {

    private final Map<PolicyReference, KernelPolicy<?>> policies;

    public RegisteredPolicyEngine(Collection<KernelPolicy<?>> policies) {
        Map<PolicyReference, KernelPolicy<?>> registry = new HashMap<>();
        for (var policy : policies) {
            if (registry.putIfAbsent(policy.reference(), policy) != null) {
                throw new IllegalArgumentException("Duplicate policy " + policy.reference());
            }
        }
        this.policies = Map.copyOf(registry);
    }

    @Override
    public PolicyEvaluationReport evaluate(
            KernelCommand command, KernelSnapshot snapshot, AuthorityContext authority
    ) {
        var outcomes = new LinkedHashMap<PolicyReference, PolicyDecision>();
        var violations = new ArrayList<Violation>();
        var references = snapshot.activePolicies().stream().sorted(
                Comparator.comparing((PolicyReference ref) -> ref.id().value().namespace())
                        .thenComparing(ref -> ref.id().value().name())
                        .thenComparing(ref -> ref.version().value())
        ).toList();

        for (var reference : references) {
            var policy = policies.get(reference);
            if (policy == null) {
                violations.add(violation(reference, "Active policy is unavailable"));
            } else if (policy.commandType().isInstance(command)) {
                var outcome = evaluate(policy, command, snapshot, authority);
                outcomes.put(reference, outcome);
                if (outcome instanceof PolicyDecision.Denied denied) {
                    var explanation = denied.reasons().isEmpty()
                            ? "Policy denied the command" : String.join(", ", denied.reasons());
                    violations.add(violation(reference, explanation));
                }
            }
        }
        return new PolicyEvaluationReport(outcomes, violations);
    }

    private <C extends KernelCommand> PolicyDecision evaluate(
            KernelPolicy<C> policy, KernelCommand command, KernelSnapshot snapshot, AuthorityContext authority
    ) {
        return policy.evaluate(policy.commandType().cast(command), snapshot, authority);
    }

    private Violation violation(PolicyReference reference, String message) {
        return new Violation(RejectionCode.POLICY_VIOLATION, message, Map.of(
                "policy", reference.id().value().toString(), "version", reference.version().value()
        ));
    }
}
