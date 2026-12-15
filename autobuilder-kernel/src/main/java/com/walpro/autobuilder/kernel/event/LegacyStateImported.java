package com.walpro.autobuilder.kernel.event;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttempt;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalRelationship;
import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;

import java.util.List;
import java.util.Map;

/** Bootstraps the published baseline and byte-linked legacy proposals without granting authority. */
public record LegacyStateImported(List<Goal> goals, List<GoalRelationship> relationships,
                                  Map<String, ArtifactRevision> baseline, List<ExecutionAttempt> attempts,
                                  List<MutationProposal> proposals, List<Evidence> evidence,
                                  Map<String, GoalId> goalSources) implements DomainEvent {
    public LegacyStateImported {
        goalSources = goalSources == null ? Map.of() : Map.copyOf(goalSources);
    }
}
