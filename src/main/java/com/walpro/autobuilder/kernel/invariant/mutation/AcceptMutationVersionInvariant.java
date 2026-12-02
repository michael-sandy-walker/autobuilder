package com.walpro.autobuilder.kernel.invariant.mutation;

import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.invariant.KernelInvariant;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.*;

public final class AcceptMutationVersionInvariant
        implements KernelInvariant<AcceptMutationCommand> {

    @Override
    public Class<AcceptMutationCommand> commandType() {
        return AcceptMutationCommand.class;
    }

    @Override
    public List<Violation> validate(
            AcceptMutationCommand command,
            KernelSnapshot snapshot
    ) {

        return snapshot.findMutation(
                        command.mutationId()
                )
                .map(mutation ->
                        mutation.changes().stream()
                                .filter(change ->
                                        !snapshot.isCurrentVersion(
                                                change.artifactId(),
                                                change.baseVersion()
                                        )
                                )
                                .map(change ->
                                        new Violation(
                                                RejectionCode.STALE_ARTIFACT_VERSION,
                                                "Artifact base version changed",
                                                Map.of(
                                                        "artifact",
                                                        change.artifactId().toString(),

                                                        "expectedVersion",
                                                        change.baseVersion().value()
                                                )
                                        )
                                )
                                .toList()
                )
                .orElseGet(() -> List.of(
                        new Violation(
                                RejectionCode.MUTATION_NOT_FOUND,
                                "Unknown mutation",
                                Map.of()
                        )
                ));
    }
}