package com.walpro.autobuilder.goal;


import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CriteriaLedgerTest {

    private static final List<String> CRITERIA = List.of("records a debit", "records a credit", "shows the balance");

    @Test
    void aGoalIsBankedWhenItHasCriteriaAndEveryOneIsMet() {
        assertThat(CriteriaLedger.allBanked(3, CriteriaLedger.allMet(3))).isTrue();
        assertThat(CriteriaLedger.allBanked(3, Map.of(1, true, 2, true))).isFalse();
        assertThat(CriteriaLedger.allBanked(3, Map.of(1, true, 2, false, 3, true))).isFalse();
        assertThat(CriteriaLedger.allBanked(0, Map.of())).isFalse();
    }

    @Test
    void metAndRefusedCriteriaAreBankedAtTheirPositions() {
        assertThat(CriteriaLedger.withMet(CRITERIA, List.of("shows the balance", "not stored"), Map.of(1, false)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(1, false, 3, true));
        assertThat(CriteriaLedger.withRefused(CRITERIA, List.of("records a credit"), CriteriaLedger.allMet(3)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 2, false, 3, true));
    }

    @Test
    void aRefutationDropsTheReadsItNamesAndAllOfThemWhenItCannotBePlaced() {
        var bank = CriteriaLedger.allMet(3);
        assertThat(CriteriaLedger.afterRefutation(CRITERIA, List.of("records a credit"), bank))
                .hasValueSatisfying(kept -> assertThat(kept).containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 3, true)));
        assertThat(CriteriaLedger.afterRefutation(CRITERIA, List.of(), bank)).isEmpty();
        assertThat(CriteriaLedger.afterRefutation(CRITERIA, List.of("a criterion it no longer has"), bank)).isEmpty();
        assertThat(CriteriaLedger.afterRefutation(List.of(), List.of("records a credit"), bank)).isEmpty();
        // A missing criterion keeps its position, so the ones after it are still found where they are banked.
        assertThat(CriteriaLedger.afterRefutation(Arrays.asList(null, "records a credit"), List.of("records a credit"),
                Map.of(1, true, 2, true))).hasValue(Map.of(1, true));
    }

    /** T4-MD step 5: the ledger owns the stored form -- string keys for JSON, numbered from 1, read back as numbers. */
    @org.junit.jupiter.api.Test
    void resultsAndFailStreaksRoundTripThroughTheStoredForm() {
        var goal = new com.walpro.autobuilder.run.goal.GoalEntity("g", "goal", "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        goal.setAcceptanceCriteria(java.util.List.of("one", "two"));

        CriteriaLedger.record(goal, java.util.Map.of(1, true, 2, false));
        CriteriaLedger.recordFailStreaks(goal, java.util.Map.of(2, 3));

        org.assertj.core.api.Assertions.assertThat(goal.getMetadata().get(CriteriaLedger.RESULTS))
                .isEqualTo(java.util.Map.of("1", true, "2", false));
        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.results(goal)).isEqualTo(java.util.Map.of(1, true, 2, false));
        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.failStreaks(goal)).isEqualTo(java.util.Map.of(2, 3));
        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.allBanked(goal)).isFalse();
        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.unmetForRetryBudget(goal)).isEqualTo(1);

        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.forget(goal)).isTrue();
        org.assertj.core.api.Assertions.assertThat(CriteriaLedger.results(goal)).isEmpty();
    }
}
