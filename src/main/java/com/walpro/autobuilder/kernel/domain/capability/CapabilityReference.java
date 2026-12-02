package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.DomainReference;

public record CapabilityReference(
        CapabilityId id,
        CapabilityVersion version
) implements DomainReference<
        CapabilityId,
        CapabilityVersion
        > {}