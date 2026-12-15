package com.walpro.autobuilder.run.analysis;

public record ScopeAssessment(
        ScopeFit fit,
        double confidence,
        String message,
        String bestMatchingSubGoalId
) {
}