package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.domain.*;

import java.util.Objects;

public record PolicyId(QualifiedName value)
        implements DomainId<QualifiedName> {

    public PolicyId {
        Objects.requireNonNull(value);
    }

    public PolicyId(String namespace, String name) {
        this(new QualifiedName(namespace, name));
    }
}