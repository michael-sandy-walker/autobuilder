package com.walpro.autobuilder.kernel.invariant;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;

/**
 * Defines a mandatory, command-specific consistency rule. Dispatch applies the
 * rule only to commands of its declared type.
 */
public interface KernelInvariant<C extends KernelCommand> {

    Class<C> commandType();

    List<Violation> validate(
            C command,
            KernelSnapshot snapshot
    );

    default List<Violation> dispatch(
            KernelCommand command,
            KernelSnapshot snapshot
    ) {

        if (!commandType().isInstance(command)) {
            return List.of();
        }

        return validate(
                commandType().cast(command),
                snapshot
        );
    }
}