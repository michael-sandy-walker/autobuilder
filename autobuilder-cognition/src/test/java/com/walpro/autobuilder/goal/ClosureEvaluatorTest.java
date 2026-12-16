package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.build.BrokenTestQuarantine;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.build.BlockerTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T4-MD step 3: the closure checks judge without a planner and return what they decided. */
class ClosureEvaluatorTest {

    private static final String NO_TESTS_ASKED = "A ledger that records entries.";
    private static final String TESTS_ASKED = "A ledger that records entries. It has automated tests.";

    private final PackageGate packageGate = mock(PackageGate.class);
    private final TestRunGate testRunGate = mock(TestRunGate.class);
    private final BrokenTestQuarantine quarantine = mock(BrokenTestQuarantine.class);
    private final BootGate bootGate = mock(BootGate.class);
    private final com.walpro.autobuilder.structure.EndpointSurfaceQuery endpoints =
            mock(com.walpro.autobuilder.structure.EndpointSurfaceQuery.class);
    private final ClosureEvaluator evaluator = new ClosureEvaluator(
            new ClosureEvaluator.Checks(endpoints, packageGate, bootGate, testRunGate, quarantine));
    private java.util.Map<String, String> output = java.util.Map.of("src/main/java/Ledger.java", "class Ledger {}");

    private final com.walpro.autobuilder.goal.purpose.PurposeService requirements =
            mock(com.walpro.autobuilder.goal.purpose.PurposeService.class);

    private ClosureEvaluator.Attempt on(String specification) {
        return new ClosureEvaluator.Attempt("root", specification, "cycle-7", () -> List.of("GET /entries returns 200"),
                () -> output, () -> requirements, () -> java.nio.file.Path.of("output"));
    }

    private final com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
            mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
    private final ObjectiveMetClosure objective = mock(ObjectiveMetClosure.class);

    private ClosureEvaluator withCriteria() {
        return new ClosureEvaluator(new ClosureEvaluator.Checks(endpoints, packageGate, bootGate, testRunGate, quarantine,
                new ClosureEvaluator.Criteria(verifier, null, null, null, null, null, objective)));
    }

    @Test
    void aProjectThatPackagesIsNotRefused() {
        when(packageGate.verifyPackageable("cycle-7")).thenReturn(Optional.empty());

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();
        verify(quarantine).reset("root");
    }

    @Test
    void aPackagingFailureIsRefusedWithARepairTheCheckReDecides() {
        when(packageGate.verifyPackageable("cycle-7")).thenReturn(Optional.of("src/main/java/Ledger.java: ';' expected"));

        var refusal = evaluator.packaging(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-AN-8");
        assertThat(refusal.repair().description()).startsWith("[BUILD_FIX] Make the application packageable")
                .contains("';' expected");
        assertThat(refusal.repair().criteria())
                .containsExactly("The project packages into a startable application artifact without build errors");
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_PACKAGE);
        assertThat(refusal.repair().gateObservation()).isTrue();
    }

    @Test
    void aMissingTestDependencyIsRepairedAndThenNothingIsRefused() {
        when(packageGate.verifyPackageable("cycle-7"))
                .thenReturn(Optional.of("src/test/java/LedgerTest.java: package org.junit does not exist"), Optional.empty());
        when(packageGate.repairTestDependency("cycle-7")).thenReturn(true);

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();
    }

    @Test
    void unrequestedTestsThatDoNotCompileAreQuarantinedOnlyWhenTheSpecificationAsksForNone() {
        when(packageGate.verifyPackageable("cycle-7"))
                .thenReturn(Optional.of("src/test/java/LedgerTest.java: cannot find symbol"), Optional.empty());
        when(quarantine.recordBlockedVisit(anyString(), anyString(), anyString()))
                .thenReturn(List.of("src/test/java/LedgerTest.java"));

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();

        when(packageGate.verifyPackageable("cycle-7"))
                .thenReturn(Optional.of("src/test/java/LedgerTest.java: cannot find symbol"));
        assertThat(evaluator.packaging(on(TESTS_ASKED))).isPresent();
        verify(quarantine, org.mockito.Mockito.times(1)).recordBlockedVisit(anyString(), anyString(), anyString());
    }

