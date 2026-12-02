package com.walpro.autobuilder.kernel.lifecycle;

import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.mutation.Mutation;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Set;

public interface MutationAcceptanceEvaluator {

    List<Violation> evaluate(
            Mutation mutation,
            Set<EvidenceId> supportingEvidence,
            KernelSnapshot snapshot,
            DecisionContext context
    );
}