package com.walpro.autobuilder.kernel.command.integration;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationProposal;

import java.time.Instant;
import java.util.Objects;

/** Requests reservations for the exact artifacts in a synthesized proposal. */
public record BeginIntegrationCommand(
        CommandMetadata metadata, IntegrationProposal proposal, Instant expiresAt
) implements KernelCommand {
    public BeginIntegrationCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(proposal);
        Objects.requireNonNull(expiresAt);
    }
}
