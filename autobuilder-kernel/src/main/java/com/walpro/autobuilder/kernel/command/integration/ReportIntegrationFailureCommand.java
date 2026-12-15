package com.walpro.autobuilder.kernel.command.integration;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;

import java.util.Objects;

/** Reports an inconclusive write and requests that the integration be held for recovery. */
public record ReportIntegrationFailureCommand(
        CommandMetadata metadata, IntegrationId integrationId, String reason
) implements KernelCommand {
    public ReportIntegrationFailureCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(integrationId);
        if (reason == null || reason.isBlank()) {
            throw new IllegalArgumentException("A recovery reason is required");
        }
    }
}
