package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.UUID;

/** Records the identity and initial root goal of a project imported from Autobuilder. */
public record ProjectBootstrapped(UUID projectId, String legacyRootGoalId, Goal rootGoal) implements DomainEvent {}
