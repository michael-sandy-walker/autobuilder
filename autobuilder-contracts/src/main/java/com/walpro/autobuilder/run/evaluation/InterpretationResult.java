package com.walpro.autobuilder.run.evaluation;

import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;

public record InterpretationResult(
        double current,
        Double previous,
        Double delta,
        boolean success,
        MutationAcceptanceState mutationState,
        boolean fingerprintRepeated,
        GoalProgressState goalProgress
) {}
