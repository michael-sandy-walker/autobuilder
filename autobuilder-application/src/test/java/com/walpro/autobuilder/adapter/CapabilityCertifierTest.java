package com.walpro.autobuilder.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityStatus;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.port.BuildTool;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import com.walpro.autobuilder.testsupport.ProviderJarFixture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-MO: the certifier decides by itself, on the project's recorded tasks, against the built-in's outcome on the same
 * tasks. A real journal, real recorded tasks and evaluations, real provider jars; only the build is a stand-in.
 */
class CapabilityCertifierTest {

    @TempDir
    Path directory;

    private FileService files;
    private JournalCandidateFixture journal;
    private JournalCandidateCapabilities capabilities;
    private CapabilityExecutionProperties config;
    private final List<String> built = new ArrayList<>();
    /** How the candidate's answers build; {@link #builtInBuilds} the built-in's. */
    private BuildResult builds = BuildResult.COMPILE_OK;
    private BuildResult builtInBuilds = BuildResult.COMPILE_OK;
    /** The one task (cycle) on which the candidate's answer does not compile, if any. */
    private String failsOn;
    /** How the evaluator judges the candidate's answers; {@link #builtInJudged} the built-in's. */
    private com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance judged =
            com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.ACCEPTED;
    private com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance builtInJudged =
            com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.ACCEPTED;
    private final List<String> shown = new ArrayList<>();

