package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

import java.util.Set;

public record PolicyDescriptor(
        PolicyReference reference,
        Set<String> applicableCommandTypes,
        ContentReference specification,
        boolean mandatory
) {

    public PolicyDescriptor {
        applicableCommandTypes =
                Set.copyOf(applicableCommandTypes);
    }
}