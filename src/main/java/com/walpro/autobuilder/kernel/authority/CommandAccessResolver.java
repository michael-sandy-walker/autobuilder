package com.walpro.autobuilder.kernel.authority;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Optional;

public interface CommandAccessResolver {

    Optional<List<AccessRequirement>> resolve(
            KernelCommand command,
            KernelSnapshot snapshot
    );
}