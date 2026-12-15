package com.walpro.autobuilder.kernel.handler.integration;

import com.walpro.autobuilder.kernel.command.integration.ReportIntegrationFailureCommand;
import com.walpro.autobuilder.kernel.decision.Accepted;
import com.walpro.autobuilder.kernel.decision.DecisionContext;
import com.walpro.autobuilder.kernel.decision.KernelDecision;
import com.walpro.autobuilder.kernel.decision.Rejected;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.domain.integration.ArtifactReservation;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationFailure;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.event.integration.IntegrationFailed;
import com.walpro.autobuilder.kernel.handler.CommandHandler;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.Optional;
import java.util.stream.Collectors;

/** Keeps reservations intact when publication may have failed partway. */
public final class ReportIntegrationFailureHandler implements CommandHandler<ReportIntegrationFailureCommand> {
    @Override
    public Class<ReportIntegrationFailureCommand> commandType() {
        return ReportIntegrationFailureCommand.class;
    }

    @Override
    public KernelDecision handle(
            ReportIntegrationFailureCommand command, KernelSnapshot snapshot, DecisionContext context
    ) {
        var integration = snapshot.integrations().get(command.integrationId());
        if (integration == null) {
            return Rejected.of(RejectionCode.INTEGRATION_NOT_FOUND);
        }
        if (integration.status() != IntegrationStatus.IN_PROGRESS) {
            return Rejected.of(RejectionCode.INVALID_STATE_TRANSITION);
        }
        var affected = integration.reservations().stream().map(ArtifactReservation::artifactId)
                .collect(Collectors.toUnmodifiableSet());
        return Accepted.of(new IntegrationFailed(new IntegrationFailure(command.integrationId(),
                "UNCERTAIN_PUBLICATION", command.reason(), affected, Optional.empty(), true, context.decisionTime())));
    }
}
