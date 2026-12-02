package com.walpro.autobuilder.kernel.domain.evidence;

import com.walpro.autobuilder.kernel.domain.artifact.*;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;

public record Evidence(
        EvidenceId id,
        EvidenceType type,
        EvidenceSubject subject,
        Map<ArtifactId, VersionId> evaluatedVersions,
        ActorId producer,
        Optional<ExecutionAttemptId> attemptId,
        ContentReference payload,
        Instant recordedAt
) {

    public Evidence {
        evaluatedVersions =
                Map.copyOf(evaluatedVersions);
    }
}