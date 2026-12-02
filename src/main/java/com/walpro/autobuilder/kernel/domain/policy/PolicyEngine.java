package com.walpro.autobuilder.kernel.policy;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.decision.*;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.Optional;

/**
 * Port for evaluating applicable governance rules against a command, snapshot
 * and runtime authority. Mandatory state consistency checks are modeled separately
 * as kernel invariants.
 */
public interface PolicyEngine {

    Optional<Rejected> evaluate(
            KernelCommand command,
            KernelSnapshot snapshot,
            AuthorityContext authority
    );
}