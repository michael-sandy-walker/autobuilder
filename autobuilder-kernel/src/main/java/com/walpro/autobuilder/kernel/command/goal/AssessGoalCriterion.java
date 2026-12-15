package com.walpro.autobuilder.kernel.command.goal;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.goal.CriterionAssessment;

public record AssessGoalCriterion(CommandMetadata metadata, CriterionAssessment assessment,
                                  Evidence evidence) implements KernelCommand {}
