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
    private BuildResult builds = BuildResult.COMPILE_OK;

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
            public boolean isEnabled() {
                return true;
            }

            public BuildOutcome executeIn(String tree, String cycleId, String command) {
                try {
                    built.add(Files.readString(Path.of(tree, "Ledger.txt")));
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
                return new BuildOutcome(builds, "", 1, "compile", cycleId);
            }
        };
        return new CapabilityCertifier(journal.kernel(), capabilities, tool, config);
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
        assertThat(report.tasks()).hasSize(3).allSatisfy(task -> assertThat(task.answer()).isEqualTo("changes"));
        assertThat(report.compiled()).isEqualTo(3);
        assertThat(report.builtInCompiled()).isEqualTo(2);
        assertThat(built).as("each answer built in a scratch copy of the task's files").containsOnly("from the jar");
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
        assertThat(report.reason()).contains("compiled on 0 of 3 tasks, the built-in's on 2");
        assertThat(capabilities.registered(reference).orElseThrow().status()).isEqualTo(CapabilityStatus.REGISTERED);
        assertThat(journal.kernel().view().state().evidence().values())
                .anyMatch(recorded -> recorded.type().equals(CapabilityCertifier.REFUSAL));
    }

    @Test
    @DisplayName("a provider that writes outside its scope is not certified, and nothing of it is built")
    void aProviderWritingOutsideItsScopeIsRefused() throws IOException {
        recordTasks();
        var reference = proposed("outside.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("wrote outside the provider's scope");
        assertThat(report.tasks()).allSatisfy(task -> assertThat(task.outOfScope()).containsExactly("Other.txt"));
        assertThat(built).isEmpty();
    }

    @Test
    @DisplayName("an answer that leaves the files as they were is not built and does not count")
    void anAnswerThatChangesNothingDoesNotCount() throws IOException {
        recordTasks();
        // Writes the file as every task saw it.
        var reference = proposed("same.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.tasks()).extracting(CapabilityCertifier.TaskResult::answer).containsOnly("no-change");
        assertThat(report.compiled()).isZero();
        assertThat(report.certified()).isFalse();
        assertThat(built).as("nothing to build").isEmpty();
    }

    @Test
    @DisplayName("too few recorded tasks and nothing is certified")
    void tooFewTasksCertifyNothing() throws IOException {
        var reference = proposed("ledger.jar");

        var report = certifier().certify(reference, 5);

        assertThat(report.certified()).isFalse();
        assertThat(report.reason()).contains("only 0 recorded task(s)");
    }
}