    @Test
    void failingTestsAreRefusedAndOnlyAGoalThatAskedForNoneMayRemoveThem() {
        when(testRunGate.runOnTree("cycle-7", false)).thenReturn(Optional.of("Tests run: 4, Failures: 2"));
        when(testRunGate.runOnTree("cycle-7", true)).thenReturn(Optional.of("Tests run: 4, Failures: 2"));

        var unasked = evaluator.tests(on(NO_TESTS_ASKED)).orElseThrow();
        var asked = evaluator.tests(on(TESTS_ASKED)).orElseThrow();

        assertThat(unasked.gate()).isEqualTo("T4-AN-2");
        assertThat(unasked.repair().description()).startsWith(GoalPlannerService.TEST_SUITE_WORK_ITEM)
                .contains("removing test sources that cannot be made to pass is also an acceptable resolution");
        assertThat(asked.repair().description()).doesNotContain("removing test sources");
        assertThat(asked.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_TEST);
        assertThat(asked.repair().criteria()).containsExactly("The project's own automated test suite passes");
    }

    @Test
    void aCheckThatIsNotWiredAbstains() {
        var bare = new ClosureEvaluator(new ClosureEvaluator.Checks(null, null, null, null, null));

        assertThat(bare.packaging(on(NO_TESTS_ASKED))).isEmpty();
        assertThat(bare.tests(on(NO_TESTS_ASKED))).isEmpty();
        assertThat(bare.boot(on(NO_TESTS_ASKED))).isEmpty();
        assertThat(bare.runnablePackaging(on(NO_TESTS_ASKED))).isEmpty();
        assertThat(bare.startupWiring(on(NO_TESTS_ASKED))).isEmpty();
        assertThat(bare.coverage(on(NO_TESTS_ASKED))).isEmpty();
        verify(packageGate, never()).verifyPackageable(anyString());
    }

    @Test
    void anArtifactThatDoesNotServeIsRefusedWithAClaimOnlyACleanLaunchRetires() {
        when(bootGate.verifyBootsAndServes("cycle-7", NO_TESTS_ASKED, List.of("GET /entries returns 200"), true))
                .thenReturn(Optional.of("GET /entries answered 500"));

        var refusal = evaluator.boot(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-BV");
        assertThat(refusal.repair().description()).contains("behave as the specification states").contains("500");
        assertThat(refusal.repair().criteria()).isEmpty();
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_BOOT);
        assertThat(refusal.repair().claim()).isEqualTo(BlockerTypes.CLAIM_SERVES);
    }

