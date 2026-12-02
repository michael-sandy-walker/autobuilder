package com.walpro.autobuilder.kernel.policy;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.Optional;

public interface PolicyEngine {

    Optional<Rejected> evaluate(
            KernelCommand command,
            KernelSnapshot snapshot,
            AuthorityContext authority
    );
}