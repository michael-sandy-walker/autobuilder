package com.walpro.autobuilder.kernel.invariant;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.*;

/**
 * Collects violations from the registered invariants that apply to the command.
 * The caller uses the resulting rejection to stop the decision pipeline.
 */
public final class InvariantEngine {

    private final List<KernelInvariant<?>> invariants;

    public InvariantEngine(
            Collection<KernelInvariant<?>> invariants
    ) {
        this.invariants = List.copyOf(invariants);
    }

    public Optional<Rejected> validate(
            KernelCommand command,
            KernelSnapshot snapshot
    ) {

        List<Violation> violations =
                invariants.stream()
                        .flatMap(invariant ->
                                invariant.dispatch(
                                        command,
                                        snapshot
                                ).stream()
                        )
                        .toList();

        return violations.isEmpty()
                ? Optional.empty()
                : Optional.of(new Rejected(violations));
    }
}