    @Test
    void anArtifactWithoutAnEntryPointIsRepairedAndRefusedWithoutAWorkItem() {
        when(bootGate.verifyBootsAndServes(anyString(), anyString(), org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(Optional.of("no main manifest attribute"));
        when(packageGate.declareEntryPointIfArchiveCannotRun("cycle-7")).thenReturn(true);

        var refusal = evaluator.boot(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-DO");
        assertThat(refusal.repair()).isNull();
    }

    @Test
    void theEntryPointRepairAfterTheBootCheckDefersWithoutARefusal() {
        when(packageGate.declareEntryPointIfArchiveCannotRun("cycle-7")).thenReturn(true, false);

        assertThat(evaluator.runnablePackaging(on(NO_TESTS_ASKED))).isPresent();
        assertThat(evaluator.runnablePackaging(on(NO_TESTS_ASKED))).isEmpty();
    }

    @Test
    void anUnresolvedInjectionIsRefusedAsAPackagingItem() {
        when(packageGate.predictedStartupWiringFailure()).thenReturn(Optional.of("LedgerService needs a LedgerRepository"));

        var refusal = evaluator.startupWiring(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-BW");
        assertThat(refusal.repair().description()).isEqualTo("[BUILD_FIX] Make the application startable — LedgerService needs a LedgerRepository");
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_PACKAGE);
    }

    @Test
    void aMissingEntryPointAndAMissingEndpointAreRaisedTogetherTheEntryPointFirst() {
        when(endpoints.specRequiresRunnableArtifact(NO_TESTS_ASKED)).thenReturn(true);
        when(endpoints.missingEndpointWorkItems(NO_TESTS_ASKED, output)).thenReturn(List.of("GET /entries is missing"));
        var entries = mock(com.walpro.autobuilder.structure.Endpoint.class);
        when(entries.toString()).thenReturn("GET /entries");
        when(endpoints.endpointFromWorkItem("GET /entries is missing")).thenReturn(Optional.of(entries));

        var gaps = evaluator.coverage(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(gaps.entryPointMissing()).isTrue();
        assertThat(gaps.workItems()).containsExactly(
                com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM, "GET /entries is missing");
        assertThat(gaps.criteriaFor().apply(com.walpro.autobuilder.build.EntryPointScan.MISSING_ENTRY_POINT_WORK_ITEM))
                .containsExactly(com.walpro.autobuilder.build.EntryPointScan.ENTRY_POINT_CRITERION);
        assertThat(gaps.criteriaFor().apply("GET /entries is missing"))
                .containsExactly("A request mapping for GET /entries exists in the application sources");
    }

    @Test
    void coverageAbstainsOnAnOutputItCannotSee() {
        output = java.util.Map.of();
        when(endpoints.specRequiresRunnableArtifact(anyString())).thenReturn(true);
        when(endpoints.missingEndpointWorkItems(NO_TESTS_ASKED, output)).thenReturn(List.of());

        assertThat(evaluator.coverage(on(NO_TESTS_ASKED))).isEmpty();
    }

    private static final java.util.Set<String> BANKED = new java.util.LinkedHashSet<>(List.of("an entry is stored"));

    @Test
    void anUnconfirmedCriterionIsRefusedWithACriteriaItemOnTheSpecificationsWords() {
        when(verifier.verifyCompletion(NO_TESTS_ASKED, List.of("an entry is stored"), output)).thenReturn(
                com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification
                        .blocked("an entry is not stored", List.of("an entry is stored")));

        var refusal = (ClosureVerdict.Refusal) withCriteria().criteria(on(NO_TESTS_ASKED), BANKED).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-BP-3");
        assertThat(refusal.refutedCriteria()).containsExactly("an entry is stored");
        assertThat(refusal.repair().criteria()).containsExactly("an entry is stored");
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_CRITERIA);
        assertThat(refusal.repair().gateObservation()).isFalse();
        assertThat(refusal.recording()).isEqualTo(ClosureVerdict.Recording.RECORDED);
    }

    @Test
    void aVerificationWithoutAVerdictDefers() {
        when(verifier.verifyCompletion(anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.abstained());

        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Deferral.class);
    }

    @Test
    void criteriaOutsideTheTreeCompleteOnlyOnTheObjectiveMetByTheProjectsOwnTests() {
        when(verifier.verifyCompletion(anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification
                        .allClear(List.of("the other repository's measurements are reported")));

        when(objective.objectiveMet()).thenReturn(false);
        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Deferral.class);

        when(objective.objectiveMet()).thenReturn(true);
        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Completion.class);
    }

    @Test
    void allConfirmedLeavesTheDecisionToTheLedgerAndNoVerifierDecidesNothing() {
        when(verifier.verifyCompletion(anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());

        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).isEmpty();
        assertThat(evaluator.criteria(on(NO_TESTS_ASKED), BANKED)).isEmpty();
    }
}
