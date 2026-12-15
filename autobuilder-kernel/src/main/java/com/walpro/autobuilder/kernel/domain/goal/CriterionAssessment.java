package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Records one assessor’s conclusion about a specific criterion specification
 * and artifact versions, together with the evidence used to reach it.
 */
public record CriterionAssessment(
        UUID assessmentId,
        GoalId goalId,
        CriterionId criterionId,
        String criterionSpecificationDigest,
        AssessmentOutcome outcome,
        Map<ArtifactId, ArtifactVersion> evaluatedVersions,
        Set<EvidenceId> supportingEvidence,
        CapabilityReference evaluator,
        ActorId assessor,
        String explanation,
        Instant assessedAt
) {

    public CriterionAssessment {
        evaluatedVersions =
                Map.copyOf(evaluatedVersions);

        supportingEvidence =
                Set.copyOf(supportingEvidence);
    }
}