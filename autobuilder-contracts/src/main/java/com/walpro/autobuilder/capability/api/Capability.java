package com.walpro.autobuilder.capability.api;

import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;

public interface Capability<I, O> {

    CapabilityDescriptor descriptor();

    /**
     * The longest one {@link #execute} may take, as the provider states it; the host gives its attempt this long before
     * it ends. Two minutes unless the provider says otherwise.
     */
    default java.time.Duration longestInvocation() {
        return java.time.Duration.ofMinutes(2);
    }

    CapabilityResult<O> execute(
            I input,
            ExecutionContext context
    );
}