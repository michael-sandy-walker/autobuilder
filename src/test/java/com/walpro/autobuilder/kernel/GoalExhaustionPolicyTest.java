package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.GoalExhaustionPolicy.Verification;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class GoalExhaustionPolicyTest {
    @Test
    void verificationControlsCompletionBankingAndReplacement() {
        assertThat(GoalExhaustionPolicy.afterVerification(Map.of(), 0, 3))
                .isEqualTo(new Verification(false, false, false));
        assertThat(GoalExhaustionPolicy.afterVerification(Map.of(1, true), 0, 3))
                .isEqualTo(new Verification(true, true, false));
        assertThat(GoalExhaustionPolicy.afterVerification(Map.of(1, false), 0, 3))
                .isEqualTo(new Verification(true, false, false));
        assertThat(GoalExhaustionPolicy.afterVerification(Map.of(1, true, 2, false), 1, 3))
                .isEqualTo(new Verification(true, false, true));
        assertThat(GoalExhaustionPolicy.afterVerification(Map.of(1, true, 2, false), 2, 3))
                .isEqualTo(new Verification(true, false, false));
    }

    @Test
    void aCompletedSiblingPreventsParentExhaustionEvenAtTheThreshold() {
        int threshold = GoalExhaustionPolicy.parentThreshold(4, 1);
        assertThat(threshold).isEqualTo(3);
        assertThat(GoalExhaustionPolicy.exhaustParent(3, 0, threshold)).isTrue();
        assertThat(GoalExhaustionPolicy.exhaustParent(3, 1, threshold)).isFalse();
    }
}
