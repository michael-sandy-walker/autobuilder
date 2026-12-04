package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

/** A planning or lifecycle decision distinct from finding a criterion satisfied. */
public record GoalDispositionRecorded(GoalId goalId, Kind kind, Set<GoalId> followUp, String rationale)
        implements DomainEvent {
    public enum Kind { DELEGATED, GRADUATED, SUBSUMED, ABANDONED, REOPENED, REGROUNDED }

    public GoalDispositionRecorded {
        followUp = Set.copyOf(followUp);
    }
}
