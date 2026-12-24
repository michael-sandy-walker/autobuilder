package com.walpro.autobuilder.roles.evolution;

import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;

import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.walpro.autobuilder.agent.evolution.EvolutionScript;
@ExtendWith(MockitoExtension.class)
class CandidateCoordinatorDiffPathTest {

    private final EvolutionScript script = new EvolutionScript();
    @Mock private MutationApplier mutationApplier;
    @Mock private FingerprintService fingerprintService;
    @Mock private ProjectDiffService projectDiffService;
    @Mock private ProjectDiffResult diffResult;
    @Mock private EvolutionGraphService evolutionGraphService;
    @Mock private EvaluationGraphFacade evaluationGraphFacade;
    @Mock private GoalFixture goalPlannerService;

    private CandidateCoordinator newAgent() {
        return new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph, mutationApplier, fingerprintService, projectDiffService, evolutionGraphService, evaluationGraphFacade, com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), new com.walpro.autobuilder.client.PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath());
    }

    @Test
    void computeProjectDiff_usesOutputOnlyInBootstrapPhase() throws Exception {
        CandidateCoordinator agent = newAgent();

        Path outputPath = Path.of("build/out");
        when(mutationApplier.resolveOutputPath()).thenReturn(outputPath);
        when(projectDiffService.computeDiff(eq(outputPath), isNull(), any())).thenReturn(diffResult);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("bootstrap")
                .previousAcceptedCycleName(null)
                .build();

        ProjectDiffResult result = agent.computeProjectDiff(ctx);

        assertThat(result).isSameAs(diffResult);
        verify(mutationApplier).resolveOutputPath();
        verify(projectDiffService).computeDiff(eq(outputPath), isNull(), eq(java.util.Set.of()));
        verifyNoMoreInteractions(projectDiffService);
    }

    @Test
    void computeProjectDiff_usesOutputAsPreviousForFirstMutationAfterBootstrap() throws Exception {
        CandidateCoordinator agent = newAgent();

        Path outputPath = Path.of("build/out");
        Path mutationPath = Path.of("mutations/cycle-1");

        when(mutationApplier.resolveOutputPath()).thenReturn(outputPath);
        when(mutationApplier.resolveMutationPath("cycle-1")).thenReturn(mutationPath);
        when(projectDiffService.computeDiff(eq(mutationPath), eq(outputPath), any())).thenReturn(diffResult);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-1")
                .previousAcceptedCycleName(null)
                .build();

        ProjectDiffResult result = agent.computeProjectDiff(ctx);

        assertThat(result).isSameAs(diffResult);
        verify(mutationApplier).resolveOutputPath();
        verify(mutationApplier).resolveMutationPath("cycle-1");
        verify(projectDiffService).computeDiff(eq(mutationPath), eq(outputPath), eq(java.util.Set.of()));
        verifyNoMoreInteractions(projectDiffService);
    }

    @Test
    void computeProjectDiff_usesPreviousAndCurrentMutationPathsForLaterCycles() throws Exception {
        CandidateCoordinator agent = newAgent();

        Path prev = Path.of("mutations/cycle-1");
        Path curr = Path.of("mutations/cycle-2");

        when(mutationApplier.resolveMutationPath("cycle-1")).thenReturn(prev);
        when(mutationApplier.resolveMutationPath("cycle-2")).thenReturn(curr);
        when(projectDiffService.computeDiff(eq(curr), eq(prev), any())).thenReturn(diffResult);

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-2")
                .previousAcceptedCycleName("cycle-1")
                .build();

        ProjectDiffResult result = agent.computeProjectDiff(ctx);

        assertThat(result).isSameAs(diffResult);
        verify(mutationApplier).resolveMutationPath("cycle-1");
        verify(mutationApplier).resolveMutationPath("cycle-2");
        verify(projectDiffService).computeDiff(eq(curr), eq(prev), eq(java.util.Set.of()));
        verifyNoMoreInteractions(projectDiffService);
    }
}
