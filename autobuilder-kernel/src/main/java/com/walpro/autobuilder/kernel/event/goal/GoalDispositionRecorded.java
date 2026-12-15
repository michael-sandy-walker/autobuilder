package com.walpro.autobuilder.kernel.event.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.DomainEvent;

import java.util.Set;

/** A planning or lifecycle decision distinct from finding a criterion satisfied. */
public record GoalDispositionRecorded(GoalId goalId, Kind kind, Set<GoalId> followUp, String rationale)
        implements DomainEvent {
    public enum Kind {
        DELEGATED, GRADUATED, SUBSUMED, ABANDONED, REOPENED, REGROUNDED;

        /** The status a recorded disposition of this kind leaves its goal in. */
        public GoalStatus resultingStatus() {
            return switch (this) {
                case SUBSUMED, DELEGATED, GRADUATED -> GoalStatus.SUBSUMED;
                case ABANDONED -> GoalStatus.FAILED;
                case REOPENED, REGROUNDED -> GoalStatus.ACTIVE;
            };
        }
    }

    public GoalDispositionRecorded {
        followUp = Set.copyOf(followUp);
    }
}
