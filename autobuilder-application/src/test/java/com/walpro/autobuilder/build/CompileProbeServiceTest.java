package com.walpro.autobuilder.build;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.adapter.CandidateRecords;
import com.walpro.autobuilder.adapter.EvaluationRecorder;
import com.walpro.autobuilder.adapter.RecordedCandidates;
import com.walpro.autobuilder.run.build.BuildErrorKind;
import com.walpro.autobuilder.build.inject.CompileFixInjector;
import com.walpro.autobuilder.build.inject.FixProposal;
import com.walpro.autobuilder.run.build.InjectorFixRecord;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
/**
 * The compile probe, in its disposable workspace. T1-EO: an accepted candidate's injector fixes are
 * staged into the {@code mutations/<cycleId>/} dir that actually holds the LLM mutations they
 * augment -- otherwise IntegrationCoordinator re-reads the LLM's pre-injector variant and clobbers the fix.
 */
class CompileProbeServiceTest {

    @TempDir Path tmp;

    private static final String MEMBER_CONTROLLER =
            "src/main/java/com/example/demo/controller/MemberController.java";

    private static final String LLM_CONTENT = """
            package com.example.demo.controller;
            public class MemberController {
                public List<String> all() { return null; }
            }
            """;

    private static final String INJECTED_CONTENT = """
            package com.example.demo.controller;
            import java.util.List;
            public class MemberController {
                public List<String> all() { return null; }
            }
            """;

    private FileService fileService;
    private BuildExecutor buildExecutor;
    private CompileFixInjector injector;
    private CompileProbeService probe;

