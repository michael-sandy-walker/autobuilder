package com.walpro.autobuilder.goal;


import com.walpro.autobuilder.testsupport.BootLooks;
import com.walpro.autobuilder.build.BootGate;
import com.walpro.autobuilder.build.BrokenTestQuarantine;
import com.walpro.autobuilder.build.PackageGate;
import com.walpro.autobuilder.build.TestRunGate;
import com.walpro.autobuilder.run.build.BlockerTypes;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.any;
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
                () -> output, () -> requirements, () -> java.nio.file.Path.of("output"), () -> unusedInputs,
                description -> twin);
    }

    private List<IntentCheck.Missing> unusedInputs = List.of();
    private com.walpro.autobuilder.run.goal.GoalView twin;

    private final com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService verifier =
            mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
    private final ObjectiveMetClosure objective = mock(ObjectiveMetClosure.class);

    private ClosureEvaluator withCriteria() {
        return new ClosureEvaluator(new ClosureEvaluator.Checks(endpoints, packageGate, bootGate, testRunGate, quarantine,
                new ClosureEvaluator.Criteria(verifier, null, null, null, null, null, objective)));
    }

    @Test
    void aProjectThatPackagesIsNotRefused() {
        when(packageGate.observePackageable(any())).thenReturn(obs(Optional.empty()));

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();
        verify(quarantine).reset("root");
    }

    @Test
    void aPackagingFailureIsRefusedWithARepairTheCheckReDecides() {
        when(packageGate.observePackageable(any())).thenReturn(obs(Optional.of("src/main/java/Ledger.java: ';' expected")));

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
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(Optional.of("src/test/java/LedgerTest.java: package org.junit does not exist")), obs(Optional.empty()));
        when(packageGate.repairTestDependency("cycle-7")).thenReturn(true);

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();
    }

    @Test
    void unrequestedTestsThatDoNotCompileAreQuarantinedOnlyWhenTheSpecificationAsksForNone() {
        when(packageGate.observePackageable(any()))
                .thenReturn(obs(Optional.of("src/test/java/LedgerTest.java: cannot find symbol")), obs(Optional.empty()));
        when(quarantine.recordBlockedVisit(anyString(), anyString(), anyString()))
                .thenReturn(List.of("src/test/java/LedgerTest.java"));

        assertThat(evaluator.packaging(on(NO_TESTS_ASKED))).isEmpty();

        when(packageGate.observePackageable(any()))
                .thenReturn(obs(Optional.of("src/test/java/LedgerTest.java: cannot find symbol")));
        assertThat(evaluator.packaging(on(TESTS_ASKED))).isPresent();
        verify(quarantine, org.mockito.Mockito.times(1)).recordBlockedVisit(anyString(), anyString(), anyString());
    }

    @Test
    void failingTestsAreRefusedAndOnlyAGoalThatAskedForNoneMayRemoveThem() {
        when(testRunGate.runForClosure(any(), eq(false))).thenReturn(Optional.of("Tests run: 4, Failures: 2"));
        when(testRunGate.runForClosure(any(), eq(true))).thenReturn(Optional.of("Tests run: 4, Failures: 2"));

        var unasked = evaluator.tests(on(NO_TESTS_ASKED)).orElseThrow();
        var asked = evaluator.tests(on(TESTS_ASKED)).orElseThrow();

        assertThat(unasked.gate()).isEqualTo("T4-AN-2");
        assertThat(unasked.repair().description()).startsWith(WorkItemIntake.TEST_SUITE_WORK_ITEM)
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
        verify(packageGate, never()).observePackageable(any());
    }

    @Test
    void anArtifactThatDoesNotServeIsRefusedWithAClaimOnlyACleanLaunchRetires() {
        when(bootGate.observeForClosure(any(), eq(NO_TESTS_ASKED), eq(List.of("GET /entries returns 200")), eq(true)))
                .thenReturn(BootLooks.refuted("GET /entries answered 500"));

        var refusal = evaluator.boot(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-BV");
        assertThat(refusal.repair().description()).contains("behave as the specification states").contains("500");
        assertThat(refusal.repair().criteria()).isEmpty();
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_BOOT);
        assertThat(refusal.repair().claim()).isEqualTo(BlockerTypes.CLAIM_SERVES);
    }

    /** T4-ME step 3 (the user, 2026-12-23): a check someone took away is not one that could not be made. */
    @Test
    void aVerifierWithdrawnInTheJournalHoldsTheRootOpen_andRaisesNoWork() {
        when(packageGate.withheld()).thenReturn(Optional.of("verification is REVOKED in the project journal"));

        var refusal = evaluator.packaging(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.failure()).contains("REVOKED");
        assertThat(refusal.repair()).as("no work in the run brings the check back").isNull();
        assertThat(refusal.recording()).isEqualTo(ClosureVerdict.Recording.RECORDED);
        verify(packageGate, never()).observePackageable(any());

        when(testRunGate.withheld()).thenReturn(Optional.of("verification is REVOKED in the project journal"));
        assertThat(evaluator.tests(on(NO_TESTS_ASKED)).orElseThrow().recording())
                .isEqualTo(ClosureVerdict.Recording.RECORDED);
        verify(testRunGate, never()).runForClosure(any(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void anArtifactWithoutAnEntryPointIsRepairedAndRefusedWithoutAWorkItem() {
        when(bootGate.observeForClosure(any(), anyString(), org.mockito.ArgumentMatchers.anyList(),
                org.mockito.ArgumentMatchers.anyBoolean())).thenReturn(BootLooks.refuted("no main manifest attribute"));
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
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.eq(NO_TESTS_ASKED), org.mockito.ArgumentMatchers.eq(List.of("an entry is stored")), org.mockito.ArgumentMatchers.eq(output))).thenReturn(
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
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.abstained());

        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Deferral.class);
    }

    @Test
    void criteriaOutsideTheTreeCompleteOnlyOnTheObjectiveMetByTheProjectsOwnTests() {
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification
                        .allClear(List.of("the other repository's measurements are reported")));

        when(objective.objectiveMet()).thenReturn(false);
        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Deferral.class);

        when(objective.objectiveMet()).thenReturn(true);
        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).get().isInstanceOf(ClosureVerdict.Completion.class);
    }

    @Test
    void allConfirmedLeavesTheDecisionToTheLedgerAndNoVerifierDecidesNothing() {
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), anyString(), org.mockito.ArgumentMatchers.anyList(), org.mockito.ArgumentMatchers.anyMap()))
                .thenReturn(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.CompletionVerification.allClear());

        assertThat(withCriteria().criteria(on(NO_TESTS_ASKED), BANKED)).isEmpty();
        assertThat(evaluator.criteria(on(NO_TESTS_ASKED), BANKED)).isEmpty();
    }

    private static com.walpro.autobuilder.run.goal.GoalEntity subgoal(String id, com.walpro.autobuilder.run.goal.GoalStatus status,
                                                                      List<String> criteria) {
        var g = new com.walpro.autobuilder.run.goal.GoalEntity(id, "work " + id, "planner",
                com.walpro.autobuilder.run.goal.GoalType.SUBGOAL, "root");
        g.setStatus(status);
        g.setAcceptanceCriteria(criteria);
        return g;
    }

    /** Banks everything as met unless listed unmet; nothing authored, nothing absorbed, every goal counts. */
    private static ClosureEvaluator.SubgoalReadings readings(java.util.Map<String, java.util.Map<Integer, Boolean>> banks) {
        return new ClosureEvaluator.SubgoalReadings(g -> banks.getOrDefault(g.getId(), java.util.Map.of(1, true, 2, true)),
                (g, i) -> false, g -> false, g -> true);
    }

    @Test
    void aClearLedgerBringsThePassingCriteriaToTheVerification() {
        var done = subgoal("a", com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED, List.of("an entry is stored"));
        var retired = subgoal("b", com.walpro.autobuilder.run.goal.GoalStatus.SUBSUMED, List.of());

        var ledger = evaluator.ledger(List.of(done, retired), readings(java.util.Map.of()));

        assertThat(ledger.blockers()).isEmpty();
        assertThat(ledger.passing()).isEqualTo(2);
        assertThat(ledger.subsumed()).isEqualTo(1);
        assertThat(ledger.passingCriteria()).containsExactly("an entry is stored");
    }

    @Test
    void aCompletedBlockerThatContradictsItsBankIsReopenedOnceThenTheRootIsGivenUp() {
        var contradicted = subgoal("a", com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED, List.of("an entry is stored"));
        var banks = java.util.Map.of("a", java.util.Map.of(1, false));
        var ledger = evaluator.ledger(List.of(contradicted), readings(banks));
        assertThat(ledger.blockers()).singleElement().asString().contains("unmet criteria [1]");

        var first = evaluator.recovery(List.of(contradicted), ledger, readings(banks), () -> null);
        assertThat(first).isInstanceOf(ClosureVerdict.Reopen.class);
        assertThat(((ClosureVerdict.Reopen) first).reopenings()).extracting(ClosureVerdict.Reopening::goalId).containsExactly("a");

        contradicted.getMetadata().put(GoalWorkingState.CLOSURE_EDGE_REOPENS, 1);
        var second = evaluator.recovery(List.of(contradicted), ledger, readings(banks), () -> null);
        assertThat(second).isInstanceOf(ClosureVerdict.GiveUp.class);
        assertThat(((ClosureVerdict.GiveUp) second).reason()).isEqualTo("1 subgoal(s) blocking closure");
    }

    @Test
    void aGivenUpBlockerTheSuiteHasMovedPastIsReopened() {
        var givenUp = subgoal("a", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, List.of("an entry is stored"));
        givenUp.getMetadata().put(GoalWorkingState.SUITE_AT_GIVE_UP_COMPILES, true);
        givenUp.getMetadata().put(GoalWorkingState.SUITE_AT_GIVE_UP_FAILING, 6);
        var ledger = evaluator.ledger(List.of(givenUp), readings(java.util.Map.of()));

        var verdict = evaluator.recovery(List.of(givenUp), ledger, readings(java.util.Map.of()),
                () -> new com.walpro.autobuilder.run.build.TreeTestMeasure(true, 4));

        assertThat(verdict).isInstanceOf(ClosureVerdict.Reopen.class);
        assertThat(((ClosureVerdict.Reopen) verdict).suiteMoved()).isTrue();
    }

    @Test
    void anAbsorbedFailureIsNoBlocker() {
        var extra = subgoal("a", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, List.of());
        var absorbing = new ClosureEvaluator.SubgoalReadings(g -> java.util.Map.of(), (g, i) -> false, g -> true, g -> true);

        assertThat(evaluator.ledger(List.of(extra), absorbing).blockers()).isEmpty();
    }

    @Test
    void anInputsIntentLeftUnusedIsRefusedWithAnIntentCheckItemAndIsUnanswerableIfNoneCanBeRaised() {
        unusedInputs = List.of(new IntentCheck.Missing("lib/Knot.java", "Knot is not used", "The project's code calls Knot"));

        var refusal = evaluator.intentCheck(on(NO_TESTS_ASKED)).orElseThrow();

        assertThat(refusal.gate()).isEqualTo("T4-EC");
        assertThat(refusal.recording()).isEqualTo(ClosureVerdict.Recording.UNANSWERABLE_UNLESS_RAISED);
        assertThat(refusal.repair().intentCheck()).isTrue();
        assertThat(refusal.repair().originatingGate()).isEqualTo(BlockerTypes.GATE_CRITERIA);
        assertThat(refusal.repair().criteria()).containsExactly("The project's code calls Knot");
        unusedInputs = List.of();
        assertThat(evaluator.intentCheck(on(NO_TESTS_ASKED))).isEmpty();
    }

    @Test
    void aRequirementNoKeptTestAnswersIsWorkUntilThatWorkHasEnded() {
        var derived = mock(DerivedTests.class);
        when(testRunGate.isLive()).thenReturn(true);
        when(requirements.answeredByGate(com.walpro.autobuilder.run.goal.SeedRequirements.GATE_DERIVED))
                .thenReturn(List.of("a ledger entry has a date"));
        when(derived.acceptedRequirements()).thenReturn(java.util.Set.of());
        var withDerived = new ClosureEvaluator(new ClosureEvaluator.Checks(endpoints, packageGate, bootGate, testRunGate,
                quarantine, new ClosureEvaluator.Criteria(null, null, null, null, null, derived, null)));

        var work = withDerived.derivedRequirements(on(NO_TESTS_ASKED)).orElseThrow();
        assertThat(work.repair().description()).startsWith(ClosureEvaluator.DERIVED_WORK_ITEM);
        assertThat(work.recording()).isEqualTo(ClosureVerdict.Recording.UNANSWERABLE_UNLESS_RAISED);
        verify(derived, org.mockito.Mockito.times(1)).acceptOnProjectCode();

        twin = subgoal("t", com.walpro.autobuilder.run.goal.GoalStatus.GIVEN_UP, List.of());
        var halt = withDerived.derivedRequirements(on(NO_TESTS_ASKED)).orElseThrow();
        assertThat(halt.repair()).isNull();
        assertThat(halt.recording()).isEqualTo(ClosureVerdict.Recording.UNANSWERABLE);
    }

    /** T1-IE: the closure check reads the gate's observation; a blocker is a failed packaging. */
    private static com.walpro.autobuilder.build.PackageGate.PackageObservation obs(java.util.Optional<String> blocker) {
        return new com.walpro.autobuilder.build.PackageGate.PackageObservation(blocker.isPresent()
                ? com.walpro.autobuilder.run.build.BuildResult.COMPILE_ERROR
                : com.walpro.autobuilder.run.build.BuildResult.COMPILE_OK, blocker, false);
    }
}
