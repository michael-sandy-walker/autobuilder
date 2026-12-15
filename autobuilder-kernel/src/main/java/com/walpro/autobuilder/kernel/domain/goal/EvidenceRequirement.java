package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.evidence.EvidenceType;

import java.util.Set;

public record EvidenceRequirement(
        Set<EvidenceType> acceptedTypes,
        int minimumVerifiedAssessments,
        boolean independentVerificationRequired
) {

    public EvidenceRequirement {
        acceptedTypes = Set.copyOf(acceptedTypes);

        if (acceptedTypes.isEmpty()) {
            throw new IllegalArgumentException(
                    "Evidence types are required"
            );
        }

        if (minimumVerifiedAssessments < 1) {
            throw new IllegalArgumentException(
                    "At least one assessment is required"
            );
        }
    }
}