    @BeforeEach
    void setUp() throws IOException {
        fileService = new FileService(tmp.toString(), new ObjectMapper());
        buildExecutor = mock(BuildExecutor.class);
        injector = mock(CompileFixInjector.class);
        // T4-BH: real PackageFragmentationCheck — these tests don't exercise fragmentation so it
        // just returns Optional.empty() against the tmp output tree (no pre-existing .java files
        // share the simple name of the test's MemberController write).
        PackageFragmentationCheck fragCheck = new PackageFragmentationCheck(fileService);
        probe = new CompileProbeService(fileService, new MergeRollbackService(), com.walpro.autobuilder.build.TreeCompiler.unrecorded(buildExecutor), injector, fragCheck);
        Files.createDirectories(tmp.resolve("output"));

        when(buildExecutor.isEnabled()).thenReturn(true);
        // First build (probe) fails on the missing symbol; second build (re-probe) clears.
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1L, "mvn", "probe"),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "probe"));

        InjectorFixRecord record = new InjectorFixRecord(
                "symbol-import:import-only", BuildErrorKind.CANNOT_FIND_SYMBOL, "List",
                List.of(MEMBER_CONTROLLER), "Added import java.util.List");
        FixProposal proposal = new FixProposal(
                List.of(new FileMutation(MEMBER_CONTROLLER, INJECTED_CONTENT)), record);
        when(injector.inject(any(), any())).thenReturn(Optional.of(proposal));
    }

    /** The workspace the last {@link #probeIn} used, open until the test ends so its tree can be read. */
    private CompileProbeWorkspace workspace;

    private CompileProbeService.ProbeResult probeIn(CycleContextData ctx, boolean allowInjection) throws IOException {
        workspace = probe.openWorkspace(ctx);
        return probe.probeInWorkspace(ctx, workspace, allowInjection);
    }

    private Path inTree(String path) {
        return workspace.directory().resolve(path);
    }

    @AfterEach
    void closeWorkspace() throws IOException {
        if (workspace != null) workspace.close();
    }

    private CycleContextData.CycleContextDataBuilder baseContext() {
        return CycleContextData.builder()
                .cycleName("cycle-current")
                .outputPath("output")
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT)),
                        List.of(), "llm", ""));
    }

    @Test
    void firstFailedBuildCarriesAnExactInputWitness_andLeavesTheProjectUnwritten() throws IOException {
        var candidates = new CandidateRecords(fileService);
        var observer = new EvaluationRecorder(fileService, candidates,
                new com.walpro.autobuilder.adapter.JournalAcceptance(
                        com.walpro.autobuilder.testsupport.PlannerJournals.kernelFor(fileService), id -> null));
        ReflectionTestUtils.setField(probe, "kernelEvaluationObserver", observer);
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);

        var context = baseContext().currentSubGoalId("goal").lastAttemptId("attempt")
                .projectDiff(new ProjectDiffResult(null, Map.of(MEMBER_CONTROLLER, LLM_CONTENT), Set.of()))
                .build();
        var id = RecordedCandidates.record(candidates, context).orElseThrow();

        var result = probeIn(context.withKernelCandidateObservationId(id), false);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isFalse();
        assertThat(result.kernelBuildCandidateId()).isEqualTo(id);
        assertThat(fileService.exists("output/" + MEMBER_CONTROLLER)).isFalse();
    }

    @Test
    void isolatedProbeAppliesInjectorFixesOnlyInTheDisposableTree() throws IOException {
        fileService.writeFile("output/" + MEMBER_CONTROLLER, "live original");
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);
        var context = baseContext().evolutionRanThisCycle(true).build();
        var workingTrees = new java.util.ArrayList<Path>();
        when(buildExecutor.executeIn(any(), any(), any())).thenAnswer(invocation -> {
            Path tree = Path.of(invocation.getArgument(0, String.class));
            workingTrees.add(tree);
            assertThat(tree).isNotEqualTo(tmp.resolve("output"));
            String staged = Files.readString(tree.resolve(MEMBER_CONTROLLER));
            assertThat(Files.readString(tmp.resolve("output").resolve(MEMBER_CONTROLLER))).isEqualTo("live original");
            if (workingTrees.size() == 1) {
                assertThat(staged).isEqualTo(LLM_CONTENT);
                return new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1, "mvn", "probe");
            }
            assertThat(staged).isEqualTo(INJECTED_CONTENT);
            return new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "mvn", "probe");
        });

        var result = probe.probeIsolated(context, true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(result.appliedFixes()).hasSize(1);
        assertThat(result.rollbackPoint()).isNull();
        assertThat(workingTrees).hasSize(2).allSatisfy(tree -> assertThat(tree).doesNotExist());
        assertThat(fileService.readFile("output/" + MEMBER_CONTROLLER)).isEqualTo("live original");
        assertThat(fileService.readFile("mutations/cycle-current/" + MEMBER_CONTROLLER)).isEqualTo(LLM_CONTENT);
    }

    @Test
    void deferredCompileFailureLeavesLiveOutputAndDeletesTheWorkspace() throws IOException {
        fileService.writeFile("output/removed.txt", "keep this in live output");
        var context = baseContext().evolutionOutcome(new EvolutionOutcome(
                List.of(new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT)), List.of("removed.txt"), "", "")).build();
        var workingTrees = new java.util.ArrayList<Path>();
        when(buildExecutor.executeIn(any(), any(), any())).thenAnswer(invocation -> {
            Path tree = Path.of(invocation.getArgument(0, String.class));
            workingTrees.add(tree);
            assertThat(tree.resolve("removed.txt")).doesNotExist();
            assertThat(tree.resolve(MEMBER_CONTROLLER)).exists();
            return new BuildOutcome(BuildResult.COMPILE_ERROR, "broken", 1, "mvn", "probe");
        });

        var result = probe.probeIsolated(context, false);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isFalse();
        assertThat(workingTrees).hasSize(1).allSatisfy(tree -> assertThat(tree).doesNotExist());
        assertThat(fileService.readFile("output/removed.txt")).isEqualTo("keep this in live output");
        assertThat(tmp.resolve("output").resolve(MEMBER_CONTROLLER)).doesNotExist();
    }

    /**
     * T5-N: the initial probe build and each inner-loop pass emit attempt-level
     * {@code build_fix_attempt} events with source, sequence, rule and duration.
     */
    @Test
    void probeAndInnerLoop_emitBuildFixAttemptEvents() throws IOException {
        com.walpro.autobuilder.platform.behaviour.BehaviourLogger behaviourLogger =
                mock(com.walpro.autobuilder.platform.behaviour.BehaviourLogger.class);
        probe.setBehaviourLogger(behaviourLogger);
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);

        CycleContextData ctx = baseContext().evolutionRanThisCycle(true).build();
        probeIn(ctx, true);

        verify(behaviourLogger).buildFixAttempt(eq("cycle-current"), eq("probe"), eq(0), eq(null),
                eq("CANNOT_FIND_SYMBOL"), eq(null), eq(List.of()), eq("COMPILE_ERROR"), org.mockito.ArgumentMatchers.anyLong());
        verify(behaviourLogger).buildFixAttempt(eq("cycle-current"), eq("inner-loop"), eq(1),
                eq("symbol-import:import-only"), eq("CANNOT_FIND_SYMBOL"), eq("List"),
                eq(List.of(MEMBER_CONTROLLER)), eq("COMPILE_OK"), org.mockito.ArgumentMatchers.anyLong());
    }

    /**
     * Evolution ran this cycle: the injector fix must land in the CURRENT cycle's mutation dir
     * even though {@code mutationPath} still points at the previous cycle (it is only refreshed
     * post-cycle by CyclePersistenceService).
     */
    @Test
    void injectorFix_stagedToCurrentCycle_whenMutationPathIsStale() throws IOException {
        // Simulate MutationApplier having written the LLM (pre-import) variant for this cycle.
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);

        CycleContextData ctx = baseContext()
                .evolutionRanThisCycle(true)
                .mutationPath("mutations/cycle-stale")   // stale — points at the previous cycle
                .build();

        CompileProbeService.ProbeResult result = probeIn(ctx, true);
        probe.stageAcceptedRepairs(ctx, workspace, result.appliedFixes());

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(result.appliedFixes()).hasSize(1);

        // The current cycle's variant now carries the injector's import.
        assertThat(fileService.readString("mutations/cycle-current/" + MEMBER_CONTROLLER))
                .isEqualTo(INJECTED_CONTENT)
                .contains("import java.util.List;");
        // The stale dir must NOT have received the fix.
        assertThat(fileService.exists("mutations/cycle-stale/" + MEMBER_CONTROLLER)).isFalse();
    }

    /**
     * Evolution did NOT run this cycle: the mutation was carried over from a prior cycle whose
     * dir is referenced by {@code mutationPath} — the fix must co-locate there.
     */
    @Test
    void injectorFix_stagedToMutationPath_whenEvolutionDidNotRunThisCycle() throws IOException {
        fileService.writeFile("mutations/cycle-origin/" + MEMBER_CONTROLLER, LLM_CONTENT);

        CycleContextData ctx = baseContext()
                .evolutionRanThisCycle(false)
                .mutationPath("mutations/cycle-origin")
                .build();

        var result = probeIn(ctx, true);
        probe.stageAcceptedRepairs(ctx, workspace, result.appliedFixes());

        assertThat(fileService.readString("mutations/cycle-origin/" + MEMBER_CONTROLLER))
                .contains("import java.util.List;");
        assertThat(fileService.exists("mutations/cycle-current/" + MEMBER_CONTROLLER)).isFalse();
    }

    /**
     * Falls back to the current cycle dir when {@code mutationPath} is unset, rather than
     * dereferencing a null path.
     */
    @Test
    void injectorFix_stagedToCurrentCycle_whenMutationPathIsNull() throws IOException {
        CycleContextData ctx = baseContext()
                .evolutionRanThisCycle(false)
                .mutationPath(null)
                .build();

        var result = probeIn(ctx, true);
        probe.stageAcceptedRepairs(ctx, workspace, result.appliedFixes());

        assertThat(fileService.readString("mutations/cycle-current/" + MEMBER_CONTROLLER))
                .contains("import java.util.List;");
    }

    /**
     * T4-BH: probe-time package-fragmentation gate. A pre-existing {@code BookService.java}
     * under {@code com.example.demo} and a proposed second one under {@code com.example.demo.service}
     * must short-circuit the probe with {@link BuildResult#FRAGMENTATION_REJECTED} before any
     * file is written and before any build is run.
     */
    @Test
    void probe_T4BH_returnsFragmentationRejected_withoutWritingFiles_orInvokingBuild() throws IOException {
        // Existing flat BookService on disk.
        String existingPath = "src/main/java/com/example/demo/BookService.java";
        fileService.writeFile("output/" + existingPath,
                "package com.example.demo; public class BookService {}");

        // Proposed mutation: a *second* BookService in a sub-package.
        String fragmentingPath = "src/main/java/com/example/demo/service/BookService.java";
        String fragmentingContent =
                "package com.example.demo.service; public class BookService {}";

        CycleContextData ctx = CycleContextData.builder()
                .cycleName("cycle-frag")
                .outputPath("output")
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(fragmentingPath, fragmentingContent)),
                        List.of(), "frag-test", ""))
                .build();

        // Replace buildExecutor's prior stub with a sentinel so we can assert "never called".
        // The default isEnabled() = true is still in effect from setUp().
        org.mockito.Mockito.reset(buildExecutor);
        when(buildExecutor.isEnabled()).thenReturn(true);

        CompileProbeService.ProbeResult result = probeIn(ctx, true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.FRAGMENTATION_REJECTED);
        assertThat(result.outcome().stderrTail()).contains("BookService").contains("package fragmentation");
        assertThat(result.rollbackPoint()).isNull();
        // No file was written and no build invoked.
        assertThat(fileService.exists("output/" + fragmentingPath)).isFalse();
        org.mockito.Mockito.verify(buildExecutor, org.mockito.Mockito.never()).executeIn(any(), any(), any());
    }

    @Test
    void innerFixLoop_T4AN6_chainsSecondFix_andClearsBuild() throws IOException {
        // Two independent error classes: fix 1 removes the List error, build stays red on Foo;
        // fix 2 removes Foo and the build clears. One-shot behaviour would have stopped (and
        // failure-recorded fix 1) after the first re-probe.
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class Foo", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "p"));

        FixProposal first = new FixProposal(
                List.of(new FileMutation(MEMBER_CONTROLLER, INJECTED_CONTENT)),
                new InjectorFixRecord("symbol-import:import-only", BuildErrorKind.CANNOT_FIND_SYMBOL, "List",
                        List.of(MEMBER_CONTROLLER), "import List"));
        FixProposal second = new FixProposal(
                List.of(new FileMutation("src/main/java/com/example/demo/Foo.java", "class Foo {}")),
                new InjectorFixRecord("skeleton-service", BuildErrorKind.CANNOT_FIND_SYMBOL, "Foo",
                        List.of("src/main/java/com/example/demo/Foo.java"), "skeleton Foo"));
        when(injector.inject(org.mockito.ArgumentMatchers.contains("List"), any()))
                .thenReturn(Optional.of(first));
        when(injector.inject(org.mockito.ArgumentMatchers.contains("Foo"), any()))
                .thenReturn(Optional.of(second));

        CycleContextData ctx = baseContext().evolutionRanThisCycle(true).build();
        CompileProbeService.ProbeResult result = probeIn(ctx, true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(result.appliedFixes()).hasSize(2);
        // Both attempts recorded so any prior blacklists clear.
        org.mockito.Mockito.verify(injector).recordReProbeOutcome(
                org.mockito.ArgumentMatchers.eq(first), any(), any(), any(), any(), any());
        org.mockito.Mockito.verify(injector).recordReProbeOutcome(
                org.mockito.ArgumentMatchers.eq(second), any(), any(), any(), any(), any());
    }

    @Test
    void innerFixLoop_T3BV_chainStopsOnNoProgress() throws IOException {
        // T3-BV: no fixed pass ceiling — the chain stops because the fix's targeted diagnostic
        // ("List") persists in the re-probe stderr AND the error count did not shrink. One attempt.
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_ERROR, "symbol: class List", 1L, "mvn", "p"));

        CycleContextData ctx = baseContext().evolutionRanThisCycle(true).build();
        CompileProbeService.ProbeResult result = probeIn(ctx, true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isFalse();
        assertThat(result.appliedFixes()).hasSize(1);
        // The project itself was never written.
        assertThat(fileService.exists("output/" + MEMBER_CONTROLLER)).isFalse();
        // T1-HT: a chain that stops still red is not recorded on the T2-DY ledger -- the record was
        // made only on the retired live-tree path. Pinned here so the fix flips it deliberately.
        org.mockito.Mockito.verify(injector, org.mockito.Mockito.never()).recordReProbeOutcome(
                any(), any(), any(), any(), any(), any());
    }

    @Test
    void innerFixLoop_T3BV_tokenLessConfigFix_progressMeasuredByKindChange() throws IOException {
        // bootstrap-pom has no missing-symbol token, and turning "no POM" into ordinary compile
        // errors does not shrink the error count — progress is the failure *kind* changing.
        // Pre-fix the chain stopped after pass 1 here (observed 2026-06-11); now it continues
        // and the second pass clears the build.
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "The goal you specified requires a project to execute but there is no POM in this directory", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "/x/A.java:[1,1] cannot find symbol\n  symbol:   class Foo\n1 error", 1L, "mvn", "p"),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "p"));

        FixProposal pomFix = new FixProposal(
                List.of(new FileMutation("pom.xml", "<project/>")),
                new InjectorFixRecord("bootstrap-pom", BuildErrorKind.MISSING_POM, null, List.of("pom.xml"), "bootstrap pom"));
        FixProposal symbolFix = new FixProposal(
                List.of(new FileMutation("src/main/java/com/example/demo/Foo.java", "class Foo {}")),
                new InjectorFixRecord("skeleton-class", BuildErrorKind.CANNOT_FIND_SYMBOL, "Foo",
                        List.of("src/main/java/com/example/demo/Foo.java"), "skeleton Foo"));
        when(injector.inject(org.mockito.ArgumentMatchers.contains("no POM"), any()))
                .thenReturn(Optional.of(pomFix));
        when(injector.inject(org.mockito.ArgumentMatchers.contains("Foo"), any()))
                .thenReturn(Optional.of(symbolFix));

        CycleContextData ctx = baseContext().evolutionRanThisCycle(true).build();
        CompileProbeService.ProbeResult result = probeIn(ctx, true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(result.appliedFixes()).hasSize(2);
    }

    @Test
    void targetedDiagnosticGone_locationLinesAndMemberErrors_doNotCountAsPersisting() {
        // After a Loan skeleton lands, remaining errors mention Loan only in location lines and
        // member-access diagnostics — the class reference resolved; the diagnostic is gone.
        String memberErrorsOnly = """
                /x/LoanService.java:[9,21] cannot find symbol
                  symbol:   method getBookId()
                  location: class com.example.demo.Loan
                /x/LoanController.java:[14,8] cannot find symbol
                  symbol:   method setReturned(boolean)
                  location: variable loan of type com.example.demo.Loan
                """;
        assertThat(CompileProbeService.targetedDiagnosticGone(memberErrorsOnly, "Loan")).isTrue();

        String classStillMissing = """
                /x/LoanService.java:[3,1] cannot find symbol
                  symbol:   class Loan
                """;
        assertThat(CompileProbeService.targetedDiagnosticGone(classStillMissing, "Loan")).isFalse();

        assertThat(CompileProbeService.targetedDiagnosticGone(
                "package javax.validation does not exist", "javax.validation")).isFalse();
        assertThat(CompileProbeService.targetedDiagnosticGone(
                "/x/A.java:[1,1] something unrelated", "javax.validation")).isTrue();
    }

    // ── T4-BN-3 scoped probe: test-touching mutations get a test-compile probe ──

    private static final String STAGED_TEST =
            "src/test/java/com/example/demo/controller/MemberControllerTest.java";

    private CycleContextData contextWithMutations(FileMutation... mutations) {
        return baseContext()
                .evolutionOutcome(new EvolutionOutcome(List.of(mutations), List.of(), "llm", ""))
                .evolutionRanThisCycle(true)
                .build();
    }

    @Test
    void testTouchingMutation_usesTestScopeCommand() throws IOException {
        when(buildExecutor.executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile")))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn test-compile", "p"));

        CompileProbeService.ProbeResult result = probeIn(contextWithMutations(
                new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT),
                new FileMutation(STAGED_TEST, "class MemberControllerTest {}")), true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        verify(buildExecutor).executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile"));
        org.mockito.Mockito.verify(buildExecutor, org.mockito.Mockito.never()).executeIn(any(), any(), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void mainOnlyMutation_keepsTheMainOnlyProbe() throws IOException {
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "p"));

        probeIn(contextWithMutations(new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT)), true);

        verify(buildExecutor).executeIn(any(), any(), org.mockito.ArgumentMatchers.isNull());
        org.mockito.Mockito.verify(buildExecutor, org.mockito.Mockito.never())
                .executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile"));
    }

    @Test
    void testOnlyMutation_breakingItsOwnStagedTest_isGatedNotSteered() throws IOException {
        // The staged test file itself fails test-compile: rejecting sacrifices no main work, and
        // steering would merge a born-broken test (the run-17 trap). Injector offers nothing →
        // rolled back like any main compile failure.
        when(buildExecutor.executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile")))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "/x/output/" + STAGED_TEST + ":[5,1] cannot find symbol", 1L, "mvn test-compile", "p"));
        when(injector.inject(any(), any())).thenReturn(Optional.empty());

        CompileProbeService.ProbeResult result = probeIn(contextWithMutations(
                new FileMutation(STAGED_TEST, "class MemberControllerTest { Broken b; }")), true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isFalse();
        assertThat(fileService.exists("output/" + STAGED_TEST)).isFalse();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void isolatedDependencyRepairLeavesTheWorkspaceOnlyAfterACompiledReprobe(boolean compiles) throws IOException {
        String pom = """
                <project>
                    <dependencies>
                        <dependency>
                            <groupId>org.springframework.boot</groupId>
                            <artifactId>spring-boot-starter-web</artifactId>
                        </dependency>
                    </dependencies>
                </project>
                """;
        fileService.writeFile("output/pom.xml", pom);
        var context = contextWithMutations(new FileMutation(STAGED_TEST, "class MemberControllerTest { Test t; }"))
                .withEvolutionRanThisCycle(true);
        var failure = new BuildOutcome(BuildResult.COMPILE_ERROR, "/x/output/" + STAGED_TEST + ":[5,1] cannot find symbol",
                1L, "mvn test-compile", "p");
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        when(buildExecutor.executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile"))).thenAnswer(call -> {
            var candidatePom = Files.readString(Path.of(call.getArgument(0, String.class)).resolve("pom.xml"));
            assertThat(fileService.readFile("output/pom.xml")).isEqualTo(pom);
            if (calls.getAndIncrement() == 0) {
                assertThat(candidatePom).isEqualTo(pom);
                return failure;
            }
            assertThat(candidatePom).contains("spring-boot-starter-test");
            return compiles ? new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn test-compile", "p") : failure;
        });
        when(injector.inject(any(), any())).thenReturn(Optional.empty());

        try (var workspace = probe.openWorkspace(context)) {
            var result = probe.probeInWorkspace(context, workspace, true);

            assertThat(calls.get()).isEqualTo(2);
            assertThat(fileService.readFile("output/pom.xml")).isEqualTo(pom);
            assertThat(fileService.exists("mutations/cycle-current/pom.xml")).isFalse();
            if (compiles) {
                assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
                assertThat(result.rollbackPoint().originalContents()).containsEntry("pom.xml", pom);
                assertThat(result.appliedFixes()).singleElement().satisfies(fix -> {
                    assertThat(fix.record().rule()).isEqualTo("test-dependency-steering");
                    assertThat(fix.mutations()).singleElement().satisfies(mutation -> assertThat(mutation.path()).isEqualTo("pom.xml"));
                });
                probe.stageAcceptedRepairs(context, workspace, result.appliedFixes());
                assertThat(fileService.readFile("mutations/cycle-current/pom.xml"))
                        .isEqualTo(Files.readString(workspace.directory().resolve("pom.xml")));
            } else {
                assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
                assertThat(result.appliedFixes()).isEmpty();
                assertThat(Files.readString(workspace.directory().resolve("pom.xml"))).isEqualTo(pom);
            }
        }
    }

    @Test
    void mixedMutation_testOnlyFailure_keepsTheSteerPath() throws IOException {
        // Main work rides along: the T4-BN-2 steer keeps the whole mutation, test break becomes
        // a diagnostic — gating here would re-create the main-evolution freeze.
        when(buildExecutor.executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile")))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "/x/output/" + STAGED_TEST + ":[5,1] cannot find symbol", 1L, "mvn test-compile", "p"));

        CompileProbeService.ProbeResult result = probeIn(contextWithMutations(
                new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT),
                new FileMutation(STAGED_TEST, "class MemberControllerTest { Broken b; }")), true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isTrue();
        assertThat(inTree(MEMBER_CONTROLLER)).exists();
    }

    @Test
    void testOnlyMutation_failureInOtherTestSources_staysSteered() throws IOException {
        // The staged test compiles; a PRE-EXISTING test elsewhere is broken. Rejecting would
        // discard good staged work over someone else's break — the reverted blanket gate's
        // exact unfairness.
        when(buildExecutor.executeIn(any(), any(), org.mockito.ArgumentMatchers.eq("mvn test-compile")))
                .thenReturn(new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "/x/output/src/test/java/com/example/demo/OtherTest.java:[5,1] cannot find symbol",
                        1L, "mvn test-compile", "p"));

        CompileProbeService.ProbeResult result = probeIn(contextWithMutations(
                new FileMutation(STAGED_TEST, "class MemberControllerTest {}")), true);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(result.filesOnDisk()).isTrue();
        assertThat(inTree(STAGED_TEST)).exists();
    }

    @Test
    void distinctErrorCount_prefersReportedTotal_thenDiagnosticLines() {
        assertThat(CompileProbeService.distinctErrorCount(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "[ERROR] x\n[INFO] 6 errors\n", 1L, "mvn", "p")))
                .isEqualTo(6);
        assertThat(CompileProbeService.distinctErrorCount(
                new BuildOutcome(BuildResult.COMPILE_ERROR,
                        "/a/B.java:[3,1] cannot find symbol\n/a/B.java:[9,2] incompatible types\n", 1L, "mvn", "p")))
                .isEqualTo(2);
        assertThat(CompileProbeService.distinctErrorCount(
                new BuildOutcome(BuildResult.COMPILE_ERROR, "opaque failure", 1L, "mvn", "p")))
                .isEqualTo(1);
        assertThat(CompileProbeService.distinctErrorCount(
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "p")))
                .isEqualTo(0);
    }

    /**
     * A delete directive is part of the candidate. Until 2026-09-14 the probe staged only the
     * written files, so a mutation that removed one of two parallel stores was compiled with both
     * present — and the tree the heuristics then judged still held the one it had deleted.
     */
    @Test
    void aDeleteDirectiveIsStagedForTheProbe_andTheProjectKeepsTheFile() throws IOException {
        String repo = "src/main/java/com/example/demo/BookRepository.java";
        Files.createDirectories(tmp.resolve("output/src/main/java/com/example/demo"));
        Files.writeString(tmp.resolve("output/" + repo), "class BookRepository {}");
        java.util.List<Boolean> presentDuringBuild = new java.util.ArrayList<>();
        when(buildExecutor.executeIn(any(), any(), any())).thenAnswer(inv -> {
            presentDuringBuild.add(Files.exists(Path.of(inv.getArgument(0, String.class)).resolve(repo)));
            return new BuildOutcome(BuildResult.COMPILE_ERROR, "unrelated: class Foo", 1L, "mvn", "probe");
        });
        when(injector.inject(any(), any())).thenReturn(Optional.empty());
        CycleContextData ctx = baseContext()
                .evolutionOutcome(new EvolutionOutcome(
                        List.of(new FileMutation(MEMBER_CONTROLLER, LLM_CONTENT)), List.of(repo), "llm", ""))
                .build();

        CompileProbeService.ProbeResult result = probeIn(ctx, false);

        assertThat(presentDuringBuild).as("the compiler saw the tree the mutation describes").containsExactly(false);
        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(tmp.resolve("output/" + repo)).as("the project itself is never written").exists();
        assertThat(Files.readString(tmp.resolve("output/" + repo))).isEqualTo("class BookRepository {}");
    }

    @Test
    void aDeleteOnlyMutationIsStillProbed() throws IOException {
        String repo = "src/main/java/com/example/demo/BookRepository.java";
        Files.createDirectories(tmp.resolve("output/src/main/java/com/example/demo"));
        Files.writeString(tmp.resolve("output/" + repo), "class BookRepository {}");
        when(buildExecutor.executeIn(any(), any(), any())).thenReturn(
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1L, "mvn", "probe"));
        CycleContextData ctx = baseContext()
                .evolutionOutcome(new EvolutionOutcome(List.of(), List.of(repo), "llm", ""))
                .build();

        CompileProbeService.ProbeResult result = probeIn(ctx, false);

        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_OK);
        assertThat(inTree(repo)).as("COMPILE_OK leaves the candidate in the probe's tree, deletion included").doesNotExist();
        assertThat(tmp.resolve("output/" + repo)).exists();
        assertThat(result.rollbackPoint()).isNotNull();
        assertThat(result.rollbackPoint().originalContents()).containsKey(repo);
    }


    /**
     * T4-CQ: an injector fix that would write a path the operator protected is not made. Found on
     * the first adopted project, where the injector created an empty class under a source tree the
     * specification said not to touch, to satisfy a test's wrong reference.
     */
    @Test
    void injectorFix_isNotMade_whenItWouldWriteAProtectedPath() throws IOException {
        String stub = "src/main/java/com/example/demo/Stub.java";
        fileService.writeFile(ProtectedPaths.PATH, stub + "\n");
        ReflectionTestUtils.setField(probe, "protectedPaths", new ProtectedPaths(fileService));
        FixProposal creatingStub = new FixProposal(
                List.of(new FileMutation(stub, "package com.example.demo; class Stub {}")),
                new InjectorFixRecord("symbol-skeleton", BuildErrorKind.CANNOT_FIND_SYMBOL, "Stub",
                        List.of(stub), "Created Stub"));
        when(injector.inject(any(), any())).thenReturn(Optional.of(creatingStub));
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);

        CompileProbeService.ProbeResult result = probeIn(baseContext().evolutionRanThisCycle(true).build(), true);

        assertThat(result.appliedFixes()).isEmpty();
        assertThat(result.outcome().result()).isEqualTo(BuildResult.COMPILE_ERROR);
        assertThat(fileService.exists("output/" + stub)).isFalse();
    }

    /**
     * T4-CQ, field78 (rule-extraction, 2026-10-18): the import a corrected candidate needed was proposed for four
     * files, one of them the protected specification test, and the whole fix was dropped. The protected file is left
     * out; the rest of the fix is made.
     */
    @Test
    void injectorFix_leavesOutOnlyTheProtectedFile_andMakesTheRest() throws IOException {
        String spec = "src/test/java/com/example/demo/SpecTest.java";
        String service = "src/main/java/com/example/demo/ColdRead.java";
        fileService.writeFile(ProtectedPaths.PATH, "src/test/**\n");
        ReflectionTestUtils.setField(probe, "protectedPaths", new ProtectedPaths(fileService));
        fileService.writeFile("output/" + spec, "package com.example.demo; class SpecTest {}");
        FixProposal importing = new FixProposal(
                List.of(new FileMutation(spec, "package com.example.demo; import x.Endpoint; class SpecTest {}"),
                        new FileMutation(service, "package com.example.demo; import x.Endpoint; class ColdRead {}")),
                new InjectorFixRecord("symbol-import:local", BuildErrorKind.CANNOT_FIND_SYMBOL, "Endpoint",
                        List.of(spec, service), "added import x.Endpoint to 2 file(s)"));
        when(injector.inject(any(), any())).thenReturn(Optional.of(importing), Optional.empty());
        fileService.writeFile("mutations/cycle-current/" + MEMBER_CONTROLLER, LLM_CONTENT);

        CompileProbeService.ProbeResult result = probeIn(baseContext().evolutionRanThisCycle(true).build(), true);

        assertThat(result.appliedFixes()).hasSize(1);
        assertThat(result.appliedFixes().get(0).mutations()).extracting(FileMutation::path).containsExactly(service);
        assertThat(fileService.readString("output/" + spec)).isEqualTo("package com.example.demo; class SpecTest {}");
    }
}
