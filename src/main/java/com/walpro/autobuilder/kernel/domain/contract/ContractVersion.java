package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.VersionId;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;

import java.time.Instant;
import java.util.Set;

public record ContractVersion(
        ContractReference reference,
        Set<VersionId> predecessorVersions,
        ActorId createdBy,
        Instant createdAt
) {

    public ContractVersion {
        predecessorVersions =
                Set.copyOf(predecessorVersions);
    }
}