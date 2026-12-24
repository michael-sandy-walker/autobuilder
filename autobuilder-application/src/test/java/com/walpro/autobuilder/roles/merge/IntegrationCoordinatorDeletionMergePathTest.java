package com.walpro.autobuilder.roles.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.CompileProbeService;
import com.walpro.autobuilder.build.PackageFragmentationCheck;
import com.walpro.autobuilder.build.inject.CompileFixInjector;
import com.walpro.autobuilder.adapter.CandidateRecords;
import com.walpro.autobuilder.adapter.MergeRecorder;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.util.HashingUtils;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.adapter.JournalCandidateFixture;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.run.merge.MergeResult;
import com.walpro.autobuilder.run.merge.FileVariant;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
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
 * The delete list is part of the candidate the journal holds; the merge must honour it, and a failed
 * gate must leave the live tree as it was.
 */
class IntegrationCoordinatorDeletionMergePathTest {

    /** T4-MD step 8: the goal writes, mocked as the planner is. */
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands =
            org.mockito.Mockito.mock(com.walpro.autobuilder.goal.GoalCommands.class);

    @TempDir Path tempDir;

    private static final String STORE_PATH = "src/main/java/com/example/library/domain/store/BookStore.java";
    private static final String REPO_PATH = "src/main/java/com/example/library/domain/repository/BookRepository.java";

    private static final String OLD_APP = "src/main/java/com/example/library/domain/LibraryApplication.java";
    private static final String NEW_APP = "src/main/java/com/example/library/LibraryApplication.java";

    /** A build that answers {@code result} for the merge gate of cycle {@code gateCycle} and compiles everything else. */
    private static com.walpro.autobuilder.build.BuildExecutor build(String gateCycle, BuildResult result,
                                                                        List<Path> gateTrees) {
        var build = mock(com.walpro.autobuilder.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(build.executeIn(anyString(), anyString(), isNull())).thenAnswer(inv -> {
            String cycle = inv.getArgument(1);
            if (!gateCycle.equals(cycle)) return new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "compile", cycle);
            gateTrees.add(Path.of(inv.getArgument(0, String.class)));
            return new BuildOutcome(result, result == BuildResult.COMPILE_OK ? "" : "cannot find symbol BookRepository",
                    10L, "compile", cycle);
        });
        return build;
    }

    private static MergeProcessor adoptingTheOnlyVersion() {
        MergeProcessor processor = mock(MergeProcessor.class);
        when(processor.synthesize(anyString(), anyString(), anyList(), anyBoolean(), any())).thenAnswer(inv -> {
            FileVariant v = ((List<FileVariant>) inv.getArgument(2)).get(0);
            return MergeResult.asMerged("", v.content(), Set.of(v.originCycleId()));
        });
        return processor;
    }

