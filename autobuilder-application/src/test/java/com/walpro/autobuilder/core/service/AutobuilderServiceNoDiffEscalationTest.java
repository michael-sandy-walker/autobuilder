package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.testsupport.Run;
import com.walpro.autobuilder.testsupport.AutobuilderServiceBuilder;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.goal.GoalFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T2-ES, the case the ticket was filed from: evolution reports the work as already implemented,
 * the promotion gate reports the criterion unmet, and the loop asks again. The run that produced
 * the ticket spent 27 of its 110 cycles that way, emitting the identical pair of statements every
 * time, and nothing counted the repeat — so nothing could decide that asking again had stopped
 * working. These tests are about the counting and the decision, not about the text.
 */
class AutobuilderServiceNoDiffEscalationTest {

    private AutobuilderService service;
    private BlockerSubgoalInjector injector;
    private com.walpro.autobuilder.goal.GoalProgression progression;

    private static final List<String> CRITERIA = List.of(
            "the first stated behaviour is observable",
            "the second stated behaviour is observable");

    @BeforeEach
    void setUp() {
        injector = mock(BlockerSubgoalInjector.class);
        progression = mock(com.walpro.autobuilder.goal.GoalProgression.class);
        when(injector.injectNoDiffDisagreementRedirection(any(), anyInt(), any()))
                .thenReturn(BlockerSubgoalInjector.StructuralDefectEscalation.injected("goal-new"));
        service = AutobuilderServiceBuilder.service().with(BlockerSubgoalInjector.class, injector).build();
    }

    /**
     * The banked map is keyed from ONE, which is what both writers produce: the criteria
     * verification service builds {@code passMap.get(i + 1)} and the operator endpoint range-checks
     * from 1. So {1:true, 2:false} means the FIRST criterion passed and the SECOND failed.
     */
    private static CycleContextData disagreeing(int streak) {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .currentSubGoalId("sub-1")
                .currentSubGoalCriteria(CRITERIA)
                .cumulativeCriteriaStatus(Map.of(1, true, 2, false))
                .noDiffRefusalStreak(streak)
                .build();
    }

