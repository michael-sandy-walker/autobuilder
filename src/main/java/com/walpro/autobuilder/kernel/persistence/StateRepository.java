package com.walpro.autobuilder.kernel.persistence;

import com.walpro.autobuilder.kernel.state.KernelSnapshot;

public interface StateRepository {

    KernelSnapshot load();
}