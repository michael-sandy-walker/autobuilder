package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.UUID;

public record CriterionAssessmentSuperseded(
        UUID previousAssessmentId,
        CriterionAssessment replacement,
        String reason
) implements DomainEvent {}