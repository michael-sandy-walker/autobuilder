package com.walpro.autobuilder.kernel.handler;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

/**
 * Decides one typed operation against the supplied snapshot. Dispatch is intended
 * to follow authority, invariant and policy checks. Handlers return events or
 * violations for the caller to process.
 */
public interface CommandHandler<C extends KernelCommand> {

    Class<C> commandType();

    KernelDecision handle(
            C command,
            KernelSnapshot snapshot,
            DecisionContext context
    );

    default KernelDecision dispatch(
            KernelCommand command,
            KernelSnapshot snapshot,
            DecisionContext context
    ) {

        return handle(
                commandType().cast(command),
                snapshot,
                context
        );
    }
}