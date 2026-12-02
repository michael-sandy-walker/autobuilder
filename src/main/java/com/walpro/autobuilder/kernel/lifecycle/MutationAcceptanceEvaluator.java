package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Set;

/**
 * Extension point for judging whether the supplied evidence justifies accepting
 * a proposal. The handler owns the lifecycle checks and decision event.
 */
public interface MutationAcceptanceEvaluator {

    List<Violation> evaluate(
            Mutation mutation,
            Set<EvidenceId> supportingEvidence,
            KernelSnapshot snapshot,
            DecisionContext context
    );
}