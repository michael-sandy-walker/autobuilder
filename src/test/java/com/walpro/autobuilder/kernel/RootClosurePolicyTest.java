package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.RootClosurePolicy.Gate;
import com.walpro.autobuilder.kernel.RootClosurePolicy.RequestGate;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class RootClosurePolicyTest {
    @Test
    void rootClosureWaitsForARealTerminalLedger() {
        assertThat(RootClosurePolicy.canEvaluate(GoalStatus.ACTIVE, List.of())).isFalse();
        assertThat(RootClosurePolicy.canEvaluate(GoalStatus.ACTIVE, List.of(GoalStatus.ACTIVE))).isFalse();
        assertThat(RootClosurePolicy.canEvaluate(GoalStatus.COMPLETED, List.of(GoalStatus.SUBSUMED))).isFalse();
        assertThat(RootClosurePolicy.canEvaluate(GoalStatus.ACTIVE, List.of(GoalStatus.SUBSUMED))).isTrue();
    }

    @Test
    void ledgerRequestsVerificationOrGivesUpOnlyWhenNoBlockerWasReopened() {
        assertThat(RootClosurePolicy.afterLedger("root", List.of(), List.of("criterion"), 2, 1))
                .isEqualTo(new RootClosurePolicy.RunGates(List.of("criterion"),
                        "closure ledger clear: 2 subgoal(s) accounted for (1 subsumed)"));

        var blockers = new RootClosurePolicy.RecoverBlockers("root", List.of("leaf: unmet"));
        assertThat(RootClosurePolicy.afterLedger("root", blockers.blockers(), List.of(), 0, 0))
                .isEqualTo(blockers);
        assertThat(RootClosurePolicy.afterRecovery(blockers, 2)).isEqualTo(new RootClosurePolicy.Reopened(2));
        assertThat(RootClosurePolicy.afterRecovery(blockers, 0))
                .isEqualTo(new RootClosurePolicy.GiveUpRoot("root", blockers.blockers(), "1 subgoal(s) blocking closure"));
    }

    @Test
    void gatesRunInOrderAndAnyBlockStopsBeforeCompleting() {
        RootClosurePolicy.GateStep step = RootClosurePolicy.firstGate();
        for (Gate gate : List.of(Gate.COVERAGE, Gate.PACKAGE, Gate.BOOT, Gate.RUNNABLE_REPAIR,
                Gate.WIRING, Gate.TESTS, Gate.CRITERIA, Gate.INPUT_INTENT)) {
            var request = new RequestGate(gate, gate == Gate.INPUT_INTENT ? "verified" : null);
            assertThat(step).isEqualTo(request);
            var blocked = new RootClosurePolicy.Blocked("test block", List.of("repair"));
            assertThat(RootClosurePolicy.afterGate(request, blocked))
                    .isEqualTo(new RootClosurePolicy.Stop(gate, blocked));
            step = RootClosurePolicy.afterGate(request, gate == Gate.CRITERIA
                    ? new RootClosurePolicy.CriteriaPassed("verified") : new RootClosurePolicy.Pass());
        }
        assertThat(step).isEqualTo(new RootClosurePolicy.CompleteRoot("verified"));
        var deferred = new RootClosurePolicy.Deferred("no verdict");
        assertThat(RootClosurePolicy.afterGate(new RequestGate(Gate.CRITERIA, null), deferred))
                .isEqualTo(new RootClosurePolicy.Stop(Gate.CRITERIA, deferred));
    }

    @Test
    void authoredCriteriaAreAdvisoryButUnbankedRequiredCriteriaCanReopenCompletedWorkOnce() {
        var advisory = RootClosurePolicy.check(GoalStatus.COMPLETED, 2, Map.of(1, true), index -> index == 2);
        var blocker = RootClosurePolicy.check(GoalStatus.COMPLETED, 2, Map.of(1, true), index -> false);

        assertThat(advisory.passes()).isTrue();
        assertThat(RootClosurePolicy.blocksRoot(blocker, false)).isTrue();
        assertThat(RootClosurePolicy.blocksRoot(blocker, true)).isFalse();
        assertThat(RootClosurePolicy.reopenContradictedCompletion(GoalStatus.COMPLETED, blocker, 0)).isTrue();
        assertThat(RootClosurePolicy.reopenContradictedCompletion(GoalStatus.COMPLETED, blocker, 1)).isFalse();
    }
}
