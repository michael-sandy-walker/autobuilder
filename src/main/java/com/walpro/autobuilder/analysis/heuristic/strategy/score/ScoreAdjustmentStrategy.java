package com.walpro.autobuilder.analysis.heuristic.strategy.score;

import java.util.List;

import com.walpro.autobuilder.analysis.heuristic.HeuristicOpinion;
import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;

public interface ScoreAdjustmentStrategy {
    Double adjustScore(EvaluationOutcome original, List<HeuristicOpinion> opinions);
}
