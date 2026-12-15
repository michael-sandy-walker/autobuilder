package com.walpro.autobuilder.kernel.command.goal;

import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.event.goal.GoalDispositionRecorded;

public record RecordGoalDisposition(CommandMetadata metadata, GoalDispositionRecorded disposition) implements KernelCommand {}