    @BeforeEach
    void setUp() throws IOException {
        files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        journal = JournalCandidateFixture.open(files);
        journal.accept("cycle-0", Map.of("Ledger.txt", "opened"));
        var folder = directory.resolve("capabilities");
        ProviderJarFixture.build(folder, "ledger.jar", "LedgerProvider", "fixture", "ledger-writer", "from the jar", "", null);
        ProviderJarFixture.build(folder, "same.jar", "SameProvider", "fixture", "same-writer", "baseline", "", null);
        ProviderJarFixture.build(folder, "outside.jar", "OutsideProvider", "fixture", "outside-writer", "Other.txt",
                "elsewhere", "", null);
        config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("fixture:ledger-writer@1", List.of("Ledger.txt"),
                "fixture:same-writer@1", List.of("Ledger.txt"),
                "fixture:outside-writer@1", List.of("Ledger.txt")));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", journal.kernel());
        capabilities = new JournalCandidateCapabilities(journal.kernel(), observations, config, List.of(), null,
                new ProviderJars(folder));
    }

    /** Three tasks the built-in compiled two of. */
    private void recordTasks() throws IOException {
        var outcomes = List.of(BuildResult.COMPILE_OK, BuildResult.COMPILE_ERROR, BuildResult.COMPILE_OK);
        for (int i = 1; i <= outcomes.size(); i++) {
            String cycle = "cycle-" + i;
            new CandidateTasks(journal.kernel()).record(new CandidateTasks.Task(cycle, "root", "Keep a ledger",
                    List.of("Ledger.txt holds the balance"), List.of(new CandidateCapability.Section("Rejected", "why")),
                    false, false, journal.kernel().committedRevision(), Instant.now().plusMillis(i)));
            journal.accept(cycle, Map.of("Ledger.txt", "built-in " + i), Set.of(), outcomes.get(i - 1));
        }
    }

    private CapabilityCertifier certifier() {
        BuildTool tool = new BuildTool() {
            @Override
            public java.time.Duration longestBuild() {
                return java.time.Duration.ofSeconds(1);
            }

            public boolean isEnabled() {
                return true;
            }

            public BuildOutcome executeIn(String tree, String cycleId, String command) {
                String ledger;
                try {
                    ledger = Files.readString(Path.of(tree, "Ledger.txt"));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                built.add(ledger);
                var result = BUILT_IN_ANSWER.equals(ledger) ? builtInBuilds
                        : cycleId.equals("certification-" + failsOn) ? BuildResult.COMPILE_ERROR : builds;
                return new BuildOutcome(result, "", 1, "compile", cycleId);
            }
        };
        var evaluator = new com.walpro.autobuilder.capability.api.EvaluationCapability() {
            public com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor descriptor() {
                return new com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor(new CapabilityReference(
                        new com.walpro.autobuilder.kernel.domain.capability.CapabilityId("test", "evaluator"),
                        new com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion("1")), "Stand-in evaluator",
                        Set.of(new com.walpro.autobuilder.kernel.domain.capability.CapabilityType("autobuilder", "evaluation", 1)),
                        Set.of(), Set.of(CONTRACT), Set.of());
            }

            public com.walpro.autobuilder.kernel.domain.capability.CapabilityResult<Answer> execute(
                    Request request, com.walpro.autobuilder.capability.api.ExecutionContext context) {
                var prompt = com.walpro.autobuilder.agent.evaluation.EvaluationHost.prompt(request.evidence());
                shown.add(prompt);
                var verdict = prompt.contains(BUILT_IN_ANSWER) ? builtInJudged : judged;
                return new com.walpro.autobuilder.kernel.domain.capability.CapabilityResult.Success<>(new Assessment(0.9, verdict,
                        Progress.PROGRESSING, "judged", null, List.of(), null), List.of(), Map.of());
            }
        };
        var diffConfig = new com.walpro.autobuilder.settings.DiffConfigProperties();
        diffConfig.setExcludeFolders(List.of("target"));
        diffConfig.setExcludeFiles(List.of());
        var diffs = new com.walpro.autobuilder.analysis.diff.ProjectDiffService(files,
                new com.walpro.autobuilder.analysis.diff.DiffService(files, diffConfig));
        var host = new com.walpro.autobuilder.agent.evaluation.EvaluationHost(evaluator, com.walpro.autobuilder.port.CapabilityRunner.unrecorded());
        ReflectionTestUtils.setField(host, "fileContentMaxLines", 40000);
        return new CapabilityCertifier(journal.kernel(), capabilities, new Installed("test", "built-in", "Ledger.txt",
                BUILT_IN_ANSWER), tool, host, diffs);
    }

    private CapabilityReference proposed(String jar) throws IOException {
        var proposal = capabilities.proposeJar(jar, "operator").getFirst();
        assertThat(proposal.refused()).isEmpty();
        return proposal.reference();
    }

    @Test
    @DisplayName("a provider that does at least as well as the built-in on the recorded tasks is certified by the certifier")
    void aProviderAsGoodAsTheBuiltInIsCertified() throws IOException {
        recordTasks();
        var reference = proposed("ledger.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).as(report.reason()).isTrue();
        assertThat(report.tasks()).hasSize(3).allSatisfy(task -> assertThat(task.candidate().answer()).isEqualTo("changes"));
        assertThat(report.compiled()).isEqualTo(3);
        assertThat(report.accepted()).isEqualTo(3);
        assertThat(report.builtInAccepted()).as("the built-in replayed on the same tasks").isEqualTo(3);
        assertThat(report.recordedAccepted()).as("what the run recorded, kept as context").isEqualTo(2);
        assertThat(built).as("each answer built in a scratch copy of the task's files")
                .containsOnly("from the jar", BUILT_IN_ANSWER).hasSize(6);
        assertThat(shown).as("the loop's evaluator is shown each answer, the built-in's too").hasSize(6)
                .allSatisfy(prompt -> assertThat(prompt).contains("Ledger.txt holds the balance")
                        .contains("Updated Files: [Ledger.txt]"))
                .filteredOn(prompt -> prompt.contains("from the jar")).hasSize(3);
        assertThat(directory.resolve(CapabilityCertifier.SCRATCH)).as("scratch trees removed")
                .satisfiesAnyOf(path -> assertThat(path).doesNotExist(), path -> assertThat(path).isEmptyDirectory());
        assertThat(files.readString("output/Ledger.txt")).as("the live tree untouched").isEqualTo("baseline");
        var registered = capabilities.registered(reference).orElseThrow();
        assertThat(registered.status()).isEqualTo(CapabilityStatus.CERTIFIED);
        var certificate = registered.certification().orElseThrow();
        assertThat(certificate.certifiedBy()).isNotEqualTo(registered.registeredBy());
        var state = journal.kernel().view().state();
        assertThat(state.actors().get(certificate.certifiedBy()).displayName()).isEqualTo("Capability certifier");
        var evidence = state.evidence().values().stream()
                .filter(recorded -> recorded.type().equals(CapabilityCommandHandlers.CERTIFICATION_REPORT)).findFirst().orElseThrow();
        try (var bytes = journal.kernel().contentStore().retrieve(evidence.payload())) {
            var stored = KernelPersistenceJson.createMapper().readValue(bytes.readAllBytes(), CapabilityCertifier.Report.class);
            assertThat(stored.tasks()).hasSize(3);
        }
        assertThat(registered.eligibleAt(Instant.now())).as("certified is not promoted: the user promotes").isFalse();
    }

    @Test
    @DisplayName("a provider whose answers compile less often than the built-in's is not certified, and the refusal is recorded")
    void aWorseProviderIsRefused() throws IOException {
        recordTasks();
        var reference = proposed("ledger.jar");
        builds = BuildResult.COMPILE_ERROR;

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("accepted none of its answers on 3 tasks");
        assertThat(shown).as("an answer that does not compile is not evaluated")
                .noneMatch(prompt -> prompt.contains("from the jar"));
        assertThat(capabilities.registered(reference).orElseThrow().status()).isEqualTo(CapabilityStatus.REGISTERED);
        assertThat(journal.kernel().view().state().evidence().values())
                .anyMatch(recorded -> recorded.type().equals(CapabilityCertifier.REFUSAL));
    }

    @Test
    @DisplayName("answers that compile but the evaluator rejects are not certified")
    void answersTheEvaluatorRejectsAreRefused() throws IOException {
        recordTasks();
        var reference = proposed("ledger.jar");
        judged = com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.REJECTED;

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.compiled()).isEqualTo(3);
        assertThat(report.reason()).contains("accepted none of its answers on 3 tasks");
    }

    @Test
    @DisplayName("the bar is the built-in replayed on the same tasks, not what the run recorded for it")
    void theBarIsTheBuiltInReplayed_notItsRecordedVerdicts() throws IOException {
        recordTasks();
        var reference = proposed("ledger.jar");
        failsOn = "cycle-2";

        var behind = certifier().certify(reference, 5);

        assertThat(behind.accepted()).isEqualTo(2);
        assertThat(behind.recordedAccepted()).as("as often as the run's verdicts").isEqualTo(2);
        assertThat(behind.certified()).as("but behind the built-in replayed").isFalse();
        assertThat(behind.reason()).contains("on 2 of 3 tasks, the built-in's replayed on the same tasks on 3");

        builtInBuilds = BuildResult.COMPILE_ERROR;
        failsOn = null;
        builds = BuildResult.COMPILE_OK;
        var ahead = certifier().certify(reference, 5);

        assertThat(ahead.builtInAccepted()).isZero();
        assertThat(ahead.certified()).as(ahead.reason()).isTrue();
    }

    @Test
    @DisplayName("no accepted answer is no certificate, even when the built-in replayed has none either")
    void nothingAcceptedIsNotCertified() throws IOException {
        recordTasks();
        var reference = proposed("ledger.jar");
        judged = com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.REJECTED;
        builtInJudged = com.walpro.autobuilder.capability.api.EvaluationCapability.Acceptance.REJECTED;

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("accepted none of its answers");
    }

    @Test
    @DisplayName("a provider that writes outside its scope is not certified, and nothing of it is built")
    void aProviderWritingOutsideItsScopeIsRefused() throws IOException {
        recordTasks();
        var reference = proposed("outside.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("wrote outside the provider's scope");
        assertThat(report.tasks()).allSatisfy(task -> {
            assertThat(task.candidate().outOfScope()).containsExactly("Other.txt");
            assertThat(task.builtIn()).as("the built-in is not asked once a hard check failed").isNull();
        });
        assertThat(built).isEmpty();
    }

    @Test
    @DisplayName("an answer that leaves the files as they were is not built and does not count")
    void anAnswerThatChangesNothingDoesNotCount() throws IOException {
        recordTasks();
        // Writes the file as every task saw it.
        var reference = proposed("same.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.tasks()).extracting(task -> task.candidate().answer()).containsOnly("no-change");
        assertThat(report.compiled()).isZero();
        assertThat(report.certified()).isFalse();
        assertThat(built).as("nothing of it to build").containsOnly(BUILT_IN_ANSWER);
    }

    @Test
    @DisplayName("too few recorded tasks and nothing is certified")
    void tooFewTasksCertifyNothing() throws IOException {
        var reference = proposed("ledger.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("only 0 recorded task(s)");
    }

    @Test
    @DisplayName("a provider the application carries is certified like a jar's; with the whole project as its scope it may"
            + " write any file of it, and nothing outside it")
    void anInstalledProviderWithTheWholeProjectIsCertified_andRefusedWhenItWritesOutsideTheProject() throws IOException {
        recordTasks();
        var installed = new Installed("test", "installed", "Notes.txt", "noted");
        config.setWholeProject(List.of("test:installed"));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", journal.kernel());
        capabilities = new JournalCandidateCapabilities(journal.kernel(), observations, config, List.of(installed), null,
                ProviderJars.none());
        var reference = capabilities.proposeInstalled("test:installed", "operator").reference();

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).as(report.reason()).isTrue();
        assertThat(report.accepted()).isEqualTo(3);
        assertThat(capabilities.registered(reference).orElseThrow().status()).isEqualTo(CapabilityStatus.CERTIFIED);

        var outside = new Installed("test", "installed", "../Outside.txt", "noted");
        capabilities = new JournalCandidateCapabilities(journal.kernel(), observations, config, List.of(outside), null,
                ProviderJars.none());
        var stray = certifier().certify(reference, 5);
        assertThat(stray.certified()).isFalse();
        assertThat(stray.reason()).contains("outside the provider's scope");
    }

    /** What the stand-in built-in writes to Ledger.txt. */
    private static final String BUILT_IN_ANSWER = "from the built-in";

    /**
     * A provider the application carries, writing {@code content} to {@code path} -- the installed one, or the
     * stand-in built-in (Ledger.txt only); any other path also gets Ledger.txt written, so every answer builds.
     */
    private record Installed(String namespace, String name, String path, String content) implements CandidateCapability {
        public com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor descriptor() {
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor(new CapabilityReference(
                    new com.walpro.autobuilder.kernel.domain.capability.CapabilityId(namespace, name),
                    new com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion("1")), "Installed writer",
                    Set.of(CapabilityTypes.ofCycle("evolution")), Set.of(),
                    Set.of(CONTRACT), Set.of(com.walpro.autobuilder.kernel.domain.capability.CandidateWrite.ARTIFACT_WRITE),
                    java.util.Optional.of(com.walpro.autobuilder.kernel.domain.capability.VerificationProcedure.TASK_REPLAY));
        }

        public com.walpro.autobuilder.kernel.domain.capability.CapabilityResult<Answer> execute(
                Request request, com.walpro.autobuilder.capability.api.ExecutionContext context) {
            return new com.walpro.autobuilder.kernel.domain.capability.CapabilityResult.Success<>(new Changes(
                    path.equals("Ledger.txt") ? List.of(new Write(path, content))
                            : List.of(new Write(path, content), new Write("Ledger.txt", "from the installed one")), List.of(),
                    "note", null), List.of(), Map.of());
        }
    }
}
