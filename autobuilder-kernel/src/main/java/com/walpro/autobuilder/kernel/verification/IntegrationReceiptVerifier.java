package com.walpro.autobuilder.kernel.verification;

import com.walpro.autobuilder.kernel.command.integration.ResolveIntegrationCommand;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.integration.Integration;

import java.util.List;

/**
 * Checks the trusted external receipt, including deletion or absence proofs.
 * A recovery receipt must attest that previous writers have been fenced out.
 */
public interface IntegrationReceiptVerifier {
    List<Violation> verify(ResolveIntegrationCommand command, Integration integration, DecisionContext context);
}
