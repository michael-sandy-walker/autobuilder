package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BlockerTypes;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.merge.PackageFragmentationReport;
import com.walpro.autobuilder.core.lifecycle.BasicSignals;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.lifecycle.Signal;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.model.MergeTrace;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.IOException;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class MergeAgentTest {

    @Mock
    protected FileService fileService;

    @Mock
    protected FileVariantCollector fileVariantCollector;

    @Mock
    protected MergeProcessor mergeProcessor;

    @Mock
    protected CycleMergeTracker cycleMergeTracker;

    @Mock
    protected MergeActionRegistrar mergeActionRegistrar;

    @Mock
    protected GoalPlannerService goalPlannerService;

    @Mock
    protected com.walpro.autobuilder.core.build.BuildExecutor buildExecutor;

    @Mock
    protected com.walpro.autobuilder.observability.behaviour.BehaviourLogger behaviourLogger;

    @Mock
    protected com.walpro.autobuilder.core.persistence.MutationSnapshotService mutationSnapshotService;

    @Mock
    protected com.walpro.autobuilder.core.build.CompileProbeService compileProbeService;

    @Mock
    protected com.walpro.autobuilder.core.build.BuildErrorClassifierAgent buildErrorClassifierAgent;

    @Mock
    protected com.walpro.autobuilder.core.build.PackageFragmentationCheck packageFragmentationCheck;

    protected MergeAgent agent;

    @BeforeEach
    void setUp() {
        // T4-AN-4: default the classifier agent to delegate to the deterministic pattern matcher
        // so existing T1-DW/T1-DX tests see the same Classification they did before T4-AN-4.
        org.mockito.Mockito.lenient().when(buildErrorClassifierAgent.classify(anyString()))
                .thenAnswer(inv -> com.walpro.autobuilder.core.build.BuildErrorClassifier.classify(inv.getArgument(0)));
        // T4-BH: default the shared check to "no fragmentation" so existing tests not exercising
        // the guard keep their original behaviour. Tests asserting the guard fires set their own
        // when(...).thenReturn(Optional.of(...)) override.
        org.mockito.Mockito.lenient().when(packageFragmentationCheck.check(anyMap(), anyString(), org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(java.util.Optional.empty());
        BlockerSubgoalInjector blockerSubgoalInjector = new BlockerSubgoalInjector(goalPlannerService, buildErrorClassifierAgent, fileService, com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        agent = new MergeAgent(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                goalPlannerService,
                buildExecutor,
                blockerSubgoalInjector,
                new MergeRollbackService(),
                mutationSnapshotService,
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier()
        );
    }

    @Test
    void role_returnsMerge() {
        assertThat(agent.role()).isEqualTo("merge");
    }

    // T2-EW: a self-authored test on a no-test goal can satisfy nothing and can break everything.
    // Run 2026-07-27_21-27-38 compiled clean with an entry point in place and still ended
    // artifact-build-failed: `mvn package` compiles tests, and three self-authored test classes
    // referenced Member(String,String) after a MAIN change removed that constructor. Runs 2, 16
    // and 17 died in the same trap.

    private static final String NO_TEST_SPEC =
            "Evolve the application into a library book-lending REST API with three resource types."
                    + " Books: POST /books (create), GET /books (list all).";

    private static CycleContextData ctxWithSpec(String spec) {
        return CycleContextData.builder().cycleName("c").outputPath("output")
                .currentGoalDescription(spec).build();
    }

    @Test
    void testSourceIsNotMergedWhenTheSpecAsksForNoTests() {
        assertThat(agent.isUnrequestedTestSource(
                "src/test/java/com/example/demo/model/MemberTest.java", ctxWithSpec(NO_TEST_SPEC)))
                .isTrue();
    }

    @Test
    void mainSourcesAreNeverFiltered() {
        assertThat(agent.isUnrequestedTestSource(
                "src/main/java/com/example/demo/model/Member.java", ctxWithSpec(NO_TEST_SPEC)))
                .isFalse();
    }

    @Test
    void aSpecThatAsksForTestsKeepsEveryOne() {
        assertThat(agent.isUnrequestedTestSource(
                "src/test/java/com/example/demo/model/MemberTest.java",
                ctxWithSpec("Build the API and provide unit tests for each service.")))
                .isFalse();
    }

    @Test
    void noSpecToJudgeAgainstMeansNoOpinion() {
        assertThat(agent.isUnrequestedTestSource(
                "src/test/java/com/example/A.java", ctxWithSpec(null))).isFalse();
        assertThat(agent.isUnrequestedTestSource(
                "src/test/java/com/example/A.java", ctxWithSpec("   "))).isFalse();
        assertThat(agent.isUnrequestedTestSource(null, ctxWithSpec(NO_TEST_SPEC))).isFalse();
    }

    @Test
    void windowsSeparatorsAreRecognised() {
        assertThat(agent.isUnrequestedTestSource(
                "src\\test\\java\\com\\example\\A.java", ctxWithSpec(NO_TEST_SPEC))).isTrue();
    }

    @Test
    void mergeCompletedBranch_noSubGoal_returnsEarlyWithoutMerging() throws Exception {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-no-sg")
                .outputPath("output")
                // currentSubGoalId intentionally absent (null)
                .build();

        CycleContextData result = agent.mergeCompletedBranch(context);

        assertThat(result).isSameAs(context);
        verifyNoInteractions(cycleMergeTracker, fileVariantCollector, mergeProcessor, fileService);
    }

    @Test
    void mergeCompletedBranch_blankSubGoal_returnsEarlyWithoutMerging() throws Exception {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-blank-sg")
                .outputPath("output")
                .currentSubGoalId("  ")
                .build();

        CycleContextData result = agent.mergeCompletedBranch(context);

        assertThat(result).isSameAs(context);
        verifyNoInteractions(cycleMergeTracker, fileVariantCollector, mergeProcessor, fileService);
    }

    @Test
    void mergeCompletedBranch_skipsWhenCycleAlreadyMerged() throws Exception {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("output")
                .currentSubGoalId("sg-test")
                .build();

        when(cycleMergeTracker.isAlreadyMerged("cycle-1")).thenReturn(true);

        CycleContextData result = agent.mergeCompletedBranch(context);

        // Returns original context and does nothing else
        assertThat(result).isSameAs(context);

        verify(cycleMergeTracker).isAlreadyMerged("cycle-1");
        verify(fileVariantCollector).selectsJournalCandidates();
        verifyNoMoreInteractions(fileVariantCollector);
        verifyNoInteractions(mergeProcessor, fileService);
        verify(cycleMergeTracker, never()).markCyclesAsMerged(any(), any());
    }

    @Test
    void execute_delegatesToMergeCompletedBranch_andWrapsIOException() throws Exception {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-io")
                .outputPath("output")
                .build()
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 0.5, 0.1, "test"));

        BlockerSubgoalInjector inj = new BlockerSubgoalInjector(goalPlannerService, buildErrorClassifierAgent, fileService, com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        MergeRollbackService rollbackSvc = new MergeRollbackService();
        MergeAgent spyCoordinator = spy(new MergeAgent(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                goalPlannerService,
                buildExecutor,
                inj,
                rollbackSvc,
                mutationSnapshotService,
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier()
        ));

        // Happy path: execute() returns what mergeCompletedBranch returns
        CycleContextData merged = CycleContextData.builder()
                .cycleName("cycle-io-merged")
                .outputPath("output")
                .build();

        when(spyCoordinator.mergeCompletedBranch(context)).thenReturn(merged);

        CycleContextData result = spyCoordinator.execute(context);
        assertThat(result).isSameAs(merged);

        // IOException wrapping
        MergeAgent throwingSpy = spy(new MergeAgent(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                goalPlannerService,
                buildExecutor,
                inj,
                rollbackSvc,
                mutationSnapshotService,
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier()
        ));

        when(throwingSpy.mergeCompletedBranch(context))
                .thenThrow(new IOException("boom"));

        Throwable thrown = catchThrowable(() -> throwingSpy.execute(context));
        assertThat(thrown)
                .isInstanceOf(RuntimeException.class)
                .hasCauseInstanceOf(IOException.class);
    }

    @Test
    void mergeCompletedBranch_withoutAMergeObserver_mergesNothingAndLeavesTheTreeAlone() throws Exception {
        // T4-MH: a merge is staged and recorded before it is published; with nothing to record it, there is no
        // other route -- in particular none that writes the live tree directly.
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-1")
                .outputPath("output")
                .currentSubGoalId("sg-test")
                .build()
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test"));
        when(cycleMergeTracker.isAlreadyMerged("cycle-1")).thenReturn(false);

        CycleContextData result = agent.mergeCompletedBranch(context);

        assertThat(result.merged()).isFalse();
        assertThat(result.hasWindow("merge")).isFalse();
        verifyNoInteractions(mergeProcessor, fileService, buildExecutor, compileProbeService);
    }
}
