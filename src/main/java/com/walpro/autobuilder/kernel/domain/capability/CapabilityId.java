package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.*;

import java.util.Objects;

public record CapabilityId(QualifiedName value)
        implements DomainId<QualifiedName> {

    public CapabilityId {
        Objects.requireNonNull(value);
    }

    public CapabilityId(String namespace, String name) {
        this(new QualifiedName(namespace, name));
    }
}