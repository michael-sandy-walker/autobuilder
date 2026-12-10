package com.walpro.autobuilder.analysis.problem;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.analysis.HeuristicFinding;
import com.walpro.autobuilder.run.CycleContextData;

import java.util.List;

import com.walpro.autobuilder.run.analysis.ProblemContext;
public interface ProblemDetector {
    ProblemContext detectAndUpdate(CycleContextData ctx, EvaluationOutcome outcome, List<HeuristicFinding> findings);
}
