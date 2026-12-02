package com.walpro.autobuilder.kernel.domain.policy;

import com.walpro.autobuilder.kernel.domain.DomainReference;

public record PolicyReference(
        PolicyId id,
        PolicyVersion version
) implements DomainReference<PolicyId, PolicyVersion> {}