    @Test
    @DisplayName("the third identical disagreement escalates, the first two do not")
    void escalatesOnTheThirdRepeatNotBefore() {
        CycleContextData c1 = Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(0), "sub-1", "criteria-unmet");
        assertThat(c1.noDiffRefusalStreak()).isEqualTo(1);
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());

        CycleContextData c2 = Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(c1.noDiffRefusalStreak()), "sub-1", "criteria-unmet");
        assertThat(c2.noDiffRefusalStreak()).isEqualTo(2);
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());

        Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(c2.noDiffRefusalStreak()), "sub-1", "verified-criteria-unmet");

        verify(injector, times(1)).injectNoDiffDisagreementRedirection(
                eq(List.of("the second stated behaviour is observable")), eq(3), any());
    }

    @Test
    @DisplayName("only the failing criteria are handed over, in the planner's words")
    void onlyUnmetCriteriaAreEscalated() {
        Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(2), "sub-1", "criteria-unmet");

        verify(injector).injectNoDiffDisagreementRedirection(
                eq(List.of("the second stated behaviour is observable")), eq(3), eq(List.of()));
    }

    @Test
    @DisplayName("the streak restarts after an escalation, so it does not fire every cycle from then on")
    void theStreakRestartsAfterEscalating() {
        CycleContextData after = Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(2), "sub-1", "criteria-unmet");
        assertThat(after.noDiffRefusalStreak()).isZero();
    }

    @Test
    @DisplayName("the derived peer differences are passed through when the analyzer finds any")
    void derivedStructuralDifferencesAreHandedOver() {
        var analyzer = mock(com.walpro.autobuilder.structure.WiringFactsAnalyzer.class);
        when(analyzer.peerAnnotationAnomalies(any())).thenReturn(List.of("Thing differs from its peers"));
        service = AutobuilderServiceBuilder.service()
                .with(BlockerSubgoalInjector.class, injector)
                .with(com.walpro.autobuilder.structure.WiringFactsAnalyzer.class, analyzer)
                .build();
        CycleContextData ctx = disagreeing(2).withPreviousOutput(Map.of("A.java", "class A {}"));

        Run.cycleOf(service).escalateNoDiffDisagreement(ctx, "sub-1", "criteria-unmet");

        verify(injector).injectNoDiffDisagreementRedirection(
                any(), eq(3), eq(List.of("Thing differs from its peers")));
    }

    @Test
    @DisplayName("with no criteria on record the disagreement is still counted, and the injector decides")
    void withNoCriteriaTheInjectorStillDecides() {
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1").currentSubGoalId("sub-1").noDiffRefusalStreak(2).build();

        Run.cycleOf(service).escalateNoDiffDisagreement(ctx, "sub-1", "criteria-unmet");

        // The service does not second-guess the actuator: it hands over what it has, and the
        // injector refuses an item that would say nothing. One home for that judgement.
        verify(injector).injectNoDiffDisagreementRedirection(eq(List.of()), eq(3), eq(List.of()));
    }

    /**
     * A refusal because the build is broken is a different problem with its own actuator. Sharing
     * this counter would raise an item with no criterion to name, and worse, the escalation attempt
     * resets the streak — so a real disagreement underneath a broken build would never reach three.
     */
    @Test
    @DisplayName("a build-failure refusal is not this disagreement and is not counted")
    void aBuildFailureRefusalIsNotCounted() {
        CycleContextData after = Run.cycleOf(service).escalateNoDiffDisagreement(disagreeing(2), "sub-1", "build-failed");

        assertThat(after.noDiffRefusalStreak())
                .as("the criteria streak must survive a cycle refused for a different reason")
                .isEqualTo(2);
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());
    }


    /**
     * The off-by-one this pins was live in the committed code and would have quoted the wrong
     * requirement back at the model. With a single criterion banked false at key 1, reading from
     * zero finds nothing at all and the escalation names no criterion — so the injector refuses and
     * the whole mechanism goes quiet exactly when it should fire.
     */
    @Test
    @DisplayName("a single failing criterion banked at key 1 is found, not missed")
    void theFirstCriterionFailingIsNotMissed() {
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1").currentSubGoalId("sub-1")
                .currentSubGoalCriteria(List.of("the only stated behaviour is observable"))
                .cumulativeCriteriaStatus(Map.of(1, false))
                .noDiffRefusalStreak(2)
                .build();

        Run.cycleOf(service).escalateNoDiffDisagreement(ctx, "sub-1", "criteria-unmet");

        verify(injector).injectNoDiffDisagreementRedirection(
                eq(List.of("the only stated behaviour is observable")), eq(3), any());
    }


    // ---- the seam: a refusal must actually reach the escalation ----
    //
    // Everything above drives escalateNoDiffDisagreement directly, which tests the decision and
    // not the wiring. The call lives inside the refusal branch of the promotion decision, four
    // hundred lines into the scheduled tick, and the condition it guards has occurred zero times
    // in 967 recorded cycles — so the field cannot cover it either. These drive the branch.

    private AutobuilderService serviceWithPlanner(GoalFixture planner) {
        return withPlanner(planner).build();
    }

    private AutobuilderServiceBuilder withPlanner(GoalFixture planner) {
        return AutobuilderServiceBuilder.service()
                .with(GoalFixture.class, planner)
                .with(com.walpro.autobuilder.goal.GoalProgression.class, progression)
                .with(BlockerSubgoalInjector.class, injector);
    }

    /** A cycle whose evolution said #NoDiff, on a subgoal with a criterion banked false. */
    private static CycleContextData noDiffWithUnmetCriterion(int streak) {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .currentSubGoalId("sub-1")
                .currentSubGoalCriteria(CRITERIA)
                .cumulativeCriteriaStatus(Map.of(1, true, 2, false))
                .noDiffRefusalStreak(streak)
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(
                        com.walpro.autobuilder.run.BasicSignals.EVOLUTION_NOOP,
                        1.0, "evolution", 5));
    }

    @Test
    @DisplayName("a refused #NoDiff promotion reaches the escalation, and a third one raises the item")
    void theRefusalBranchReachesTheEscalation() {
        GoalFixture planner = mock(GoalFixture.class);
        AutobuilderService s = serviceWithPlanner(planner);

        CycleContextData after = Run.cycleOf(s).promoteOnNoDiffOrRefuse(noDiffWithUnmetCriterion(2));

        verify(injector).injectNoDiffDisagreementRedirection(
                eq(List.of("the second stated behaviour is observable")), eq(3), any());
        // The refusal must not promote: that is the contradiction being preserved, not resolved.
        verify(progression, never()).transitionGoal(any(), any(), anyString());
        assertThat(after.noDiffRefusalStreak()).isZero();
    }

    @Test
    @DisplayName("the first refusal counts without escalating, so the branch is not a one-shot")
    void theRefusalBranchCountsBeforeItEscalates() {
        AutobuilderService s = serviceWithPlanner(mock(GoalFixture.class));

        CycleContextData after = Run.cycleOf(s).promoteOnNoDiffOrRefuse(noDiffWithUnmetCriterion(0));

        assertThat(after.noDiffRefusalStreak()).isEqualTo(1);
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());
    }

    /**
     * The other side of the branch: when the criteria agree with the model there is no
     * disagreement, the subgoal is promoted, and nothing is counted. This is the case that
     * actually happens in the field, which is why the refusal side needed a test of its own.
     */
    @Test
    @DisplayName("when the criteria agree, the subgoal is promoted and nothing is counted")
    void anAgreedNoDiffPromotesAndCountsNothing() {
        GoalFixture planner = mock(GoalFixture.class);
        AutobuilderService s = serviceWithPlanner(planner);
        CycleContextData agreed = CycleContextData.builder()
                .cycleName("cycle-1").currentSubGoalId("sub-1")
                .currentSubGoalCriteria(CRITERIA)
                .cumulativeCriteriaStatus(Map.of(1, true, 2, true))
                .noDiffRefusalStreak(2)
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(
                        com.walpro.autobuilder.run.BasicSignals.EVOLUTION_NOOP,
                        1.0, "evolution", 5));

        CycleContextData after = Run.cycleOf(s).promoteOnNoDiffOrRefuse(agreed);

        verify(progression).transitionGoal(eq("sub-1"), eq(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED), anyString());
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());
        assertThat(after.noDiffRefusalStreak()).as("a promotion clears the disagreement").isZero();
    }

    @Test
    @DisplayName("no #NoDiff signal, no decision: the branch is not entered at all")
    void withoutTheSignalNothingHappens() {
        AutobuilderService s = serviceWithPlanner(mock(GoalFixture.class));
        CycleContextData plain = CycleContextData.builder()
                .cycleName("cycle-1").currentSubGoalId("sub-1").noDiffRefusalStreak(2).build();

        CycleContextData after = Run.cycleOf(s).promoteOnNoDiffOrRefuse(plain);

        assertThat(after.noDiffRefusalStreak()).isEqualTo(2);
        verify(injector, never()).injectNoDiffDisagreementRedirection(any(), anyInt(), any());
    }


    // ---- T4-FL: an 'already implemented' nothing could check, on adopted code nothing has changed ----

    /** The cycle of a service whose verification abstains, on an adoption with these changes. */
    private CycleCoordinator abstaining(GoalFixture planner, java.util.Optional<
            com.walpro.autobuilder.structure.AdoptionManifest.Changes> changes) {
        var verifier = mock(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class);
        when(verifier.verifyAndRecord(any(), anyString())).thenReturn(Map.of());
        var manifest = mock(com.walpro.autobuilder.structure.AdoptionManifest.class);
        when(manifest.changes()).thenReturn(changes);
        return Run.cycleOf(withPlanner(planner)
                .with(com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService.class, verifier)
                .with(com.walpro.autobuilder.structure.AdoptionManifest.class, manifest)
                .build());
    }

    private static CycleContextData noDiffNothingBanked(int streak) {
        return CycleContextData.builder()
                .cycleName("cycle-1").currentSubGoalId("sub-1")
                .currentSubGoalCriteria(CRITERIA)
                .noDiffRefusalStreak(streak)
                .build()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(
                        com.walpro.autobuilder.run.BasicSignals.EVOLUTION_NOOP,
                        1.0, "evolution", 5));
    }

    private static final java.util.Optional<com.walpro.autobuilder.structure.AdoptionManifest.Changes> UNCHANGED =
            java.util.Optional.of(new com.walpro.autobuilder.structure.AdoptionManifest.Changes(List.of(), List.of(), List.of()));

    @Test
    @DisplayName("T4-FL: adopted and unchanged, verification abstains -- the promotion is refused and counted")
    void anUncheckableNoDiffOnUnchangedAdoptedCodeIsRefused() {
        GoalFixture planner = mock(GoalFixture.class);
        CycleContextData after = abstaining(planner, UNCHANGED).promoteOnNoDiffOrRefuse(noDiffNothingBanked(0));

        verify(progression, never()).transitionGoal(any(), any(), anyString());
        assertThat(after.noDiffRefusalStreak()).isEqualTo(1);
    }

    @Test
    @DisplayName("T4-FL: the third such refusal escalates, naming every criterion, since none was shown met")
    void theThirdUncheckableRefusalEscalatesWithEveryCriterion() {
        abstaining(mock(GoalFixture.class), UNCHANGED).promoteOnNoDiffOrRefuse(noDiffNothingBanked(2));

        verify(injector).injectNoDiffDisagreementRedirection(eq(CRITERIA), eq(3), any());
    }

    @Test
    @DisplayName("T4-FL: a project the loop writes itself keeps the promotion when verification abstains")
    void aProjectTheLoopWroteKeepsThePromotion() {
        GoalFixture planner = mock(GoalFixture.class);
        abstaining(planner, java.util.Optional.empty()).promoteOnNoDiffOrRefuse(noDiffNothingBanked(0));

        verify(progression).transitionGoal(eq("sub-1"), eq(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED), anyString());
    }

    @Test
    @DisplayName("T4-FL: an adopted tree the loop has changed keeps the promotion when verification abstains")
    void aChangedAdoptedTreeKeepsThePromotion() {
        GoalFixture planner = mock(GoalFixture.class);
        abstaining(planner, java.util.Optional.of(new com.walpro.autobuilder.structure.AdoptionManifest.Changes(
                List.of("src/main/java/a/A.java"), List.of(), List.of()))).promoteOnNoDiffOrRefuse(noDiffNothingBanked(0));

        verify(progression).transitionGoal(eq("sub-1"), eq(com.walpro.autobuilder.run.goal.GoalStatus.COMPLETED), anyString());
    }

    // ---- T1-IE: every refused "already implemented" reaches the stuck layer ----

    @Test
    @DisplayName("T1-IE: a refusal after the cycle is reported to the stuck layer")
    void aRefusalAfterTheCycleIsReported() {
        var stuck = mock(com.walpro.autobuilder.core.stuck.StuckLayer.class);
        AutobuilderService s = withPlanner(mock(GoalFixture.class))
                .with(com.walpro.autobuilder.core.stuck.StuckLayer.class, stuck).build();

        Run.cycleOf(s).promoteOnNoDiffOrRefuse(noDiffWithUnmetCriterion(0));

        verify(stuck).report(eq(com.walpro.autobuilder.run.StuckObservation.Source.REFUSED_ANSWER), anyString(),
                eq(List.of("criteria-unmet")));
    }

    @Test
    @DisplayName("T1-IE: evolution's own refusal during the cycle is reported too")
    void evolutionsOwnRefusalIsReported() {
        var stuck = mock(com.walpro.autobuilder.core.stuck.StuckLayer.class);
        AutobuilderService s = withPlanner(mock(GoalFixture.class))
                .with(com.walpro.autobuilder.core.stuck.StuckLayer.class, stuck).build();
        CycleContextData refused = CycleContextData.builder().cycleName("cycle-1").currentSubGoalId("sub-1")
                .currentSubGoalDescription("[BUILD_FIX] Make the application packageable")
                .answerRefused("a build-fix goal: only a change can complete it").build();

        Run.cycleOf(s).promoteOnNoDiffOrRefuse(refused);

        verify(stuck).report(eq(com.walpro.autobuilder.run.StuckObservation.Source.REFUSED_ANSWER),
                eq("'already implemented' refused on: [BUILD_FIX] Make the application packageable"),
                eq(List.of("a build-fix goal: only a change can complete it")));
    }

    @Test
    @DisplayName("T1-IE: while the build fails, the count is keyed on the failing files, not the item's wording")
    void theSignatureIsTheFailingFilesWhileTheBuildFails() {
        CycleContextData failing = CycleContextData.builder().cycleName("c").currentSubGoalDescription("any wording")
                .buildOutcome(new com.walpro.autobuilder.run.build.BuildOutcome(
                        com.walpro.autobuilder.run.build.BuildResult.COMPILE_ERROR, "x", 1L, "mvn", "c",
                        List.of("src/test/java/x/B.java", "src/test/java/x/A.java")))
                .build();

        assertThat(CycleCoordinator.refusedAnswerSignature(failing))
                .isEqualTo("'already implemented' refused while the build fails in src/test/java/x/A.java, src/test/java/x/B.java");
    }
}
