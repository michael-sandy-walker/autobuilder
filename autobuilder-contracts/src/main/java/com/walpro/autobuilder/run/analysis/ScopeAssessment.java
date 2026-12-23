package com.walpro.autobuilder.run.analysis;

public record ScopeAssessment(
        ScopeFit fit,
        String message,
        String bestMatchingSubGoalId
) {
}