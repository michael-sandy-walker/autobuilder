package com.walpro.autobuilder.kernel.invariant.mutation;

import com.walpro.autobuilder.kernel.command.mutation.AcceptMutationCommand;
import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.invariant.KernelInvariant;
import com.walpro.autobuilder.kernel.invariant.artifact.ArtifactBaseVersions;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Map;

/**
 * Checks the availability of new artifact identities and the freshness of
 * existing base versions. Integration must check again before reserving writes.
 */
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
        var mutation = snapshot.findMutation(command.mutationId());
        if (mutation.isEmpty()) {
            return List.of(new Violation(
                    RejectionCode.MUTATION_NOT_FOUND, "Unknown mutation", Map.of()
            ));
        }

        return ArtifactBaseVersions.validate(mutation.get().changes(), snapshot);
    }
}
