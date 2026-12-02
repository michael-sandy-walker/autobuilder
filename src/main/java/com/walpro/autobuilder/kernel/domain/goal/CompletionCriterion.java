package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

public record CompletionCriterion(
        CriterionId id,
        CriterionType type,
        String description,
        ContentReference specification,
        EvidenceRequirement evidenceRequirement,
        CriterionImportance importance
) {}