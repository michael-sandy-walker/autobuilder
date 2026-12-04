package com.walpro.autobuilder.agent.merge;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.merge.model.FileVariant;
import com.walpro.autobuilder.analysis.structure.WiringFactsAnalyzer;
import com.walpro.autobuilder.capability.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.BuildErrorClassifier;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.core.service.merge.MergeResult;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.model.MergeTrace;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * T1-FX: the registration repair must fire in the SAME cycle as the merge that introduces the
 * defect — driven through the real merge path, on a real filesystem.
 *
 * <p>WHY THIS EXISTS RATHER THAN A FIELD RUN. The property is deterministic ("does the hook's
 * disk read see what this merge just wrote?"), but the defect only appears in the field when a
 * model happens to generate it — 4 runs in 16. A 60-minute run bought a NO-OPPORTUNITY on
 * 2026-09-01. The three field-only risks are separately retired: the analyzer is
 * {@code @Autowired(required=false)} but demonstrably non-null (T3-CA fired in run
 * 2026-08-31_19-50-35), and the {@code outputPath} to disk-read resolution is field-proven by the
 * sibling relocation hook, which makes the identical call and moved a class in run
 * 2026-09-01_01-47-47.
 *
 * <p>Fidelity that the mocked unit test could not have: a REAL {@link FileService} over a real
 * directory, the real {@code mergeCompletedBranch} entry point writing the files, and an ABSOLUTE
 * {@code outputPath} exactly as {@code CycleContextCoordinator} builds it in production.
 */
class MergeAgentRegistrationRepairMergePathTest {

    @TempDir
    Path tempDir;

    private static final String PLAIN_BOOK_REPOSITORY = """
            package com.example.library.domain.repository;

            public class BookRepository {
                public void save(Object b) {}
            }
            """;

    private static final String MEMBER_REPOSITORY = """
            package com.example.library.domain.repository;

            import org.springframework.stereotype.Repository;

            @Repository
            public class MemberRepository {
            }
            """;

    private static final String LOAN_REPOSITORY = """
            package com.example.library.domain.repository;

            import org.springframework.stereotype.Repository;

            @Repository
            public class LoanRepository {
            }
            """;

    private static final String CONTROLLER = """
            package com.example.library.web;

            import org.springframework.stereotype.Controller;
            import com.example.library.domain.repository.BookRepository;

            @Controller
            public class BookController {
                private final BookRepository books;
                public BookController(BookRepository books) { this.books = books; }
            }
            """;

    private static final String REPO_PATH =
            "src/main/java/com/example/library/domain/repository/BookRepository.java";

    enum MergeMode { LEGACY, STAGED, STAGED_REPAIR_FAILS, STAGED_REPAIR_CHANGES_BUILD_INPUT, JOURNAL_REQUIRED }

    @ParameterizedTest
    @EnumSource(MergeMode.class)
    void theTypeThisMergeIntroducesIsRegisteredBeforeTheMergeReturns(MergeMode mode) throws Exception {
        ObjectMapper om = new ObjectMapper().findAndRegisterModules();
        FileService fileService = new FileService(tempDir.toString(), om);
        fileService.ensureDefaultFolders();

        MutationSnapshotService snapshotService = new MutationSnapshotService(fileService, om);
        FileVariantCollector collector = new FileVariantCollector(
                fileService, snapshotService,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        CycleMergeTracker tracker = new CycleMergeTracker(fileService, snapshotService);

        MergeProcessor mergeProcessor = mock(MergeProcessor.class);
        MergeActionRegistrar registrar = mock(MergeActionRegistrar.class);
        GoalPlannerService goalPlannerService = mock(GoalPlannerService.class);
        com.walpro.autobuilder.core.build.BuildErrorClassifierAgent classifierAgent =
                mock(com.walpro.autobuilder.core.build.BuildErrorClassifierAgent.class);
        when(classifierAgent.classify(anyString())).thenAnswer(call -> BuildErrorClassifier.classify(call.getArgument(0)));

        // The post-merge gate must report COMPILE_OK: that is the branch the repair hangs off,
        // and it is the honest state here — an unregistered injected type compiles perfectly.
        com.walpro.autobuilder.core.build.BuildExecutor buildExecutor =
                mock(com.walpro.autobuilder.core.build.BuildExecutor.class);
        when(buildExecutor.isEnabled()).thenReturn(true);
        when(buildExecutor.execute(any(), anyString())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", "cycle-merge"));
        String currentCycle = mode == MergeMode.LEGACY ? "cycle-merge" : "cycle-a";
        when(buildExecutor.executeIn(anyString(), eq(currentCycle), isNull())).thenAnswer(call -> {
            var tree = Path.of(call.getArgument(0, String.class));
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).doesNotExist();
            assertThat(Files.readString(tree.resolve(REPO_PATH))).isEqualTo(PLAIN_BOOK_REPOSITORY);
            Files.createDirectories(tree.resolve("target/classes"));
            Files.writeString(tree.resolve("target/classes/stale.class"), "previous build");
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", currentCycle);
        });
        when(buildExecutor.executeIn(anyString(), eq(currentCycle + "-merge-repair"), isNull())).thenAnswer(call -> {
            var tree = Path.of(call.getArgument(0, String.class));
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).doesNotExist();
            assertThat(tree.resolve("target/classes/stale.class")).doesNotExist();
            assertThat(Files.readString(tree.resolve(REPO_PATH))).contains("@Repository\npublic class BookRepository");
            if (mode == MergeMode.STAGED_REPAIR_CHANGES_BUILD_INPUT) {
                Files.writeString(tree.resolve("unexpected-input.txt"), "generated outside target");
            }
            return mode == MergeMode.STAGED_REPAIR_FAILS
                    ? new BuildOutcome(BuildResult.COMPILE_ERROR, "cannot find symbol Repository", 10L,
                            "compile", currentCycle + "-merge-repair")
                    : new BuildOutcome(BuildResult.COMPILE_OK, "", 10L, "compile", currentCycle + "-merge-repair");
        });

        BlockerSubgoalInjector injector = new BlockerSubgoalInjector(
                goalPlannerService, classifierAgent, fileService,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());

        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(fileService);
        var probe = new CompileProbeService(fileService, rollback, buildExecutor, mock(CompileFixInjector.class),
                fragmentation, new TestDependencyEnsurer(fileService));
        MergeAgent agent = new MergeAgent(
                fileService, collector, mergeProcessor, tracker, registrar, goalPlannerService,
                buildExecutor, injector, rollback, snapshotService, probe, classifierAgent, fragmentation,
                com.walpro.autobuilder.core.build.TestBuildToolRegistry.classifier());
        if (mode != MergeMode.LEGACY) {
            ReflectionTestUtils.setField(agent, "stageMerges", true);
            ReflectionTestUtils.setField(agent, "kernelMergeObserver",
                    new LegacyMergeObserver(fileService, new LegacyCandidateObserver(fileService)));
        }
        if (mode == MergeMode.JOURNAL_REQUIRED) {
            ReflectionTestUtils.setField(collector, "requireJournalVerdicts", true);
        }
        // T4-DR: the repair now lives in its own home so the start-of-run pass can call it too.
        // Wired here with the REAL FileService, because what this test exists to prove is which
        // tree the repair reads -- mocking the read would mock the behaviour in question.
        var structuralTreeRepair = new com.walpro.autobuilder.core.build.StructuralTreeRepair(
                fileService, goalPlannerService);
        structuralTreeRepair.setWiringFactsAnalyzer(new WiringFactsAnalyzer());
        agent.setStructuralTreeRepair(structuralTreeRepair);

        // THIS merge is what creates the finding: the injection site and both annotated peers
        // arrive together with the plain type, exactly as they did at 18:51:20 in the run the
        // ticket was filed from.
        writeMutation(fileService, snapshotService, "cycle-a", REPO_PATH, PLAIN_BOOK_REPOSITORY);
        writeMutation(fileService, snapshotService, "cycle-a",
                "src/main/java/com/example/library/domain/repository/MemberRepository.java", MEMBER_REPOSITORY);
        writeMutation(fileService, snapshotService, "cycle-a",
                "src/main/java/com/example/library/domain/repository/LoanRepository.java", LOAN_REPOSITORY);
        writeMutation(fileService, snapshotService, "cycle-a",
                "src/main/java/com/example/library/web/BookController.java", CONTROLLER);

        when(mergeProcessor.process(anyString(), anyString(), anyList(), anyBoolean(), any()))
                .thenAnswer(inv -> {
                    List<FileVariant> variants = inv.getArgument(2);
                    FileVariant v = variants.get(0);
                    return MergeResult.asMerged("", v.content(), java.util.Set.of(v.originCycleId()));
                });
        when(mergeProcessor.synthesize(anyString(), anyString(), anyList(), anyBoolean(), any()))
                .thenAnswer(inv -> {
                    List<FileVariant> variants = inv.getArgument(2);
                    FileVariant variant = variants.getFirst();
                    return MergeResult.asMerged("", variant.content(), java.util.Set.of(variant.originCycleId()));
                });

        // outputPath as production builds it: the ABSOLUTE resolved path, not "output".
        String absoluteOutput = fileService.resolveSecurePath("output").toString();

        // The cycle-start snapshot is EMPTY — the merge is what introduces everything. If the
        // hook still detected on previousOutput it would find nothing and the assertion below
        // would fail, which is precisely the pre-fix behaviour.
        CycleContextData ctx = CycleContextData.builder()
                .cycleName(currentCycle)
                .outputPath(absoluteOutput)
                .currentSubGoalId("goal-1")
                .previousOutput(Map.of())
                .build()
                .withMergeTrace(new MergeTrace(new ArrayList<>(), new HashMap<>(), new HashMap<>()))
                .grantWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of(
                        "merge", 1.0, 0.0, "test"));

        var result = agent.mergeCompletedBranch(ctx);

        if (mode == MergeMode.JOURNAL_REQUIRED) {
            assertThat(result.merged()).isFalse();
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).doesNotExist();
            verify(buildExecutor, never()).executeIn(anyString(), eq(currentCycle), isNull());
            verify(mergeProcessor, never()).recordMerge(any(), any(), any());
            return;
        }

        if (mode != MergeMode.LEGACY) {
            verify(buildExecutor).executeIn(anyString(), eq(currentCycle + "-merge-repair"), isNull());
        }
        if (mode == MergeMode.STAGED_REPAIR_FAILS || mode == MergeMode.STAGED_REPAIR_CHANGES_BUILD_INPUT) {
            assertThat(result.merged()).isTrue();
            assertThat(result.rolledBackThisCycle()).isFalse();
            assertThat(tempDir.resolve("output").resolve(REPO_PATH)).hasContent(PLAIN_BOOK_REPOSITORY);
            assertThat(tempDir.resolve("output/unexpected-input.txt")).doesNotExist();
            verify(mergeProcessor).recordMerge(eq(REPO_PATH), eq(currentCycle), any());
            try (var evidence = Files.list(tempDir.resolve("meta/kernel-shadow"))) {
                var records = evidence.toList();
                assertThat(records).noneMatch(p -> p.getFileName().toString().startsWith("merge-repaired-"));
                var verified = records.stream().filter(p -> p.getFileName().toString().startsWith("merge-verified-"))
                        .findFirst().orElseThrow();
                var proof = KernelPersistenceJson.createMapper().readValue(verified.toFile(), LegacyMergeObserver.VerifiedInputs.class);
                assertThat(proof.build().cycleId()).isEqualTo(currentCycle);
                assertThat(proof.inputs()).containsEntry(REPO_PATH,
                        com.walpro.autobuilder.util.HashingUtils.hashSha256(PLAIN_BOOK_REPOSITORY));
            }
            return;
        }
        if (mode == MergeMode.STAGED) assertRecordedRepair();

        Path repoFile = fileService.resolveSecurePath("output/" + REPO_PATH);
        String merged = fileService.readStringResolved(repoFile);

        assertThat(merged)
                .as("the type introduced by THIS merge carries its peers' registration before the merge returns")
                .contains("@Repository")
                .contains("import org.springframework.stereotype.Repository;");
        assertThat(merged.indexOf("@Repository\npublic class BookRepository"))
                .as("annotation sits on the declaration, not adrift above a blank line")
                .isGreaterThan(0);
    }

    private void assertRecordedRepair() throws Exception {
        var directory = tempDir.resolve("meta/kernel-shadow");
        var mapper = KernelPersistenceJson.createMapper();
        LegacyMergeObserver.Repaired repaired;
        try (var files = Files.list(directory)) {
            var path = files.filter(p -> p.getFileName().toString().startsWith("merge-repaired-"))
                    .findFirst().orElseThrow();
            repaired = mapper.readValue(path.toFile(), LegacyMergeObserver.Repaired.class);
        }
        var staged = mapper.readValue(directory.resolve("merge-staged-" + repaired.stagedId() + ".json").toFile(),
                LegacyMergeObserver.Staged.class);
        var creation = staged.synthesizedChanges().orElseThrow().changes().stream()
                .map(ArtifactCreation.class::cast).filter(change -> change.artifact().name().equals(REPO_PATH))
                .findFirst().orElseThrow();
        assertThat(repaired.repairs().orElseThrow().changes()).singleElement().isInstanceOfSatisfying(
                ArtifactModification.class, edit -> assertThat(edit.base()).isEqualTo(creation.candidate().reference()));
        var finalCreation = repaired.finalChanges().orElseThrow().changes().stream()
                .map(ArtifactCreation.class::cast).filter(change -> change.artifact().name().equals(REPO_PATH))
                .findFirst().orElseThrow();
        assertThat(finalCreation.candidate().content()).isNotEqualTo(creation.candidate().content());
    }

    private static void writeMutation(FileService fileService, MutationSnapshotService snapshotService,
                                      String cycleId, String relPath, String content) throws Exception {
        Path file = fileService.resolveSecurePath("mutations/" + cycleId + "/" + relPath);
        fileService.writeFileResolved(file, content);
        CycleContextData meta = CycleContextData.builder()
                .cycleName(cycleId)
                .outputPath("output")
                .currentSubGoalId("goal-1")
                .currentSubGoalDescription("Introduce the repository layer")
                .mutationState(MutationAcceptanceState.ACCEPTED)
                .merged(false)
                .build();
        snapshotService.writeMutationMeta(meta);
    }
}