    private static CycleContextData mergeCycle(FileService fileService, Map<String, String> previousOutput)
            throws IOException {
        return CycleContextData.builder()
                .cycleName("cycle-merge").outputPath(fileService.resolveSecurePath("output").toString())
                .currentSubGoalId("goal-1").previousOutput(previousOutput)
                .buildOutcome(new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "compile", "before"))
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.run.ParticipationWindow.of("merge", 1.0, 0.0, "test"));
    }

    /** T1-HL: the merge of one accepted mutation, against a tree that holds the type at its old package. */
    private CycleContextData mergeAMoveOfTheApplication(boolean deletesTheOldFile, FileService fileService,
                                                        MutationSnapshotService snapshotService,
                                                        JournalCandidateFixture journal) throws Exception {
        IntegrationCoordinator agent = StagedMergeFixture.agent(fileService, snapshotService, adoptingTheOnlyVersion(),
                build("cycle-merge", BuildResult.COMPILE_OK, new ArrayList<>()), mock(GoalFixture.class),
                mock(MergeActionRegistrar.class), journal);
        String app = "package com.example.library;\n@SpringBootApplication public class LibraryApplication {}";
        fileService.writeFileResolved(fileService.resolveSecurePath("output/" + OLD_APP),
                "package com.example.library.domain;\npublic class LibraryApplication {}");
        journal.accept("cycle-a", Map.of(NEW_APP, app), deletesTheOldFile ? Set.of(OLD_APP) : Set.of());
        return agent.mergeCompletedBranch(mergeCycle(fileService, Map.of()));
    }

    @Test
    @DisplayName("T1-HL: a mutation that writes a type at its new package and deletes it at the old one is a move, and merges")
    void aMoveOfATypeMerges() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);

        CycleContextData after = mergeAMoveOfTheApplication(true, fileService, snapshotService,
                JournalCandidateFixture.open(fileService));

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

        var journal = JournalCandidateFixture.open(fileService);
        CycleContextData after = mergeAMoveOfTheApplication(false, fileService, snapshotService, journal);

        assertThat(after.packageFragmentation()).isNotNull();
        assertThat(after.packageFragmentation().conflicts()).hasSize(1);
        assertThat(fileService.exists("output/" + NEW_APP)).isFalse();
        assertThat(fileService.exists("output/" + OLD_APP)).isTrue();
        assertThat(journal.collector(fileService).hasAnyVariant(after))
                .as("the rejected fragment is not selected again").isFalse();
    }

    /** The accepted candidate of both deletion tests: one written file, one deletion, recorded in the journal. */
    private static void writeTheStoreMutation(FileService fileService, JournalCandidateFixture journal)
            throws IOException {
        fileService.writeFileResolved(fileService.resolveSecurePath("output/" + REPO_PATH), "class BookRepository {}");
        journal.accept("cycle-a", Map.of(STORE_PATH, "class BookStore {}"), Set.of(REPO_PATH));
    }

    @Test
    @DisplayName("a merged mutation's delete directive removes the file; the gate builds the staged tree without it")
    void theDeleteDirectiveIsAppliedAtMerge() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        List<Path> gateTrees = new ArrayList<>();
        List<Boolean> repoPresentDuringGate = new ArrayList<>();
        var build = build("cycle-merge", BuildResult.COMPILE_OK, gateTrees);
        var journal = JournalCandidateFixture.open(fileService);
        IntegrationCoordinator agent = StagedMergeFixture.agent(fileService, snapshotService, adoptingTheOnlyVersion(), build,
                mock(GoalFixture.class), mock(MergeActionRegistrar.class), journal);
        when(build.executeIn(anyString(), eq("cycle-merge"), isNull())).thenAnswer(inv -> {
            Path tree = Path.of(inv.getArgument(0, String.class));
            repoPresentDuringGate.add(Files.exists(tree.resolve(REPO_PATH)));
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).as("the live tree is untouched during the gate").exists();
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", "cycle-merge");
        });
        writeTheStoreMutation(fileService, journal);

        CycleContextData after = agent.mergeCompletedBranch(mergeCycle(fileService, Map.of(REPO_PATH, "class BookRepository {}")));

        assertThat(fileService.exists("output/" + STORE_PATH)).isTrue();
        assertThat(fileService.exists("output/" + REPO_PATH))
                .as("the file the mutation asked to delete is gone from the merged tree")
                .isFalse();
        assertThat(repoPresentDuringGate).as("the post-merge build gate compiled the staged tree without it").containsExactly(false);
        assertThat(after.merged()).isTrue();
    }

    @Test
    @DisplayName("when the gate fails, the live tree is as it was: the deleted file still there, the new one never written")
    void aFailedGateLeavesTheLiveTreeAsItWas() throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();
        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        var journal = JournalCandidateFixture.open(fileService);
        IntegrationCoordinator agent = StagedMergeFixture.agent(fileService, snapshotService, adoptingTheOnlyVersion(),
                build("cycle-merge", BuildResult.COMPILE_ERROR, new ArrayList<>()), mock(GoalFixture.class),
                mock(MergeActionRegistrar.class), journal);
        writeTheStoreMutation(fileService, journal);

        CycleContextData after = agent.mergeCompletedBranch(mergeCycle(fileService, Map.of(REPO_PATH, "class BookRepository {}")));

        assertThat(after.rolledBackThisCycle()).isTrue();
        assertThat(after.merged()).isFalse();
        assertThat(fileService.exists("output/" + REPO_PATH)).as("the deleted file is still in the live tree").isTrue();
        assertThat(fileService.exists("output/" + STORE_PATH)).as("the added file never reached the live tree").isFalse();
        assertThat(journal.collector(fileService).hasAnyVariant(after))
                .as("the rejected candidate is not selected again").isFalse();
    }

    enum Gate { PASS, FAIL, TIMEOUT, INTERRUPTED, CHANGED_STAGE, CHANGED_BUILD_INPUT, CHANGED_LIVE_BASELINE }

    enum RetryFailure { TIMEOUT, DISABLED_BUILD, WORKSPACE, SYNTHESIS }

    @ParameterizedTest
    @EnumSource(RetryFailure.class)
    void stagingRetiresUnpublishedCandidatesAcrossReopens(RetryFailure failure) throws Exception {
        var mapper = new ObjectMapper().findAndRegisterModules();
        var files = new FileService(tempDir.toString(), mapper);
        files.ensureDefaultFolders();
        files.writeFile("output/" + STORE_PATH, "baseline");
        var journal = JournalCandidateFixture.open(files);
        var original = writeAcceptedVariant(files, new MutationSnapshotService(files, mapper), journal,
                "original", "candidate", List.of());
        var build = mock(com.walpro.autobuilder.build.BuildExecutor.class);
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
            var classifier = com.walpro.autobuilder.build.TestBuildToolRegistry.classifier();
            var collector = journal.collector(files);
            var goals = mock(GoalFixture.class);
            var errors = mock(com.walpro.autobuilder.build.BuildErrorClassifierAgent.class);
            var rollback = new MergeRollbackService();
            var fragmentation = new PackageFragmentationCheck(files);
            var probe = new CompileProbeService(files, rollback, com.walpro.autobuilder.build.TreeCompiler.unrecorded(build), mock(CompileFixInjector.class), fragmentation);
            var agent = new IntegrationCoordinator(files, collector, processor, new CycleMergeTracker(),
                    mock(MergeActionRegistrar.class), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.build.TreeCompiler.unrecorded(build),
                    new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goals), goalCommands, com.walpro.autobuilder.testsupport.Progression.of(goals), errors, files, classifier), rollback,
                    probe, errors, fragmentation, classifier);
            journal.wire(agent);

            var context = original.withCycleName("retry-" + attempt).withOutputPath("output").withMutationPath("mutations/original");
            assertThat(collector.hasAnyVariant(context)).isTrue();
            var result = agent.mergeCompletedBranch(context);
            assertThat(result.merged()).isFalse();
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
        var tracker = new CycleMergeTracker();
        var classifier = com.walpro.autobuilder.build.TestBuildToolRegistry.classifier();
        var journal = JournalCandidateFixture.open(files);
        var collector = journal.collector(files);
        var processor = mock(MergeProcessor.class);
        var goals = mock(GoalFixture.class);
        var errors = mock(com.walpro.autobuilder.build.BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call ->
                com.walpro.autobuilder.build.BuildErrorClassifier.classify(call.getArgument(0)));
        var build = mock(com.walpro.autobuilder.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, com.walpro.autobuilder.build.TreeCompiler.unrecorded(build), mock(CompileFixInjector.class), fragmentation);
        var registrar = mock(MergeActionRegistrar.class);
        var agent = new IntegrationCoordinator(files, collector, processor, tracker, registrar, com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.build.TreeCompiler.unrecorded(build),
                new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goals), goalCommands, com.walpro.autobuilder.testsupport.Progression.of(goals), errors, files, classifier), rollback,
                probe, errors, fragmentation, classifier);
        journal.wire(agent);

        String oldStore = "class BookStore {}";
        String oldRepo = "class BookRepository {}";
        String synthesis = "class BookStore { int combined = 3; }";
        files.writeFile("output/" + STORE_PATH, oldStore);
        files.writeFile("output/" + REPO_PATH, oldRepo);
        files.writeFile("output/settings.txt", "project setting");
        var deferred = writeAcceptedVariant(files, snapshots, journal, "cycle-deferred", "class BookStore { int first; }", List.of(REPO_PATH));
        var current = writeAcceptedVariant(files, snapshots, journal, "cycle-current", "class BookStore { int second; }", List.of());

        when(processor.synthesize(eq(STORE_PATH), eq(oldStore), anyList(), eq(true), any())).thenAnswer(call -> {
            List<FileVariant> variants = call.getArgument(2);
            assertThat(variants).extracting(FileVariant::originCycleId).containsExactlyInAnyOrder(deferred.cycleName(), current.cycleName());
            return MergeResult.asMerged(oldStore, synthesis, Set.of(deferred.cycleName(), current.cycleName()));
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
                assertThat(collector.journalCandidates(context)).containsKey(deferred.cycleName());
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
        if (gate == Gate.PASS) {
            assertThat(files.readFile("output/" + STORE_PATH)).isEqualTo(synthesis);
            assertThat(tempDir.resolve("output/" + REPO_PATH)).doesNotExist();
            verify(processor).recordMerge(eq(STORE_PATH), eq("cycle-current"), any());
            var verified = readMergeRecord("merge-verified-", MergeRecorder.VerifiedInputs.class);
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
        var manifest = readMergeRecord("merge-manifest-", MergeRecorder.Manifest.class);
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
                                                   JournalCandidateFixture journal, String cycle, String source,
                                                   List<String> deletions) throws IOException {
        files.writeFile("mutations/" + cycle + "/" + STORE_PATH, source);
        var context = CycleContextData.builder().cycleName(cycle).outputPath("output").currentSubGoalId("goal-1")
                .currentSubGoalDescription("Unify the store")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .evolutionOutcome(new EvolutionOutcome(List.of(new FileMutation(STORE_PATH, source)), deletions, "proposal", ""))
                .build();
        snapshots.writeMutationMeta(context);
        journal.accept(cycle, Map.of(STORE_PATH, source), Set.copyOf(deletions));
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
        var journal = JournalCandidateFixture.open(files);
        journal.accept(origin, Map.of(), Set.of(REPO_PATH));
        var classifier = com.walpro.autobuilder.build.TestBuildToolRegistry.classifier();
        var collector = journal.collector(files);
        var build = mock(com.walpro.autobuilder.build.BuildExecutor.class);
        when(build.isEnabled()).thenReturn(true);
        when(build.executeIn(anyString(), anyString(), isNull())).thenAnswer(call -> {
            var tree = Path.of(call.getArgument(0, String.class));
            assertThat(tree.resolve(REPO_PATH)).doesNotExist();
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).exists();
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", call.getArgument(1));
        });
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, com.walpro.autobuilder.build.TreeCompiler.unrecorded(build), mock(CompileFixInjector.class), fragmentation);
        var processor = mock(MergeProcessor.class);
        var goals = mock(GoalFixture.class);
        var errors = mock(com.walpro.autobuilder.build.BuildErrorClassifierAgent.class);
        var agent = new IntegrationCoordinator(files, collector, processor, new CycleMergeTracker(),
                mock(MergeActionRegistrar.class), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.build.TreeCompiler.unrecorded(build),
                new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goals), goalCommands, com.walpro.autobuilder.testsupport.Progression.of(goals), errors, files, classifier), rollback,
                probe, errors, fragmentation, classifier);
        journal.wire(agent);
        var context = CycleContextData.builder().cycleName("cycle-publish").outputPath("output").currentSubGoalId("goal-1").build();

        assertThat(collector.hasAnyVariant(context)).isTrue();
        assertThat(agent.mergeCompletedBranch(context).merged()).isTrue();

        verify(build).executeIn(anyString(), eq("cycle-publish"), isNull());
        verify(processor, never()).synthesize(any(), any(), anyList(), anyBoolean(), any());
        assertThat(tempDir.resolve("output").resolve(REPO_PATH)).doesNotExist();
        assertThat(collector.hasAnyVariant(context)).isFalse();
        var manifest = readMergeRecord("merge-manifest-", MergeRecorder.Manifest.class);
        assertThat(manifest.contributions()).containsOnlyKeys(origin);
        assertThat(manifest.contributions().get(origin).writes()).isEmpty();
        assertThat(manifest.contributions().get(origin).deletions()).containsExactly(REPO_PATH);
    }
}
