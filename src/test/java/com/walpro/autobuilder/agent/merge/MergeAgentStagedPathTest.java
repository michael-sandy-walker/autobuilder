package com.walpro.autobuilder.agent.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.core.build.BuildExecutor;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.core.stuck.StuckLayer;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.model.MergeTrace;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * T4-MH: what the retired unstaged merge tests checked and the merge still does, now on the only route a merge has --
 * staged in a copy, built there, recorded, then published.
 */
class MergeAgentStagedPathTest {

    @TempDir Path tempDir;

    private static final String PATH = "src/main/java/com/example/library/domain/Book.java";

    private FileService files;
    private MutationSnapshotService snapshots;
    private GoalPlannerService goals;
    private MergeProcessor processor;

    @BeforeEach
    void setUp() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        files = new FileService(tempDir.toString(), mapper);
        files.ensureDefaultFolders();
        snapshots = new MutationSnapshotService(files, mapper);
        goals = mock(GoalPlannerService.class);
        processor = mock(MergeProcessor.class);
        when(processor.synthesize(anyString(), anyString(), anyList(), anyBoolean(), any())).thenAnswer(inv -> {
            FileVariant v = ((List<FileVariant>) inv.getArgument(2)).get(0);
            return MergeResult.asMerged("", v.content(), Set.of(v.originCycleId()));
        });
        files.writeFileResolved(files.resolveSecurePath("mutations/cycle-a/" + PATH), "class Book {}");
        snapshots.writeMutationMeta(CycleContextData.builder()
                .cycleName("cycle-a").outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Add the Book entity")
                .mutationState(MutationAcceptanceState.ACCEPTED).merged(false)
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation(PATH, "class Book {}")), List.of(), "llm", ""))
                .build());
    }

    /** A build answering by the tree it compiles: the merge gate's copy, or the deferred re-probe's copy. */
    private static BuildExecutor build(Function<String, BuildResult> byCycle) {
        var build = mock(BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(build.executeIn(anyString(), anyString(), any())).thenAnswer(inv -> {
            String cycle = inv.getArgument(1);
            var result = byCycle.apply(cycle);
            return new BuildOutcome(result, result == BuildResult.COMPILE_OK ? "" : "cannot find symbol Author", 1L,
                    "compile", cycle);
        });
        return build;
    }

    private CycleContextData merge(MergeAgent agent) throws Exception {
        return agent.mergeCompletedBranch(CycleContextData.builder()
                .cycleName("cycle-a").outputPath(files.resolveSecurePath("output").toString())
                .currentSubGoalId("goal-1")
                .buildOutcome(new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "compile", "before"))
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test")));
    }

    @Test
    void aPublishedMergeCountsOnTheGoalAndRecordsItsFiles() throws Exception {
        var agent = StagedMergeFixture.agent(files, snapshots, processor, build(cycle -> BuildResult.COMPILE_OK),
                goals, mock(MergeActionRegistrar.class));

        var after = merge(agent);

        assertThat(after.merged()).isTrue();
        assertThat(tempDir.resolve("output").resolve(PATH)).hasContent("class Book {}");
        verify(goals).incrementGoalMergeCount("goal-1");
        verify(goals).recordMergedFiles("goal-1", List.of(PATH));
    }

    @Test
    void aDiscardedMergeLeavesTheGoalsCountsAsTheyWere() throws Exception {
        var agent = StagedMergeFixture.agent(files, snapshots, processor, build(cycle -> BuildResult.COMPILE_ERROR),
                goals, mock(MergeActionRegistrar.class));

        var after = merge(agent);

        assertThat(after.merged()).isFalse();
        assertThat(tempDir.resolve("output").resolve(PATH)).doesNotExist();
        verify(goals, never()).incrementGoalMergeCount(anyString());
        verify(goals, never()).recordMergedFiles(anyString(), anyList());
    }

    @Test
    void aSucceedingMergeBuildIsReportedToTheStuckLayerAndAFailingOneIsNot() throws Exception {
        var layer = mock(StuckLayer.class);
        ObjectProvider<StuckLayer> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(layer);

        var failing = StagedMergeFixture.agent(files, snapshots, processor, build(cycle -> BuildResult.COMPILE_ERROR),
                goals, mock(MergeActionRegistrar.class));
        ReflectionTestUtils.setField(failing, "stuckLayer", provider);
        merge(failing);
        verify(layer, never()).buildSucceeded(anyString());

        snapshots.writeMutationMeta(snapshots.readMutationMeta("mutations/cycle-a/meta.json")
                .withMutationState(MutationAcceptanceState.ACCEPTED));
        var passing = StagedMergeFixture.agent(files, snapshots, processor, build(cycle -> BuildResult.COMPILE_OK),
                goals, mock(MergeActionRegistrar.class));
        ReflectionTestUtils.setField(passing, "stuckLayer", provider);
        merge(passing);
        verify(layer).buildSucceeded("cycle-a");
    }

    @Test
    void aDeferredMutationThatNoLongerCompilesIsRejectedBeforeTheMerge() throws Exception {
        // T1-EH: cycle-a was accepted in an earlier cycle; this cycle re-probes it in its own copy of the tree.
        var agent = StagedMergeFixture.agent(files, snapshots, processor, build(cycle -> BuildResult.COMPILE_ERROR),
                goals, mock(MergeActionRegistrar.class));

        var after = agent.mergeCompletedBranch(CycleContextData.builder()
                .cycleName("cycle-later").outputPath(files.resolveSecurePath("output").toString())
                .currentSubGoalId("goal-1")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test")));

        assertThat(snapshots.readMutationMeta("mutations/cycle-a/meta.json").mutationState())
                .isEqualTo(MutationAcceptanceState.REJECTED);
        assertThat(after.merged()).isFalse();
        assertThat(tempDir.resolve("output").resolve(PATH)).doesNotExist();
        verify(processor, never()).synthesize(eq(PATH), anyString(), anyList(), anyBoolean(), any());
    }
}
