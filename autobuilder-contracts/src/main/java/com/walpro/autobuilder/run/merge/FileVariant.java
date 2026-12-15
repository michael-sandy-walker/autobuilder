package com.walpro.autobuilder.run.merge;

import com.walpro.autobuilder.model.SubgoalMetadata;

import java.util.Set;

public record FileVariant(
        String content,
        Set<SubgoalMetadata> subgoals,
        String originCycleId,
        Double evaluationScore
) {}
