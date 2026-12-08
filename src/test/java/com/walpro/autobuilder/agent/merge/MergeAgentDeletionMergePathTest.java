package com.walpro.autobuilder.agent.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.capability.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.util.HashingUtils;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.model.MergeTrace;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The merge walks the mutation directories, which hold only what was written, so a delete
 * directive had no variant to merge and was never applied (found 2026-09-14: the model removed
 * one of two parallel stores, the loop compiled, judged and would have merged the tree with both).
 * The delete list lives in the cycle's {@code meta.json} and in the live context; the merge must
 * honour it, and the build gate's rollback must be able to put the file back.
 */
class MergeAgentDeletionMergePathTest {

    @TempDir Path tempDir;

    private static final String STORE_PATH = "src/main/java/com/example/library/domain/store/BookStore.java";
    private static final String REPO_PATH = "src/main/java/com/example/library/domain/repository/BookRepository.java";

    private static final String OLD_APP = "src/main/java/com/example/library/domain/LibraryApplication.java";
    private static final String NEW_APP = "src/main/java/com/example/library/LibraryApplication.java";

    /** T1-HL: the merge of one accepted mutation, against a tree that holds the type at its old package. */
    private CycleContextData mergeAMoveOfTheApplication(boolean deletesTheOldFile, FileService fileService,
                                                        MutationSnapshotService snapshotService) throws Exception {
        FileVariantCollector collector = new FileVariantCollector(
                fileService, snapshotService, com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        MergeProcessor mergeProcessor = mock(MergeProcessor.class);
        var classifierAgent = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        var buildExecutor = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(any(), anyString()))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", "cycle-merge"));
        GoalPlannerService goalPlannerService = mock(GoalPlannerService.class);
        MergeAgent agent = new MergeAgent(
                fileService, collector, mergeProcessor, new CycleMergeTracker(fileService, snapshotService),
                mock(MergeActionRegistrar.class), goalPlannerService, buildExecutor,
                new BlockerSubgoalInjector(goalPlannerService, classifierAgent, fileService,
                        com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier()),
                new MergeRollbackService(), snapshotService,
                mock(com.walpro.autobuilder.core.build.CompileProbeService.class), classifierAgent,
                new PackageFragmentationCheck(fileService),
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());

        String app = "package com.example.library;\n@SpringBootApplication public class LibraryApplication {}";
        fileService.writeFileResolved(fileService.resolveSecurePath("output/" + OLD_APP),
                "package com.example.library.domain;\npublic class LibraryApplication {}");
        fileService.writeFileResolved(fileService.resolveSecurePath("mutations/cycle-a/" + NEW_APP), app);
        List<String> deletes = deletesTheOldFile ? List.of(OLD_APP) : List.of();
        snapshotService.writeMutationMeta(CycleContextData.builder()
                .cycleName("cycle-a").outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Move the application to the base package")
                .mutationState(MutationAcceptanceState.ACCEPTED).merged(false)
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation(NEW_APP, app)), deletes, "llm", ""))
                .build());
        when(mergeProcessor.process(anyString(), anyString(), anyList(), anyBoolean(), any()))
                .thenAnswer(inv -> {
                    FileVariant v = ((List<FileVariant>) inv.getArgument(2)).get(0);
                    return MergeResult.asMerged("", v.content(), Set.of(v.originCycleId()));
                });
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-merge").outputPath(fileService.resolveSecurePath("output").toString())
                .currentSubGoalId("goal-1")
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test"));
        return agent.mergeCompletedBranch(ctx);
    }

    @Test
    @DisplayName("T1-HL: a mutation that writes a type at its new package and deletes it at the old one is a move, and merges")
    void aMoveOfATypeMerges() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);

        CycleContextData after = mergeAMoveOfTheApplication(true, fileService, snapshotService);

        assertThat(after.packageFragmentation()).as("no fragmentation reported for a move").isNull();
        assertThat(fileService.exists("output/" + NEW_APP)).isTrue();
        assertThat(fileService.exists("output/" + OLD_APP)).isFalse();
        assertThat(after.merged()).isTrue();
    }

    @Test
    @DisplayName("T1-HL: the same write without the deletion is a fragment, and is still rejected")
    void aFragmentIsStillRejected() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);

        CycleContextData after = mergeAMoveOfTheApplication(false, fileService, snapshotService);

        assertThat(after.packageFragmentation()).isNotNull();
        assertThat(after.packageFragmentation().conflicts()).hasSize(1);
        assertThat(fileService.exists("output/" + NEW_APP)).isFalse();
        assertThat(fileService.exists("output/" + OLD_APP)).isTrue();
        assertThat(snapshotService.readMutationMeta("mutations/cycle-a/meta.json").mutationState())
                .isEqualTo(MutationAcceptanceState.REJECTED);
    }

    @Test
    @DisplayName("a merged mutation's delete directive removes the file, and the gate's rollback restores it")
    void theDeleteDirectiveIsAppliedAtMerge() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        FileVariantCollector collector = new FileVariantCollector(
                fileService, snapshotService, com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        CycleMergeTracker tracker = new CycleMergeTracker(fileService, snapshotService);
        MergeProcessor mergeProcessor = mock(MergeProcessor.class);
        MergeActionRegistrar registrar = mock(MergeActionRegistrar.class);
        GoalPlannerService goalPlannerService = mock(GoalPlannerService.class);
        var classifierAgent = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        var buildExecutor = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        List<Boolean> repoPresentDuringGate = new ArrayList<>();
        when(buildExecutor.execute(any(), anyString())).thenAnswer(inv -> {
            repoPresentDuringGate.add(fileService.exists("output/" + REPO_PATH));
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", "cycle-merge");
        });
        BlockerSubgoalInjector injector = new BlockerSubgoalInjector(
                goalPlannerService, classifierAgent, fileService,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        MergeAgent agent = new MergeAgent(
                fileService, collector, mergeProcessor, tracker, registrar, goalPlannerService,
                buildExecutor, injector, new MergeRollbackService(), snapshotService,
                mock(com.walpro.autobuilder.core.build.CompileProbeService.class), classifierAgent,
                new com.walpro.autobuilder.core.build.PackageFragmentationCheck(fileService),
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());

        // The tree before the merge holds the repository the mutation asks to delete.
        Path repo = fileService.resolveSecurePath("output/" + REPO_PATH);
        fileService.writeFileResolved(repo, "class BookRepository {}");
        // The accepted mutation: one written file, one deletion, recorded in its meta.json.
        Path storeFile = fileService.resolveSecurePath("mutations/cycle-a/" + STORE_PATH);
        fileService.writeFileResolved(storeFile, "class BookStore {}");
        snapshotService.writeMutationMeta(CycleContextData.builder()
                .cycleName("cycle-a").outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Unify the store")
                .mutationState(MutationAcceptanceState.ACCEPTED).merged(false)
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(STORE_PATH, "class BookStore {}")), List.of(REPO_PATH), "llm", ""))
                .build());
        when(mergeProcessor.process(anyString(), anyString(), anyList(), anyBoolean(), any()))
                .thenAnswer(inv -> {
                    List<FileVariant> variants = inv.getArgument(2);
                    FileVariant v = variants.get(0);
                    return MergeResult.asMerged("", v.content(), java.util.Set.of(v.originCycleId()));
                });
        String absoluteOutput = fileService.resolveSecurePath("output").toString();
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-merge").outputPath(absoluteOutput).currentSubGoalId("goal-1")
                .previousOutput(Map.of(REPO_PATH, "class BookRepository {}"))
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(STORE_PATH, "class BookStore {}")), List.of(REPO_PATH), "llm", ""))
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test"));

        CycleContextData after = agent.mergeCompletedBranch(ctx);

        assertThat(fileService.exists("output/" + STORE_PATH)).isTrue();
        assertThat(fileService.exists("output/" + REPO_PATH))
                .as("the file the mutation asked to delete is gone from the merged tree")
                .isFalse();
        assertThat(repoPresentDuringGate).as("the post-merge build gate compiled the tree without it").containsExactly(false);
        assertThat(after.merged()).isTrue();
    }

    @Test
    @DisplayName("when the gate fails, the deleted file comes back with everything else")
    void aFailedGateRestoresTheDeletedFile() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        FileVariantCollector collector = new FileVariantCollector(
                fileService, snapshotService, com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        CycleMergeTracker tracker = new CycleMergeTracker(fileService, snapshotService);
        MergeProcessor mergeProcessor = mock(MergeProcessor.class);
        GoalPlannerService goalPlannerService = mock(GoalPlannerService.class);
        var classifierAgent = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        // The rollback path classifies the failure for the next prompt; the pattern matcher is enough here.
        when(classifierAgent.classify(anyString()))
                .thenAnswer(inv -> com.walpro.autobuilder.core.build.BuildErrorClassifier.classify(inv.getArgument(0)));
        var buildExecutor = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(any(), anyString())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "cannot find symbol BookRepository", 10L, "compile", "cycle-merge"));
        BlockerSubgoalInjector injector = new BlockerSubgoalInjector(
                goalPlannerService, classifierAgent, fileService,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        MergeAgent agent = new MergeAgent(
                fileService, collector, mergeProcessor, tracker, mock(MergeActionRegistrar.class), goalPlannerService,
                buildExecutor, injector, new MergeRollbackService(), snapshotService,
                mock(com.walpro.autobuilder.core.build.CompileProbeService.class), classifierAgent,
                new com.walpro.autobuilder.core.build.PackageFragmentationCheck(fileService),
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        fileService.writeFileResolved(fileService.resolveSecurePath("output/" + REPO_PATH), "class BookRepository {}");
        fileService.writeFileResolved(fileService.resolveSecurePath("mutations/cycle-a/" + STORE_PATH), "class BookStore {}");
        snapshotService.writeMutationMeta(CycleContextData.builder()
                .cycleName("cycle-a").outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Unify the store")
                .mutationState(MutationAcceptanceState.ACCEPTED).merged(false)
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(STORE_PATH, "class BookStore {}")), List.of(REPO_PATH), "llm", ""))
                .build());
        when(mergeProcessor.process(anyString(), anyString(), anyList(), anyBoolean(), any()))
                .thenAnswer(inv -> {
                    List<FileVariant> variants = inv.getArgument(2);
                    FileVariant v = variants.get(0);
                    return MergeResult.asMerged("", v.content(), java.util.Set.of(v.originCycleId()));
                });
        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-merge").outputPath(fileService.resolveSecurePath("output").toString())
                .currentSubGoalId("goal-1").previousOutput(Map.of(REPO_PATH, "class BookRepository {}"))
                .buildOutcome(new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "compile", "before"))
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(STORE_PATH, "class BookStore {}")), List.of(REPO_PATH), "llm", ""))
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of("merge", 1.0, 0.0, "test"));

        CycleContextData after = agent.mergeCompletedBranch(ctx);

        assertThat(after.rolledBackThisCycle()).isTrue();
        assertThat(fileService.exists("output/" + REPO_PATH)).as("rolled back: the deleted file is restored").isTrue();
        assertThat(fileService.exists("output/" + STORE_PATH)).as("rolled back: the added file is removed").isFalse();
    }

    enum Gate { PASS, FAIL, TIMEOUT, INTERRUPTED, CHANGED_STAGE, CHANGED_BUILD_INPUT, CHANGED_LIVE_BASELINE }

    enum RetryFailure { TIMEOUT, DISABLED_BUILD, WORKSPACE, SYNTHESIS }

    @ParameterizedTest
    @EnumSource(RetryFailure.class)
    void legacyStagingRetiresUnpublishedCandidatesAcrossReopens(RetryFailure failure) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var files = new FileService(tempDir.toString(), mapper);
        files.ensureDefaultFolders();
        files.writeFile("output/" + STORE_PATH, "baseline");
        var original = writeAcceptedVariant(files, new MutationSnapshotService(files, mapper),
                "original", "candidate", List.of());
        var build = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(failure != RetryFailure.DISABLED_BUILD);
        when(build.executeIn(anyString(), anyString(), isNull())).thenAnswer(call ->
                failure == RetryFailure.DISABLED_BUILD ? BuildOutcome.skipped("build executor disabled")
                        : new BuildOutcome(BuildResult.TIMEOUT, "", 1, "compile", call.getArgument(1)));
        var processor = mock(MergeProcessor.class);
        when(processor.synthesize(eq(STORE_PATH), eq("baseline"), anyList(), eq(true), any())).thenReturn(
                failure == RetryFailure.SYNTHESIS ? MergeResult.asFailed("synthesis failed")
                        : MergeResult.asMerged("baseline", "candidate", Set.of("original")));
        if (failure == RetryFailure.WORKSPACE) {
            Files.createSymbolicLink(tempDir.resolve("output/unsupported-link"), Path.of("missing"));
        }

        for (int attempt = 1; attempt <= 3; attempt++) {
            var snapshots = new MutationSnapshotService(files, mapper);
            var classifier = com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier();
            var collector = new FileVariantCollector(files, snapshots, classifier);
            var goals = mock(GoalPlannerService.class);
            var errors = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
            var rollback = new MergeRollbackService();
            var fragmentation = new PackageFragmentationCheck(files);
            var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation,
                    new TestDependencyEnsurer(files));
            var agent = new MergeAgent(files, collector, processor, new CycleMergeTracker(files, snapshots),
                    mock(MergeActionRegistrar.class), goals, build,
                    new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, snapshots,
                    probe, errors, fragmentation, classifier);
            ReflectionTestUtils.setField(agent, "stageMerges", true);
            ReflectionTestUtils.setField(agent, "kernelMergeObserver", new LegacyMergeObserver(files, new LegacyCandidateObserver(files)));

            var context = original.withCycleName("retry-" + attempt).withOutputPath("output").withMutationPath("mutations/original");
            assertThat(collector.hasAnyVariant(context)).isTrue();
            var result = agent.mergeCompletedBranch(context);
            assertThat(result.merged()).isFalse();
            var verdict = attempt == 3 ? MutationAcceptanceState.REJECTED : MutationAcceptanceState.ACCEPTED;
            assertThat(result.mutationState()).isEqualTo(verdict);
            snapshots.persistMutationState(context, null); // a late legacy write cannot resurrect an exhausted candidate
            var saved = snapshots.readMutationMeta("mutations/original/meta.json");
            assertThat(saved.stagedMergeAttempts()).isEqualTo(attempt);
            assertThat(saved.mutationState()).isEqualTo(verdict);
            assertThat(collector.hasAnyVariant(context)).isEqualTo(attempt < 3);
        }
        assertThat(tempDir.resolve("output").resolve(STORE_PATH)).hasContent("baseline");
    }

    @ParameterizedTest
    @EnumSource(Gate.class)
    void stagesCombinedVariantsAndDeferredDeletionBeforeTheGate(Gate gate) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var files = new FileService(tempDir.toString(), mapper);
        files.ensureDefaultFolders();
        var snapshots = new MutationSnapshotService(files, mapper);
        var tracker = new CycleMergeTracker(files, snapshots);
        var classifier = com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier();
        var collector = new FileVariantCollector(files, snapshots, classifier);
        var processor = mock(MergeProcessor.class);
        var goals = mock(GoalPlannerService.class);
        var errors = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call ->
                com.walpro.autobuilder.core.build.BuildErrorClassifier.classify(call.getArgument(0)));
        var build = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation,
                new TestDependencyEnsurer(files));
        var registrar = mock(MergeActionRegistrar.class);
        var agent = new MergeAgent(files, collector, processor, tracker, registrar, goals, build,
                new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, snapshots,
                probe, errors, fragmentation, classifier);
        ReflectionTestUtils.setField(agent, "stageMerges", true);
        ReflectionTestUtils.setField(agent, "kernelMergeObserver",
                new LegacyMergeObserver(files, new LegacyCandidateObserver(files)));

        String oldStore = "class BookStore {}";
        String oldRepo = "class BookRepository {}";
        String synthesis = "class BookStore { int combined = 3; }";
        files.writeFile("output/" + STORE_PATH, oldStore);
        files.writeFile("output/" + REPO_PATH, oldRepo);
        files.writeFile("output/settings.txt", "project setting");
        var deferred = writeAcceptedVariant(files, snapshots, "cycle-deferred", "class BookStore { int first; }", List.of(REPO_PATH));
        var current = writeAcceptedVariant(files, snapshots, "cycle-current", "class BookStore { int second; }", List.of());

        when(processor.synthesize(eq(STORE_PATH), eq(oldStore), anyList(), eq(true), any())).thenAnswer(call -> {
            List<FileVariant> variants = call.getArgument(2);
            assertThat(variants).extracting(FileVariant::originCycleId).containsExactlyInAnyOrder(deferred.cycleName(), current.cycleName());
            return MergeResult.asMerged(oldStore, synthesis, Set.of(deferred.cycleName(), current.cycleName()));
        });
        when(build.executeIn(anyString(), eq("cycle-current-probe"), isNull())).thenAnswer(call -> {
            assertThat(files.readFile("output/" + STORE_PATH)).isEqualTo(oldStore);
            Path tree = Path.of(call.getArgument(0, String.class));
            assertThat(tree.resolve(REPO_PATH)).doesNotExist();
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-current-probe");
        });
        when(build.executeIn(anyString(), eq("cycle-current"), isNull())).thenAnswer(call -> {
            Path tree = Path.of(call.getArgument(0, String.class));
            assertThat(Files.readString(tree.resolve(STORE_PATH))).isEqualTo(synthesis);
            assertThat(tree.resolve(REPO_PATH)).doesNotExist();
            assertThat(files.readFile("output/" + STORE_PATH)).isEqualTo(oldStore);
            assertThat(files.readFile("output/" + REPO_PATH)).isEqualTo(oldRepo);
            assertManifest(deferred.cycleName(), current.cycleName(), synthesis);
            if (gate == Gate.INTERRUPTED) Thread.currentThread().interrupt();
            if (gate == Gate.CHANGED_STAGE) Files.writeString(tree.resolve(STORE_PATH), oldStore);
            if (gate == Gate.CHANGED_BUILD_INPUT) Files.writeString(tree.resolve("settings.txt"), "changed by build");
            if (gate == Gate.CHANGED_LIVE_BASELINE) files.writeFile("output/settings.txt", "operator change");
            return switch (gate) {
                case FAIL -> new BuildOutcome(BuildResult.COMPILE_ERROR, "cannot find symbol BookRepository", 1, "compile", "cycle-current");
                case TIMEOUT -> new BuildOutcome(BuildResult.TIMEOUT, "", 1, "compile", "cycle-current");
                default -> new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-current");
            };
        });
        var context = current.withOutputPath(tempDir.resolve("output").toString())
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()));

        switch (gate) {
            case PASS -> assertThat(agent.mergeCompletedBranch(context).merged()).isTrue();
            case FAIL -> assertThat(agent.mergeCompletedBranch(context).rolledBackThisCycle()).isTrue();
            case TIMEOUT -> {
                assertThat(agent.mergeCompletedBranch(context).merged()).isFalse();
                assertThat(snapshots.readMutationMeta("mutations/cycle-deferred/meta.json").mutationState())
                        .isEqualTo(MutationAcceptanceState.ACCEPTED);
            }
            case INTERRUPTED -> {
                try {
                    assertThatThrownBy(() -> agent.mergeCompletedBranch(context)).isInstanceOf(InterruptedIOException.class);
                } finally {
                    Thread.interrupted();
                }
            }
            case CHANGED_STAGE, CHANGED_BUILD_INPUT, CHANGED_LIVE_BASELINE ->
                    assertThat(agent.mergeCompletedBranch(context).merged()).isFalse();
        }

        verify(build, never()).execute(any(), anyString());
        verify(build).executeIn(anyString(), eq("cycle-current-probe"), isNull());
        if (gate == Gate.PASS) {
            assertThat(files.readFile("output/" + STORE_PATH)).isEqualTo(synthesis);
            assertThat(tempDir.resolve("output/" + REPO_PATH)).doesNotExist();
            verify(processor).recordMerge(eq(STORE_PATH), eq("cycle-current"), any());
            var verified = readMergeRecord("merge-verified-", LegacyMergeObserver.VerifiedInputs.class);
            assertThat(verified.build().result()).isEqualTo(BuildResult.COMPILE_OK);
            assertThat(verified.inputs()).containsEntry(STORE_PATH, HashingUtils.hashSha256(synthesis)).doesNotContainKey(REPO_PATH);
        } else {
            assertThat(files.readFile("output/" + STORE_PATH)).isEqualTo(oldStore);
            assertThat(files.readFile("output/" + REPO_PATH)).isEqualTo(oldRepo);
            verify(processor, never()).recordMerge(any(), any(), any());
            try (var evidence = Files.list(tempDir.resolve("meta/kernel-shadow"))) {
                assertThat(evidence.noneMatch(p -> p.getFileName().toString().startsWith("merge-verified-"))).isTrue();
            }
        }
        try (var paths = Files.list(tempDir)) {
            assertThat(paths.noneMatch(p -> p.getFileName().toString().startsWith(".autobuilder-probe-"))).isTrue();
        }
    }

    private void assertManifest(String deferred, String current, String synthesized) throws IOException {
        var manifest = readMergeRecord("merge-manifest-", LegacyMergeObserver.Manifest.class);
        assertThat(manifest.baseline()).containsKeys(REPO_PATH, "settings.txt");
        assertThat(manifest.synthesized()).containsEntry(STORE_PATH, HashingUtils.hashSha256(synthesized))
                .containsEntry("settings.txt", HashingUtils.hashSha256("project setting")).doesNotContainKey(REPO_PATH);
        assertThat(manifest.contributions()).containsOnlyKeys(deferred, current);
        assertThat(manifest.contributions().get(deferred).deletions()).containsExactly(REPO_PATH);
        var store = new FileContentStore(tempDir.resolve("meta/kernel-shadow/content"));
        for (String cycle : List.of(deferred, current)) {
            var reference = manifest.contributions().get(cycle).writes().get(STORE_PATH);
            try (var contents = store.retrieve(reference)) {
                assertThat(contents.readAllBytes()).isEqualTo(Files.readAllBytes(tempDir.resolve("mutations/" + cycle).resolve(STORE_PATH)));
            }
        }
    }

    private <T> T readMergeRecord(String prefix, Class<T> type) throws IOException {
        try (var records = Files.list(tempDir.resolve("meta/kernel-shadow"))) {
            var file = records.filter(p -> p.getFileName().toString().startsWith(prefix)).findFirst().orElseThrow();
            return KernelPersistenceJson.createMapper().readValue(file.toFile(), type);
        }
    }

    private CycleContextData writeAcceptedVariant(FileService files, MutationSnapshotService snapshots,
                                                   String cycle, String source, List<String> deletions) throws IOException {
        files.writeFile("mutations/" + cycle + "/" + STORE_PATH, source);
        var context = CycleContextData.builder().cycleName(cycle).outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Unify the store")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation(STORE_PATH, source)), deletions, "proposal", ""))
                .build();
        snapshots.writeMutationMeta(context);
        return context;
    }

    @Test
    void stagesAndRecordsADeferredProposalWithOnlyADeletion() throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var files = new FileService(tempDir.toString(), mapper);
        files.ensureDefaultFolders();
        files.writeFile("output/" + REPO_PATH, "class BookRepository {}");
        var snapshots = new MutationSnapshotService(files, mapper);
        String origin = "cycle-delete";
        snapshots.writeMutationMeta(CycleContextData.builder().cycleName(origin).outputPath("output")
                .currentSubGoalId("goal-1").currentSubGoalDescription("Remove the unused repository")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionOutcome(new EvolutionOutcome(List.of(), List.of(REPO_PATH), "delete", ""))
                .build());
        var classifier = com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier();
        var collector = new FileVariantCollector(files, snapshots, classifier);
        ReflectionTestUtils.setField(collector, "stageMerges", true);
        var build = mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(build.executeIn(anyString(), anyString(), isNull())).thenAnswer(call -> {
            var tree = Path.of(call.getArgument(0, String.class));
            assertThat(tree.resolve(REPO_PATH)).doesNotExist();
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).exists();
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", call.getArgument(1));
        });
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation,
                new TestDependencyEnsurer(files));
        var processor = mock(MergeProcessor.class);
        var goals = mock(GoalPlannerService.class);
        var errors = mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        var agent = new MergeAgent(files, collector, processor, new CycleMergeTracker(files, snapshots),
                mock(MergeActionRegistrar.class), goals, build,
                new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, snapshots,
                probe, errors, fragmentation, classifier);
        ReflectionTestUtils.setField(agent, "stageMerges", true);
        ReflectionTestUtils.setField(agent, "kernelMergeObserver", new LegacyMergeObserver(files, new LegacyCandidateObserver(files)));
        var context = CycleContextData.builder().cycleName("cycle-publish").outputPath("output").currentSubGoalId("goal-1").build();

        assertThat(collector.hasAnyVariant(context)).isTrue();
        assertThat(agent.mergeCompletedBranch(context).merged()).isTrue();

        verify(build).executeIn(anyString(), eq("cycle-publish-probe"), isNull());
        verify(build).executeIn(anyString(), eq("cycle-publish"), isNull());
        verify(processor, never()).synthesize(any(), any(), anyList(), anyBoolean(), any());
        assertThat(tempDir.resolve("output").resolve(REPO_PATH)).doesNotExist();
        assertThat(snapshots.readMutationMeta("mutations/" + origin + "/meta.json").merged()).isTrue();
        assertThat(collector.hasAnyVariant(context)).isFalse();
        var manifest = readMergeRecord("merge-manifest-", LegacyMergeObserver.Manifest.class);
        assertThat(manifest.contributions()).containsOnlyKeys(origin);
        assertThat(manifest.contributions().get(origin).writes()).isEmpty();
        assertThat(manifest.contributions().get(origin).deletions()).containsExactly(REPO_PATH);
    }
}
