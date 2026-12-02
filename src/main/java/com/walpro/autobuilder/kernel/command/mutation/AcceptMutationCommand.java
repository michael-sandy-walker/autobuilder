package com.walpro.autobuilder.kernel.command.mutation;

import com.walpro.autobuilder.kernel.command.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;

import java.util.Objects;
import java.util.Set;

public record AcceptMutationCommand(
        CommandMetadata metadata,
        MutationId mutationId,
        Set<EvidenceId> supportingEvidence,
        String justification
) implements KernelCommand {

    public AcceptMutationCommand {
        Objects.requireNonNull(metadata);
        Objects.requireNonNull(mutationId);

        supportingEvidence =
                Set.copyOf(supportingEvidence);

        if (justification == null
                || justification.isBlank()) {

            throw new IllegalArgumentException(
                    "Acceptance justification is required"
            );
        }
    }
}