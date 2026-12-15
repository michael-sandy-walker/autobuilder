package com.walpro.autobuilder.kernel.command.integration;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationVerification;

import java.util.Objects;

/** Submits verification evidence applicable to the published revisions. */
public record VerifyIntegrationCommand(CommandMetadata metadata, IntegrationVerification verification)
        implements KernelCommand {
    public VerifyIntegrationCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(verification);
    }
}
