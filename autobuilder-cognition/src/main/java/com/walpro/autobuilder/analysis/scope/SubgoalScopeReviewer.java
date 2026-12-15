package com.walpro.autobuilder.analysis.scope;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.goal.GoalEntity;

import java.util.List;

import com.walpro.autobuilder.run.analysis.ScopeAssessment;
public interface SubgoalScopeReviewer {
    ScopeAssessment assess(CycleContextData ctx, List<GoalEntity> remainingGoals, List<GoalEntity> completedGoals);
}