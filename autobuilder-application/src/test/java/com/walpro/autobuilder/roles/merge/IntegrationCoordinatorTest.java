package com.walpro.autobuilder.roles.merge;

import com.walpro.autobuilder.run.merge.FileVariant;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.run.build.BlockerTypes;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.run.merge.PackageFragmentationReport;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.run.merge.MergeResult;
import com.walpro.autobuilder.goal.GoalFixture;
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
class IntegrationCoordinatorTest {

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
    protected GoalFixture goalPlannerService;

    @Mock
    protected com.walpro.autobuilder.build.BuildExecutor buildExecutor;

    @Mock
    protected com.walpro.autobuilder.platform.behaviour.BehaviourLogger behaviourLogger;

    @Mock
    protected com.walpro.autobuilder.build.MutationSnapshotService mutationSnapshotService;

    @Mock
    protected com.walpro.autobuilder.build.CompileProbeService compileProbeService;

    @Mock
    protected com.walpro.autobuilder.build.BuildErrorClassifierAgent buildErrorClassifierAgent;

    @Mock
    protected com.walpro.autobuilder.build.PackageFragmentationCheck packageFragmentationCheck;

    protected IntegrationCoordinator agent;

    @BeforeEach
    void setUp() {
        // T4-AN-4: default the classifier agent to delegate to the deterministic pattern matcher
        // so existing T1-DW/T1-DX tests see the same Classification they did before T4-AN-4.
        org.mockito.Mockito.lenient().when(buildErrorClassifierAgent.classify(anyString()))
                .thenAnswer(inv -> com.walpro.autobuilder.build.BuildErrorClassifier.classify(inv.getArgument(0)));
        // T4-BH: default the shared check to "no fragmentation" so existing tests not exercising
        // the guard keep their original behaviour. Tests asserting the guard fires set their own
        // when(...).thenReturn(Optional.of(...)) override.
        org.mockito.Mockito.lenient().when(packageFragmentationCheck.check(anyMap(), anyString(), org.mockito.ArgumentMatchers.anyCollection()))
                .thenReturn(java.util.Optional.empty());
        BlockerSubgoalInjector blockerSubgoalInjector = new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService), buildErrorClassifierAgent, fileService, com.walpro.autobuilder.build.TestBuildToolRegistry.classifier());
        agent = new IntegrationCoordinator(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                com.walpro.autobuilder.build.TreeCompiler.unrecorded(buildExecutor),
                blockerSubgoalInjector,
                new MergeRollbackService(),
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.build.TestBuildToolRegistry.classifier()
        );
    }

    @Test
    void role_returnsMerge() {
        assertThat(agent.capability()).isEqualTo("merge");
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
    void execute_delegatesToMergeCompletedBranch_andWrapsIOException() throws Exception {
        CycleContextData context = CycleContextData.builder()
                .cycleName("cycle-io")
                .outputPath("output")
                .build()
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("merge", 0.5, 0.1, "test"));

        BlockerSubgoalInjector inj = new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService), buildErrorClassifierAgent, fileService, com.walpro.autobuilder.build.TestBuildToolRegistry.classifier());
        MergeRollbackService rollbackSvc = new MergeRollbackService();
        IntegrationCoordinator spyCoordinator = spy(new IntegrationCoordinator(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                com.walpro.autobuilder.build.TreeCompiler.unrecorded(buildExecutor),
                inj,
                rollbackSvc,
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.build.TestBuildToolRegistry.classifier()
        ));

        // Happy path: execute() returns what mergeCompletedBranch returns
        CycleContextData merged = CycleContextData.builder()
                .cycleName("cycle-io-merged")
                .outputPath("output")
                .build();

        when(spyCoordinator.mergeCompletedBranch(context)).thenReturn(merged);

        CycleContextData result = spyCoordinator.carryOut(context);
        assertThat(result).isSameAs(merged);

        // IOException wrapping
        IntegrationCoordinator throwingSpy = spy(new IntegrationCoordinator(
                fileService,
                fileVariantCollector,
                mergeProcessor,
                cycleMergeTracker,
                mergeActionRegistrar,
                com.walpro.autobuilder.testsupport.Commands.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService),
                com.walpro.autobuilder.build.TreeCompiler.unrecorded(buildExecutor),
                inj,
                rollbackSvc,
                compileProbeService,
                buildErrorClassifierAgent,
                packageFragmentationCheck,
                com.walpro.autobuilder.build.TestBuildToolRegistry.classifier()
        ));

        when(throwingSpy.mergeCompletedBranch(context))
                .thenThrow(new IOException("boom"));

        Throwable thrown = catchThrowable(() -> throwingSpy.carryOut(context));
        assertThat(thrown)
                .isInstanceOf(RuntimeException.class)
                .hasCauseInstanceOf(IOException.class);
    }

}
