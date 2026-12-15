package com.walpro.autobuilder.kernel.command.integration;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.integration.VerifiedExecutionReceipt;

import java.util.Objects;

/** Submits independently verified results for publication or baseline recovery. */
public record ResolveIntegrationCommand(
        CommandMetadata metadata, VerifiedExecutionReceipt proof, Resolution resolution
) implements KernelCommand {
    public ResolveIntegrationCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(proof);
        Objects.requireNonNull(resolution);
    }

    public enum Resolution {
        PUBLISH_SYNTHESIS,
        RESTORE_BASELINE
    }
}
