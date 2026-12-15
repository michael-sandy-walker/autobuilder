package com.walpro.autobuilder.kernel.verification;

import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationProposal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;

/** Assesses whether evidence approves the synthesized change set before reservations are granted. */
public interface IntegrationProposalVerifier {
    List<Violation> verify(IntegrationProposal proposal, KernelSnapshot snapshot, DecisionContext context);
}
