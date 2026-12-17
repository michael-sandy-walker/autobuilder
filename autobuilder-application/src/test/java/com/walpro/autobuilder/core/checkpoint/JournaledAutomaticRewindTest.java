package com.walpro.autobuilder.core.checkpoint;

import com.walpro.autobuilder.testsupport.Commands;

import com.walpro.autobuilder.testsupport.Progression;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.adapter.JournalContributors;
import com.walpro.autobuilder.adapter.KernelArtifactPublisher;
import com.walpro.autobuilder.adapter.ProjectKernel;
import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.CompileProbeWorkspace;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalTransitionLog;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.build.VerifiedTree;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.settings.DiffConfigProperties;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.testsupport.PlannerJournals;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * T4-KO: the loop's own rewind on a project whose files and goals the journal holds. Real parts throughout -- the
 * rewind policy deciding at the halt edge, the project journal, its publisher, the checkpoints, the planner on the
 * journal -- with only the trigger skipped: field runs on the toy case never ground long enough to reach it.
 */
class JournaledAutomaticRewindTest {

    @TempDir
    Path project;

    private FileService files;
    private final ObjectMapper mapper = new ObjectMapper().findAndRegisterModules();
    private final FileRoleClassifier roles = new FileRoleClassifier(new BuildToolProbeProperties());
    private ProjectKernel kernel;
    private KernelArtifactPublisher publisher;
    private GoalPlannerService planner;
    private CheckpointService checkpoints;
    private RewindPolicy policy;

    @BeforeEach
    void setUp() throws IOException {
        files = new FileService(project.toString(), mapper);
        files.writeFile("output/Ledger.txt", "balance 0");
        files.writeFile("cache/resolutions.json", "{}");
        planner = PlannerJournals.planner(files, mock(GoalGraphService.class), new GoalPlannerConfigProperties());
        GoalTransitionLog log = new GoalTransitionLog(files, mapper);
        Commands.of(planner).setGoalTransitionLog(log);
        Commands.of(planner).resetInitialGoal("root", "Keep a balanced ledger");
        Commands.of(planner).addSubGoal("parser", "Parse ledger entries", false, "root");
        com.walpro.autobuilder.testsupport.Commands.of(planner).setCurrentSubGoal("parser");
        kernel = PlannerJournals.kernelFor(files);
        kernel.open("root", "Keep a balanced ledger", planner.getAllGoals());
        publisher = new KernelArtifactPublisher(kernel, files, roles, new JournalContributors(kernel));

        RunIdentityService identity = new RunIdentityService(files, mapper);
        StateManifest manifest = new StateManifest(new DefaultListableBeanFactory());
        DiffConfigProperties diff = new DiffConfigProperties();
        diff.setExcludeFolders(List.of("target", "logs"));
        StateFingerprintService fingerprints = new StateFingerprintService(files, mapper, com.walpro.autobuilder.testsupport.PlannerTree.readsOf(planner), manifest, diff);
        CheckpointArchive archive = new CheckpointArchive(files, diff);
        ReflectionTestUtils.setField(archive, "retain", 500);
        checkpoints = new CheckpointService(files, mapper, manifest, log, identity, fingerprints, com.walpro.autobuilder.testsupport.PlannerTree.readsOf(planner), archive);
        ReflectionTestUtils.setField(checkpoints, "kernelPublisher", publisher);
        ReflectionTestUtils.setField(checkpoints, "enabled", true);
        ReflectionTestUtils.setField(checkpoints, "retainCheckpoints", 40);
        checkpoints.setSnapshotService(new MutationSnapshotService(files, mapper));
        RewindService rewind = new RewindService(files, mapper, checkpoints, manifest, log, com.walpro.autobuilder.testsupport.TreeSync.of(planner), fingerprints, identity);
        ReflectionTestUtils.setField(rewind, "kernelPublisher", publisher);
        policy = new RewindPolicy(rewind);
    }

    /** A cycle ends: the tree is snapshotted and the point written, as the cycle tail does. */
    private void cycle(String id, boolean merged) throws IOException {
        files.copyFolder("output", "snapshots/" + id);
        checkpoints.write(CycleContextData.builder().cycleName(id).snapshotPath("snapshots/" + id)
                .currentGoalId("root").currentSubGoalId(planner.getCurrentSubGoalId()).merged(merged).build());
    }

    @Test
    @DisplayName("T4-KO: the loop backs out of a grind through the journal -- files, goals and planner")
    void theLoopsOwnRewindGoesThroughTheJournal() throws IOException {
        Path output = files.resolveSecurePath("output");
        cycle("cycle-1", true);
        long point = publisher.committedRevision();

        // The path the loop then took: a published change, a given-up subgoal and one planned and failed since.
        var baseline = CompileProbeWorkspace.inputDigests(output, roles);
        publisher.publishRepair(output, new VerifiedTree("later-path",
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-2"), baseline,
                Map.of("Ledger.txt", HashingUtils.hashSha256("balance 7"), "Export.txt", HashingUtils.hashSha256("csv")),
                Map.of("Ledger.txt", "balance 7", "Export.txt", "csv"), Set.of()));
        Progression.of(planner).transitionGoal("parser", GoalStatus.GIVEN_UP, "stuck on the format");
        Commands.of(planner).addSubGoal("export", "Export the ledger", false, "root");
        Progression.of(planner).transitionGoal("export", GoalStatus.GIVEN_UP, "no exporter");
        cycle("cycle-2", false);
        assertThat(publisher.committedRevision()).isGreaterThan(point);

        var result = policy.considerRewindInsteadOfHalting("cycle-3", 5);

        assertThat(result).as("the loop went back instead of halting").isPresent();
        assertThat(result.get().performed()).isTrue();
        assertThat(result.get().toCycleId()).isEqualTo("cycle-1");
        assertThat(result.get().failures()).isEmpty();
        assertThat(Files.readString(output.resolve("Ledger.txt"))).isEqualTo("balance 0");
        assertThat(output.resolve("Export.txt")).doesNotExist();
        assertThat(publisher.treeInputs(output)).isEqualTo(publisher.publishedInputsAt(point));
        assertThat(publisher.publishedInputsAt(publisher.committedRevision()))
                .as("the journal's published files are the restored ones").isEqualTo(publisher.treeInputs(output));
        assertThat(planner.getGoalById("parser").getStatus()).isEqualTo(GoalStatus.ACTIVE);
        assertThat(planner.getGoalById("export").getStatus()).isEqualTo(GoalStatus.SUBSUMED);
        assertThat(planner.getGoalById("export").getResolution()).contains("rewound out by the restore to cycle-1");
        assertThat(planner.getCurrentSubGoalId()).isEqualTo("parser");
        assertThat(project.resolve(RewindService.RESTORE_MARK)).doesNotExist();
    }
}
