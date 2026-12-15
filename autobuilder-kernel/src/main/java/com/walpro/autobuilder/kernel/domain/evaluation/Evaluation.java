package com.walpro.autobuilder.kernel.domain.evaluation;

import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public record Evaluation(
        UUID evaluationId,
        EvidenceSubject subject,
        CapabilityReference evaluator,
        List<CriterionAssessment> assessments,
        Set<EvidenceId> observations,
        String summary,
        Instant evaluatedAt
) {

    public Evaluation {
        assessments = List.copyOf(assessments);
        observations = Set.copyOf(observations);
    }
}