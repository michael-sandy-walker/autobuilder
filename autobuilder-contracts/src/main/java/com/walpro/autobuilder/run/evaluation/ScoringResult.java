package com.walpro.autobuilder.run.evaluation;

import com.walpro.autobuilder.run.analysis.HeuristicFinding;

import java.util.List;
import java.util.Map;

public record ScoringResult(
        Double globalScore,
        Double lastGlobalScore,
        Double lastAcceptedGoalScore,
        Double lastGoalEvaluationScore,
        Map<String, Double> perFileScores,
        List<HeuristicFinding> findings,
        Map<String, List<Double>> scoreHistoryByFile,
        Map<String, Double> scoreDeltas,
        String goalId
) {}
