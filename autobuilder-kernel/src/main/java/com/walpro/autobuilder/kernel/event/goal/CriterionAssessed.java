package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record CriterionAssessed(
        CriterionAssessment assessment
) implements DomainEvent {}