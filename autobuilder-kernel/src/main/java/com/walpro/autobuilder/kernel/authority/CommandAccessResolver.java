package com.walpro.autobuilder.kernel.authority;

import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;
import java.util.Optional;

/**
 * Maps a command and its target state to the permission and resource pairs
 * that {@link AuthorityVerifier} checks.
 */
public interface CommandAccessResolver {

    Optional<List<AccessRequirement>> resolve(
            KernelCommand command,
            KernelSnapshot snapshot
    );
}