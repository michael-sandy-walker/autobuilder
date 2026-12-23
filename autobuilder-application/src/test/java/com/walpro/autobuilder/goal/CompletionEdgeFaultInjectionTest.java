package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.testsupport.Progression;

import com.walpro.autobuilder.testsupport.PlannerJournals;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.testsupport.HollowVsRealFixtures;
import com.walpro.autobuilder.testsupport.OutputFixtureBuilder;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
/**
 * T5-AF layer 1 (gate plumbing — deterministic, CI-safe): drives the REAL completion edge
 * ({@code GoalFixture.autoCompleteRootIfSatisfied}) over a known {@code output/} artifact
 * staged by {@link OutputFixtureBuilder}, with a <em>canned</em> verifier result standing in for
 * the (nondeterministic) LLM. Asserts the T4-BP-3 mechanism on demand instead of waiting for a bad
 * run: a hollow artifact + a ✗ result must block COMPLETED and inject the unconfirmed criteria as
 * a work item; a real artifact + a ✓ result must complete. The verifier's <em>precision</em> on
 * real artifacts is the separate, opt-in layer-2 eval
 * ({@code CompletionVerifierPrecisionEvalTest}); here we prove only the wiring around it.
 */
@ExtendWith(MockitoExtension.class)
class CompletionEdgeFaultInjectionTest {

    @Mock private FileService fileService;
    @Mock private GoalGraphService goalGraphService;
    @Mock private GoalPlannerConfigProperties goalPlannerConfig;

    private GoalFixture serviceWith(CriteriaVerificationService verifier, Map<String, String> output,
                                           GoalStatus subgoalStatus, List<String> criteria) throws IOException {
        // lenient: the T4-DK case never completes the root, so the GoalStack write never happens —
        // strict stubbing would report that absence as an unused stub rather than the point.
        lenient().doNothing().when(fileService).writeFile(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).setState(anyString(), any());
        lenient().doNothing().when(goalGraphService).setParent(anyString(), anyString());
        lenient().doNothing().when(goalGraphService).save(any(GoalEntity.class));

        GoalFixture service = PlannerJournals.planner(fileService, goalGraphService, goalPlannerConfig);
        service.setCriteriaVerificationService(verifier);
        PlannerJournals.confirmsOnTheSecondLook(verifier);
        // The completion edge reads the artifact from the live cycle context — feed the fixture map
        // through exactly the path production uses (currentCycleContext.previousOutput()).
        service.setCurrentCycleContext(CycleContextData.builder()
                .cycleName("fault-injection")
                .outputPath("output")
                .previousOutput(output)
                .build());

        GoalEntity root = new GoalEntity("G", "root", "system", GoalType.GOAL, null);
        root.setStatus(GoalStatus.ACTIVE);
        GoalEntity done = new GoalEntity("D", "Implement checkout", "planner", GoalType.SUBGOAL, "G");
        done.setStatus(subgoalStatus);
        com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(done, "acceptanceCriteria", criteria);

        Map<String, GoalEntity> goalMap = new LinkedHashMap<>();
        goalMap.put(root.getId(), root);
        goalMap.put(done.getId(), done);
        com.walpro.autobuilder.testsupport.PlannerTree.goals(service, goalMap);
        com.walpro.autobuilder.testsupport.PlannerTree.root(service, "G");
        return service;
    }

    @Test
    void hollowArtifact_unconfirmedResult_blocksCompletion_andInjectsCriteria() throws IOException {
        HollowVsRealFixtures.LabeledCase c = HollowVsRealFixtures.computedPricing();
        Map<String, String> hollow = OutputFixtureBuilder.builder().files(c.hollow()).asMap();

        CriteriaVerificationService verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.blocked(
                        "1 acceptance criterion(s) not confirmed in the current code: " + c.criterion(),
                        List.of(c.criterion())));

        GoalFixture service = serviceWith(verifier, hollow, GoalStatus.SUBSUMED, List.of(c.criterion()));
        Progression.of(service).autoCompleteRootIfSatisfied();

