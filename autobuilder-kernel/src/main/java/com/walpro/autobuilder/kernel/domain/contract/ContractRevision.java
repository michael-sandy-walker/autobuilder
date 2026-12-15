package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;
import java.util.Set;

public record ContractRevision(
        ContractReference reference,
        Set<ContractVersion> predecessorVersions,
        ActorId createdBy,
        Instant createdAt
) {

    public ContractRevision {
        predecessorVersions =
                Set.copyOf(predecessorVersions);
    }
}
