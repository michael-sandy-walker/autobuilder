package com.walpro.autobuilder.kernel.domain.evidence;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

public sealed interface EvidenceSubject {

    record ArtifactSubject(
            ArtifactReference artifact
    ) implements EvidenceSubject {}

    record MutationSubject(
            MutationId mutationId
    ) implements EvidenceSubject {}

    record GoalSubject(
            GoalId goalId
    ) implements EvidenceSubject {}

    record CapabilitySubject(
            CapabilityReference capability
    ) implements EvidenceSubject {}
}