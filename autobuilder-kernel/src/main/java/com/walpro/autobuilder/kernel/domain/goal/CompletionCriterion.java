package com.walpro.autobuilder.kernel.domain.goal;

import com.walpro.autobuilder.kernel.domain.content.ContentReference;

/**
 * Specifies a condition for goal fulfillment and the evidence required to assess
 * it. Required criteria are evaluated by the goal completion evaluator.
 */
public record CompletionCriterion(
        CriterionId id,
        CriterionType type,
        String description,
        ContentReference specification,
        EvidenceRequirement evidenceRequirement,
        CriterionImportance importance
) {}