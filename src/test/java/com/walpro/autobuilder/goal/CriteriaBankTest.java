package com.walpro.autobuilder.goal;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CriteriaBankTest {

    private static final List<String> CRITERIA = List.of("records a debit", "records a credit", "shows the balance");

    @Test
    void aGoalIsBankedWhenItHasCriteriaAndEveryOneIsMet() {
        assertThat(CriteriaBank.allBanked(3, CriteriaBank.allMet(3))).isTrue();
        assertThat(CriteriaBank.allBanked(3, Map.of(1, true, 2, true))).isFalse();
        assertThat(CriteriaBank.allBanked(3, Map.of(1, true, 2, false, 3, true))).isFalse();
        assertThat(CriteriaBank.allBanked(0, Map.of())).isFalse();
    }

    @Test
    void metAndRefusedCriteriaAreBankedAtTheirPositions() {
        assertThat(CriteriaBank.withMet(CRITERIA, List.of("shows the balance", "not stored"), Map.of(1, false)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(1, false, 3, true));
        assertThat(CriteriaBank.withRefused(CRITERIA, List.of("records a credit"), CriteriaBank.allMet(3)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 2, false, 3, true));
    }

    @Test
    void aRefutationDropsTheReadsItNamesAndAllOfThemWhenItCannotBePlaced() {
        var bank = CriteriaBank.allMet(3);
        assertThat(CriteriaBank.afterRefutation(CRITERIA, List.of("records a credit"), bank))
                .hasValueSatisfying(kept -> assertThat(kept).containsExactlyInAnyOrderEntriesOf(Map.of(1, true, 3, true)));
        assertThat(CriteriaBank.afterRefutation(CRITERIA, List.of(), bank)).isEmpty();
        assertThat(CriteriaBank.afterRefutation(CRITERIA, List.of("a criterion it no longer has"), bank)).isEmpty();
        assertThat(CriteriaBank.afterRefutation(List.of(), List.of("records a credit"), bank)).isEmpty();
        // A missing criterion keeps its position, so the ones after it are still found where they are banked.
        assertThat(CriteriaBank.afterRefutation(Arrays.asList(null, "records a credit"), List.of("records a credit"),
                Map.of(1, true, 2, true))).hasValue(Map.of(1, true));
    }
}
