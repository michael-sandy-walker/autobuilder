package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import org.hibernate.sql.exec.spi.ExecutionContext;

public interface Capability<I, O> {

    CapabilityDescriptor descriptor();

    CapabilityResult<O> execute(
            I input,
            ExecutionContext context
    );
}