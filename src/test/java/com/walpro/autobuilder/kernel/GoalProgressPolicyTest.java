package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.GoalProgressPolicy.AwaitMerge;
import com.walpro.autobuilder.kernel.GoalProgressPolicy.Fulfill;
import com.walpro.autobuilder.kernel.GoalProgressPolicy.NoDiffVerdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

class GoalProgressPolicyTest {
    @Test
    void rollbackAndScopeVetoAdvancementBeforeCompletionEvidenceIsConsidered() {
        assertThat(GoalProgressPolicy.cycleBlock(true, true, true))
                .isEqualTo(GoalProgressPolicy.CycleBlock.ROLLED_BACK);
        assertThat(GoalProgressPolicy.cycleBlock(false, true, true))
                .isEqualTo(GoalProgressPolicy.CycleBlock.SUBGOAL_MISMATCH);
        assertThat(GoalProgressPolicy.cycleBlock(false, false, true))
                .isEqualTo(GoalProgressPolicy.CycleBlock.OUT_OF_SCOPE);
    }

    @Test
    void bankedCriteriaNeedBothPriorMergeAndNoActiveDescendants() {
        assertThat(GoalProgressPolicy.canCompleteFromBank("leaf", () -> true, () -> 1, () -> true)).isTrue();
        assertThat(GoalProgressPolicy.canCompleteFromBank("leaf", () -> true, () -> 0, () -> true)).isFalse();
        assertThat(GoalProgressPolicy.canCompleteFromBank("leaf", () -> true, () -> 1, () -> false)).isFalse();
    }

    @Test
    void newAcceptedWorkMustLandUnlessExistingEvidenceSupportsCompletion() {
        assertThat(GoalProgressPolicy.assessCycleCompletion("leaf", true, 0.9, "checked",
                true, false, () -> false, () -> 0, true, List.of(2))).isEqualTo(new AwaitMerge());
        var expected = new Fulfill("leaf", "fulfilled (score=0.90): checked", true, List.of(2));
        assertThat(GoalProgressPolicy.assessCycleCompletion("leaf", true, 0.9, "checked",
                true, false, () -> true, () -> 0, true, List.of(2))).isEqualTo(expected);
        assertThat(GoalProgressPolicy.assessCycleCompletion("leaf", true, 0.9, "checked",
                true, false, () -> false, () -> 1, true, List.of(2))).isEqualTo(expected);
    }

    @Test
    void convergenceUsesTheBankBeforeRequestingNewEvidence() {
        var banked = GoalProgressPolicy.beforeConvergencePause("leaf", true, () -> {
            throw new AssertionError("verification should not run when criteria are already banked");
        });
        assertThat(banked).contains(new GoalProgressPolicy.VerifiedCompletion(
                "leaf", "T2-EH: criteria already banked — promoted before convergence-stall pause"));
        assertThat(GoalProgressPolicy.beforeConvergencePause("leaf", false, Map::of)).isEmpty();
        assertThat(GoalProgressPolicy.beforeConvergencePause("leaf", false, () -> Map.of(1, true))).isPresent();
    }

    @Test
    void observedCriteriaAndDescriptionSurfaceCanEachRefuseCompletion() {
        assertThat(GoalProgressPolicy.observedLeafRefusal(Optional.of("criterion failed"), () -> {
            throw new AssertionError("surface query should not run after a criteria refusal");
        })).contains("criterion failed");
        assertThat(GoalProgressPolicy.observedLeafRefusal(Optional.empty(), () -> false))
                .contains("the surface its description names is not built yet");
        assertThat(GoalProgressPolicy.observedLeafRefusal(Optional.empty(), () -> true)).isEmpty();
    }

    @Test
    void postCycleEvidenceKeepsAbstentionAndRegressionDistinct() {
        assertThat(GoalProgressPolicy.noDiffMatchesActiveGoal("previous", "leaf")).isFalse();
        assertThat(GoalProgressPolicy.noDiffRefusal(true, Map.of(1, false))).isEqualTo("build-failed");
        assertThat(GoalProgressPolicy.noDiffRefusal(false, Map.of(1, false))).isEqualTo("criteria-unmet");
        assertThat(GoalProgressPolicy.noDiffVerdict(Map.of(1, false), () -> false))
                .isEqualTo(NoDiffVerdict.VERIFIED_UNMET);
        assertThat(GoalProgressPolicy.noDiffVerdict(Map.of(), () -> true))
                .isEqualTo(NoDiffVerdict.VERIFICATION_ABSTAINED);
        assertThat(GoalProgressPolicy.noDiffVerdict(Map.of(), () -> false)).isEqualTo(NoDiffVerdict.ALLOW);
        assertThat(GoalProgressPolicy.fingerprintEvidenceCanComplete(0.75, null)).isTrue();
        assertThat(GoalProgressPolicy.fingerprintEvidenceCanComplete(0.75, 0.85)).isFalse();
    }
}
