package com.walpro.autobuilder.roles.evolution;

import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.DerivedFacts;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.agent.evolution.EvolutionScript;
@ExtendWith(MockitoExtension.class)
class CandidateCoordinatorFingerprintTest {

    private final EvolutionScript script = new EvolutionScript();
    @Mock private MutationApplier mutationApplier;
    @Mock private FingerprintService fingerprintService;
    @Mock private EvolutionGraphService evolutionGraphService;
    @Mock private EvaluationGraphFacade evaluationGraphFacade;
    @Mock private GoalFixture goalPlannerService;

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    private ProjectDiffService projectDiffService;

    @Mock private ProjectDiffResult diffResult;

    private CandidateCoordinator newAgent() {
        return new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph,
                mutationApplier,
                fingerprintService,
                projectDiffService,
                evolutionGraphService,
                evaluationGraphFacade,
                com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService),
                new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath()
        );
    }

    private static EvolutionOutcome oneFileOutcome(String raw) {
        return new EvolutionOutcome(
                List.of(new FileMutation("src/Main.java", "class Main {}")),
                List.of(),
                "changed 1 file",
                raw
        );
    }

    private CycleContextData baseContext() {
        return CycleContextData.builder()
                .cycleName("cycle-1")
                .lastAttemptId("cycle-1")
                .previousAcceptedCycleName(null)
                .outputPath("build/out")
                .previousOutput(Map.of())
                .projectDiff(new ProjectDiffResult(null, Map.of(), Set.of()))
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("evolution", 1.0, 0.1, "test"));
    }

    private void stubDiffPipeline() throws Exception {
        when(mutationApplier.resolveOutputPath()).thenReturn(Path.of("build/out"));
        when(mutationApplier.resolveMutationPath(anyString()))
                .thenAnswer(inv -> Path.of("mutations/" + inv.getArgument(0)));
        doNothing().when(mutationApplier).applyRegularMutations(any(CycleContextData.class));
        when(projectDiffService.computeDiff(any(), any(), any())).thenReturn(diffResult);
    }

    @Test
    void execute_repeatByLastFingerprint_setsRepetitionDetectedAndDivergenceRequest() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        EvolutionOutcome outcome = oneFileOutcome("#raw");
        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");

        CycleContextData context = baseContext()
                .withLastEvolutionFingerprint("fp-1"); // repeat via last

        CycleContextData result = agent.carryOut(context);

        assertThat(result.lastEvolutionFingerprint()).isEqualTo("fp-1");
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isTrue();

        verify(fingerprintService, times(1)).computeEvolutionFingerprint(outcome);
    }

    @Test
    void execute_repeatByRecentFingerprints_setsRepetitionDetectedAndDivergenceRequest() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        EvolutionOutcome outcome = oneFileOutcome("#raw");
        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-2");

        CycleContextData context = baseContext()
                .withLastEvolutionFingerprint("fp-1")
                .withRecentEvolutionFingerprints(List.of("fp-2", "fp-x")); // repeat via recent

        CycleContextData result = agent.carryOut(context);

        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isTrue();
        assertThat(result.hasOpenRequest(BasicSignals.DIVERGENCE_REQUEST)).isTrue();
    }

    @Test
    void execute_nonRepeat_setsEvolutionFingerprintChangedSignal() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        EvolutionOutcome outcome = oneFileOutcome("#raw");
        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-2");

        CycleContextData context = baseContext()
                .withLastEvolutionFingerprint("fp-1")
                .withRecentEvolutionFingerprints(List.of("fp-x"));

        CycleContextData result = agent.carryOut(context);

        assertThat(result.lastEvolutionFingerprint()).isEqualTo("fp-2");
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isFalse();
        assertThat(DerivedFacts.evolutionFingerprintChanged(result)).isTrue();
    }

    @Test
    void execute_blankFingerprint_doesNotModifyFingerprintOrSignals() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        EvolutionOutcome outcome = oneFileOutcome("#raw");
        script.answers(outcome);

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("   "); // blank

        CycleContextData context = baseContext()
                .withLastEvolutionFingerprint("fp-1")
                .withRecentEvolutionFingerprints(List.of("fp-x"));

        CycleContextData result = agent.carryOut(context);

        // unchanged
        assertThat(result.lastEvolutionFingerprint()).isEqualTo("fp-1");
        assertThat(result.recentEvolutionFingerprints()).containsExactly("fp-x");
        assertThat(DerivedFacts.evolutionFingerprintChanged(result)).isFalse();
        assertThat(result.hasOpenRequest(BasicSignals.REPETITION_DETECTED)).isFalse();
    }

    @Test
    void execute_afterStagnationSignal_usesDivergentEvolutionOnceAndConsumesStagnation() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        script.answers(oneFileOutcome("#normal"));

        script.answersDivergent(oneFileOutcome("#divergent"));

        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-1");

        CycleContextData context = baseContext()
                .issueRequest(com.walpro.autobuilder.run.ChannelRequest.of(BasicSignals.STAGNATION, 1.0, "test", com.walpro.autobuilder.run.ChannelRequest.horizonFromDecay(1.0, 0.2)));

        CycleContextData first = agent.carryOut(context);

        assertThat(first.evolutionOutcome().rawResponse()).isEqualTo("#divergent");
        assertThat(first.hasOpenRequest(BasicSignals.STAGNATION)).isFalse();
        assertThat(script.times(true)).isEqualTo(1);
        assertThat(script.times(false)).isZero();

        CycleContextData second = agent.carryOut(first);

        assertThat(second.evolutionOutcome().rawResponse()).isEqualTo("#normal");
        assertThat(script.times(false)).isEqualTo(1);
    }

    @Test
    void execute_trimsAndDedupsRecentEvolutionFingerprints_max10_newestFirst() throws Exception {
        CandidateCoordinator agent = newAgent();
        stubDiffPipeline();

        EvolutionOutcome outcome = new EvolutionOutcome(
                List.of(new FileMutation("a.txt", "A")),
                List.of(),
                "summary",
                "raw"
        );

        script.answers(outcome);
        when(fingerprintService.computeEvolutionFingerprint(any())).thenReturn("fp-new");

        List<String> old = List.of("fp-1","fp-2","fp-3","fp-4","fp-5","fp-6","fp-7","fp-8","fp-9","fp-10","fp-11");

        CycleContextData ctx = baseContext()
                .withCycleName("cycle-2")
                .withRecentEvolutionFingerprints(old);

        CycleContextData out = agent.carryOut(ctx);

        assertThat(out.recentEvolutionFingerprints().get(0)).isEqualTo("fp-new");
        assertThat(out.recentEvolutionFingerprints()).doesNotHaveDuplicates();
        assertThat(out.recentEvolutionFingerprints().size()).isLessThanOrEqualTo(10);
    }
}