        // Mechanism: completion refused, the unconfirmed criterion injected as a work item.
        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .anyMatch(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("not confirmed in the current code"));

        // The work item's done-when is the REAL unmet criterion, declared at injection. Left
        // criteria-less, promotion declares the log-text description as the criterion and the
        // next verification blocks on the blob itself (run 4, 2026-07-03: verification #4
        // blocked on verification #1's own work item).
        GoalEntity workItem = service.allGoalEntities().stream()
                .filter(g -> g.getStatus() == GoalStatus.ACTIVE
                        && g.getDescription() != null
                        && g.getDescription().contains("not confirmed in the current code"))
                .findFirst().orElseThrow();
        assertThat(com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(workItem).get("acceptanceCriteria"))
                .isEqualTo(List.of(c.criterion()));

        // Plumbing: the verifier was driven with the staged artifact (not null), via previousOutput.
        ArgumentCaptor<Map<String, String>> outputArg = ArgumentCaptor.forClass(Map.class);
        verify(verifier).verifyCompletion(org.mockito.ArgumentMatchers.any(), eq("root"), any(), outputArg.capture());
        assertThat(outputArg.getValue()).isEqualTo(hollow);
    }

    /**
     * T4-DK: the gate detected a real failure AND could not inject its repair, because the work
     * item deduplicates against one already GIVEN_UP. Before this ticket all seven closure gates
     * concluded "proceeding with completion" here — and on run 2026-08-28_05-27-49 that produced
     * the fourth false completion: the criteria re-verification found unconfirmed criteria at the
     * final closure attempt, tried to block, hit the bypass, and the root completed over an
     * artifact whose renderer was a placeholder comment and whose HUD did not exist.
     *
     * <p>Exhausting the repair budget means the requirement is unmet and unfixable, not met.
     */
    @Test
    void unconfirmedCriteria_whoseRepairCannotBeInjected_mustNotCompleteTheRoot() throws IOException {
        HollowVsRealFixtures.LabeledCase c = HollowVsRealFixtures.computedPricing();
        Map<String, String> hollow = OutputFixtureBuilder.builder().files(c.hollow()).asMap();

        CriteriaVerificationService verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.blocked(
                        "1 acceptance criterion(s) not confirmed in the current code: " + c.criterion(),
                        List.of(c.criterion())));

        GoalFixture service = serviceWith(verifier, hollow, GoalStatus.SUBSUMED, List.of(c.criterion()));

        // The real drop path: every candidate repair paraphrases something already given up, so
        // T1-DE filters it and the injection comes back empty.
        GoalSimilarityService similarity = mock(GoalSimilarityService.class);
        when(similarity.countGivenUpMatches(anyString()))
                .thenReturn((long) GoalSimilarityService.GIVEN_UP_RETRY_LIMIT);
        service.setGoalSimilarityService(similarity);

        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus())
                .as("a requirement that is unmet AND unrepairable must not be reported as fulfilled")
                .isEqualTo(GoalStatus.ACTIVE);
        assertThat(service.getAllGoals())
                .as("and nothing may be marked COMPLETED on the way out")
                .noneMatch(g -> g.getStatus() == GoalStatus.COMPLETED);
    }

    @Test
    void realArtifact_confirmedResult_allowsCompletion() throws IOException {
        HollowVsRealFixtures.LabeledCase c = HollowVsRealFixtures.computedPricing();
        Map<String, String> real = OutputFixtureBuilder.builder().files(c.real()).asMap();

        CriteriaVerificationService verifier = mock(CriteriaVerificationService.class);
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());

        GoalFixture service = serviceWith(verifier, real, GoalStatus.SUBSUMED, List.of(c.criterion()));
        Progression.of(service).autoCompleteRootIfSatisfied();

        assertThat(service.getGoalById("G").getStatus()).isEqualTo(GoalStatus.COMPLETED);
        verify(verifier).verifyCompletion(org.mockito.ArgumentMatchers.any(), eq("root"), any(), eq(real));
    }
}
