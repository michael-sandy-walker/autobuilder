package com.walpro.autobuilder.kernel.policy;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.policy.*;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

public interface KernelPolicy<C extends KernelCommand> {

    PolicyReference reference();

    Class<C> commandType();

    PolicyDecision evaluate(
            C command,
            KernelSnapshot snapshot,
            AuthorityContext authority
    );
}