package com.walpro.autobuilder.agent.merge.model;

import com.walpro.autobuilder.model.SubgoalMetadata;

import java.util.Set;

public record FileVariant(
        String content,
        Set<SubgoalMetadata> subgoals,
        String originCycleId,
        Double evaluationScore,
        String proposalId
) {
    public FileVariant(String content, Set<SubgoalMetadata> subgoals, String originCycleId, Double evaluationScore) {
        this(content, subgoals, originCycleId, evaluationScore, originCycleId);
    }
}
