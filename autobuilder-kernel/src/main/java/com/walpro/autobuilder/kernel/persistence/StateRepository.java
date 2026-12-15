package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.state.KernelSnapshot;

/**
 * Port for loading the current revisioned snapshot used to decide commands.
 */
public interface StateRepository {

    KernelSnapshot load();
}