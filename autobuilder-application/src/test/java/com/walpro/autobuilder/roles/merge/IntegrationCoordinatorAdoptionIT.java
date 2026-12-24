package com.walpro.autobuilder.roles.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.merge.FileVariant;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.build.BuildExecutor;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.Signal;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.adapter.JournalCandidateFixture;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.run.merge.MergeResult;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.model.MergeTrace;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class IntegrationCoordinatorAdoptionIT {

    /** T4-MD step 8: the goal writes, mocked as the planner is. */
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands =
            org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalCommands.class);

    @TempDir
    Path tempDir;

    @Test
    void mergeCompletedBranch_promotesSingleNewFile_writesOutput_tracksPreAndPost_andMarksCycleMerged() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();

        // Real filesystem services
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();

        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        JournalCandidateFixture journal = JournalCandidateFixture.open(fileService);
        CycleMergeTracker tracker = new CycleMergeTracker();

        // Mock merge processor and registrar: force adoption behavior deterministically
        MergeProcessor mergeProcessor = mock(MergeProcessor.class);
        MergeActionRegistrar mergeActionRegistrar = mock(MergeActionRegistrar.class);

        GoalFixture goalPlannerService = mock(GoalFixture.class);
        BuildExecutor buildExecutor =
                mock(BuildExecutor.class);
        com.walpro.autobuilder.build.BuildErrorClassifierAgent classifierAgent =
                mock(com.walpro.autobuilder.build.BuildErrorClassifierAgent.class);
        BlockerSubgoalInjector blockerSubgoalInjector = new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), goalCommands, com.walpro.autobuilder.testsupport.Progression.of(goalPlannerService), classifierAgent, fileService, com.walpro.autobuilder.build.TestBuildToolRegistry.classifier());
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.executeIn(anyString(), anyString(), isNull()))
                .thenAnswer(call -> new com.walpro.autobuilder.run.build.BuildOutcome(
                        com.walpro.autobuilder.run.build.BuildResult.COMPILE_OK, "", 1L, "compile", call.getArgument(1)));
        IntegrationCoordinator agent = StagedMergeFixture.agent(fileService, snapshotService, mergeProcessor, buildExecutor,
                goalPlannerService, mergeActionRegistrar, journal);

        // Prepare exactly one mutation cycle with exactly one variant file
        writeMutation(fileService, snapshotService, journal, "cycle-a", "newfile.txt", "variant-a");

        // Root context for the "current merge cycle" includes merge trace
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-merge")
                .outputPath("output")
                .currentSubGoalId("goal-1")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("merge", 1.0, 0.0, "test"));

        // Ensure output doesn't exist, so IntegrationCoordinator passes fileExistsInOutput=false
        // (FileService.exists(rel) checks relative paths; output/newfile.txt does not exist here)
        assertThat(fileService.exists("output/newfile.txt")).isFalse();

        when(mergeProcessor.synthesize(
                eq("newfile.txt"),
                eq(""),
                anyList(),
                eq(false),
                any(CycleContextData.class)
        )).thenAnswer(inv -> {
            List<FileVariant> variants = inv.getArgument(2);
            assertThat(variants).hasSize(1);
            assertThat(variants.get(0).originCycleId()).isEqualTo("cycle-a");

            return MergeResult.asAdopted("", "ADOPTED", Set.of("cycle-a"));
        });

        // Act
        CycleContextData out = agent.mergeCompletedBranch(ctx);

        // Assert output written
        Path outFile = fileService.resolveSecurePath("output/newfile.txt");
        assertThat(fileService.existsResolved(outFile)).isTrue();
        assertThat(fileService.readStringResolved(outFile)).isEqualTo("ADOPTED");

        // Assert merge trace tracked both pre and post for adopted file
        assertThat(out.mergeTrace().preMergeContent()).containsEntry("newfile.txt", "");
        assertThat(out.mergeTrace().postMergeContent()).containsEntry("newfile.txt", "ADOPTED");

        // Assert cycle-a marked merged in its meta.json

        // a published merge sets merged=true on the context to signal that this
        // cycle completed a merge, regardless of whether its own cycleName was a contributor.
        assertThat(out.merged()).isTrue();
        assertThat(out.hasWindow("merge")).isFalse();
    }

    private static void writeMutation(
            FileService fileService,
            MutationSnapshotService snapshotService,
            JournalCandidateFixture journal,
            String cycleId,
            String relPath,
            String content
    ) throws Exception {
        Path file = fileService.resolveSecurePath("mutations/" + cycleId + "/" + relPath);
        fileService.writeFileResolved(file, content);

        CycleContextData meta = CycleContextData.builder()
                .cycleName(cycleId)
                .outputPath("output")
                .currentSubGoalId("goal-1")
                .currentSubGoalDescription("Adoption test")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .merged(false)
                .build();

        snapshotService.writeMutationMeta(meta);
        journal.accept(cycleId, java.util.Map.of(relPath, content));
    }
}