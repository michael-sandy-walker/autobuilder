package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.EvolutionAgent;
import com.walpro.autobuilder.agent.evolution.EvolutionLLMAdapter;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.analysis.diff.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.core.merge.MergeRollbackPoint;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.config.CapabilityExecutionProperties;
import com.walpro.autobuilder.config.CapabilityExecutionProperties.GovernanceGrant;
import com.walpro.autobuilder.config.CapabilityExecutionProperties.Operation;
import com.walpro.autobuilder.core.build.BuildOutcome;
import com.walpro.autobuilder.core.build.BuildResult;
import com.walpro.autobuilder.core.build.BuildToolProbeProperties;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionEngine;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalType;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.*;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationStatus;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityExecutionHandlers;
import com.walpro.autobuilder.agent.evaluation.model.EvaluationOutcome;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.protocol.PromptTokenBudget;
import com.walpro.autobuilder.util.HashingUtils;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static com.walpro.autobuilder.capability.adapter.LegacyProjectKernelFixture.legacyKernel;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class JournalCandidateCapabilitiesTest {
    @TempDir Path directory;

    @ParameterizedTest(name = "candidate contract version {0}")
    @ValueSource(strings = {"1", "2"})
    void promotedProviderDispatchRequiresTheSupportedContractVersion(String contractVersion) throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new LegacyCandidateObserver(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var provider = new Writer(new ContractVersion(contractVersion));
        var reference = provider.descriptor().reference();
        var developer = ActorId.random();
        var tester = ActorId.random();
        var operator = ActorId.random();
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("test:ledger-writer@1", List.of("Ledger.txt")));
        config.setGovernance(Map.of("test:ledger-writer@1", List.of(
                new GovernanceGrant(developer.value(), Set.of(Operation.REGISTER)),
                new GovernanceGrant(tester.value(), Set.of(Operation.CERTIFY)),
                new GovernanceGrant(operator.value(), Set.of(Operation.PROMOTE, Operation.REVOKE)))));
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(provider));
        runtime.provisionConfiguredAuthorities(reference);
        var implementation = runtime.implementation(provider);
        submit(runtime, kernel, developer, metadata ->
                new Register(metadata, provider.descriptor(), implementation.artifact(), implementation.digest()));

        var engine = engine(files, runtime);
        assertThat(engine.tryExecuteRole("evolution", cycle("cycle-before")).kernelCandidateObservationId()).isNull();
        assertThat(provider.calls).isZero();

        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), tester, Optional.empty(),
                runtime.storeCertificationReport("independent run passed".getBytes(UTF_8)), Instant.now());
        submit(runtime, kernel, tester, metadata -> new Certify(metadata, reference, implementation.digest(),
                CapabilityDescriptorDigest.of(provider.descriptor()), report, metadata.submittedAt().plusSeconds(120)));
        var registration = runtime.registered(reference).orElseThrow();
        submit(runtime, kernel, operator, metadata -> new Promote(metadata, reference,
                registration.certification().orElseThrow().certificationId(), "ready"));

        if (!CandidateCapability.CONTRACT.input().version().value().equals(contractVersion)) {
            long revision = runtime.journalRevision();
            var fallback = engine.tryExecuteRole("evolution", cycle("cycle-incompatible-contract"));
            assertThat(fallback.evolutionOutcome().summary()).isEqualTo("legacy fallback");
            assertThat(fallback.kernelCandidateObservationId()).isNull();
            assertThat(provider.calls).isZero();
            assertThat(runtime.journalRevision()).isEqualTo(revision);
            return;
        }

        provider.path = "outside.txt";
        assertThat(engine.tryExecuteRole("evolution", cycle("cycle-denied")).kernelCandidateObservationId()).isNull();
        assertThat(kernel.view().state().mutations()).isEmpty();
        assertThat(directory.resolve("mutations/cycle-denied/outside.txt")).doesNotExist();

        provider.path = "Ledger.txt";
        var result = engine.tryExecuteRole("evolution", cycle("cycle-approved"));
        assertThat(provider.calls).isEqualTo(2);
        assertThat(directory.resolve("mutations/cycle-approved/Ledger.txt")).hasContent("from provider");
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("baseline");
        var id = result.kernelCandidateObservationId();
        var candidate = observations.load(id).orElseThrow();
        assertThat(observations.inspect(result, id, candidate.capturedAt())).contains(candidate);

        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), id, "cycle-approved", Instant.now(),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-approved"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new LegacyEvaluationObserver.OriginatingGateObservation(
                "package-gate", LegacyEvaluationObserver.GateStatus.PASSED, null));
        var evaluationPath = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(evaluationPath, evaluation);
        assertThat(new LegacyJournalAcceptance(kernel, idOfGoal -> root).record(candidate, evaluationPath))
                .isInstanceOf(SubmissionResult.Committed.class);
        var mutation = legacyKernel(files).view().state().mutations().get(new MutationId(id));
        assertThat(mutation.proposal().proposer()).isEqualTo(registration.executor());
        assertThat(mutation.status()).isEqualTo(MutationStatus.ACCEPTED);

        var contributors = new LegacyJournalContributors(kernel);
        var roles = new FileRoleClassifier(new BuildToolProbeProperties());
        var publisher = new KernelArtifactPublisher(kernel, files, roles, contributors);
        var baseline = Map.of("Ledger.txt", HashingUtils.hashSha256("baseline"));
        var changed = Map.of("Ledger.txt", HashingUtils.hashSha256("from provider"));
        var staged = new LegacyMergeObserver.Staged(UUID.randomUUID(), candidate.project(), operator, "cycle-merge",
                Set.of("cycle-approved"), Set.of("Ledger.txt"), candidate.baseRevisions(), Optional.of(candidate.changes()),
                Instant.now());
        var revision = ((ArtifactModification) candidate.changes().changes().getFirst()).candidate();
        var manifest = new LegacyMergeObserver.Manifest(staged.id(), baseline, changed, Map.of("cycle-approved",
                new LegacyMergeObserver.Contribution(Map.of("Ledger.txt", revision.content()), Set.of())));
        var proof = new KernelArtifactPublisher.VerifiedTree("package-gate", evaluation.build(), baseline, changed,
                Map.of("Ledger.txt", "from provider"), Set.of());
        publisher.publishMerge(directory.resolve("output"), proof, staged, manifest);
        var published = legacyKernel(files).view();
        assertThat(published.state().mutations().get(new MutationId(id)).status()).isEqualTo(MutationStatus.VERIFIED);
        assertThat(published.state().integrations().values()).singleElement()
                .satisfies(integration -> assertThat(integration.status()).isEqualTo(IntegrationStatus.VERIFIED));
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("from provider");

        submit(runtime, kernel, operator, metadata -> new Revoke(metadata, reference, "stop"));
        assertThat(engine.tryExecuteRole("evolution", cycle("cycle-revoked")).kernelCandidateObservationId()).isNull();
        assertThat(provider.calls).isEqualTo(2);
    }

    @Test
    void aRepairedCandidateIsTheRepairsOwnProposalLinkedToTheProvidersAttempt() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new LegacyCandidateObserver(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        var runtime = promoted(kernel, observations, provider);

        var proposed = engine(files, runtime).tryExecuteRole("evolution", cycle("cycle-repaired"));
        var original = observations.load(proposed.kernelCandidateObservationId()).orElseThrow();
        var providerAttempt = kernel.view().state().mutations().get(new MutationId(original.id())).proposal().attemptId();

        // The compile probe's fixes: the provider's file changed again, and a file it may not write added.
        files.writeFile("output/Ledger.txt", "repaired");
        files.writeFile("output/Helper.txt", "helper");
        var probed = proposed.withProjectDiff(new ProjectDiffResult(null,
                Map.of("Ledger.txt", "repaired", "Helper.txt", "helper"), Set.of()));
        var rollback = new MergeRollbackPoint("cycle-repaired-probe",
                Map.of("Ledger.txt", "baseline", "Helper.txt", ""), Set.of("Helper.txt"));
        var repaired = observations.observeReprobe(original, probed, rollback).orElseThrow();
        assertThat(repaired.priorCandidateId()).isEqualTo(original.id());

        var evaluation = new LegacyEvaluationObserver.Observation(UUID.randomUUID(), repaired.id(), "cycle-repaired",
                Instant.now(), new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-repaired"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted", null),
                List.of(), MutationAcceptanceState.ACCEPTED, null, null);
        var report = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        assertThat(new LegacyJournalAcceptance(kernel, id -> root).record(repaired, report))
                .isInstanceOf(SubmissionResult.Committed.class);

        var state = legacyKernel(files).view().state();
        var repair = state.mutations().get(new MutationId(repaired.id()));
        assertThat(repair.status()).isEqualTo(MutationStatus.ACCEPTED);
        assertThat(repair.proposal().proposer()).isEqualTo(LegacyKernelIdentity.repairAuthor(kernel.projectId()));
        var attempt = state.attempts().get(repair.proposal().attemptId());
        assertThat(attempt.capability()).isEqualTo(LegacyKernelIdentity.COMPILE_REPAIR);
        assertThat(attempt.parentAttemptId()).contains(providerAttempt);
        assertThat(state.mutations().get(new MutationId(original.id())).status()).isEqualTo(MutationStatus.PROPOSED);

        // The probe restored the live tree; the merge publishes the repaired candidate.
        files.writeFile("output/Ledger.txt", "baseline");
        java.nio.file.Files.delete(directory.resolve("output/Helper.txt"));
        var contents = new java.util.HashMap<String, com.walpro.autobuilder.kernel.domain.content.ContentReference>();
        for (var change : repaired.changes().changes()) {
            switch (change) {
                case ArtifactModification modification -> contents.put("Ledger.txt", modification.candidate().content());
                case com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation creation ->
                        contents.put(creation.artifact().name(), creation.candidate().content());
                default -> { }
            }
        }
        var baseline = Map.of("Ledger.txt", HashingUtils.hashSha256("baseline"));
        var changed = Map.of("Ledger.txt", HashingUtils.hashSha256("repaired"), "Helper.txt", HashingUtils.hashSha256("helper"));
        var staged = new LegacyMergeObserver.Staged(UUID.randomUUID(), repaired.project(), ActorId.random(), "cycle-merge",
                Set.of("cycle-repaired"), Set.of("Ledger.txt", "Helper.txt"), repaired.baseRevisions(),
                Optional.of(repaired.changes()), Instant.now());
        var manifest = new LegacyMergeObserver.Manifest(staged.id(), baseline, changed, Map.of("cycle-repaired",
                new LegacyMergeObserver.Contribution(Map.copyOf(contents), Set.of())));
        var proof = new KernelArtifactPublisher.VerifiedTree("package-gate", evaluation.build(), baseline, changed,
                Map.of("Ledger.txt", "repaired", "Helper.txt", "helper"), Set.of());
        new KernelArtifactPublisher(kernel, files, new FileRoleClassifier(new BuildToolProbeProperties()),
                new LegacyJournalContributors(kernel)).publishMerge(directory.resolve("output"), proof, staged, manifest);
        assertThat(legacyKernel(files).view().state().mutations().get(new MutationId(repaired.id())).status())
                .isEqualTo(MutationStatus.VERIFIED);
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("repaired");
        assertThat(directory.resolve("output/Helper.txt")).hasContent("helper");
    }

    private JournalCandidateCapabilities promoted(LegacyProjectKernel kernel, LegacyCandidateObserver observations,
                                                  Writer provider) throws Exception {
        var reference = provider.descriptor().reference();
        var developer = ActorId.random();
        var tester = ActorId.random();
        var operator = ActorId.random();
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("test:ledger-writer@1", List.of("Ledger.txt")));
        config.setGovernance(Map.of("test:ledger-writer@1", List.of(
                new GovernanceGrant(developer.value(), Set.of(Operation.REGISTER)),
                new GovernanceGrant(tester.value(), Set.of(Operation.CERTIFY)),
                new GovernanceGrant(operator.value(), Set.of(Operation.PROMOTE, Operation.REVOKE)))));
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(provider));
        runtime.provisionConfiguredAuthorities(reference);
        var implementation = runtime.implementation(provider);
        submit(runtime, kernel, developer, metadata ->
                new Register(metadata, provider.descriptor(), implementation.artifact(), implementation.digest()));
        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), tester, Optional.empty(),
                runtime.storeCertificationReport("independent run passed".getBytes(UTF_8)), Instant.now());
        submit(runtime, kernel, tester, metadata -> new Certify(metadata, reference, implementation.digest(),
                CapabilityDescriptorDigest.of(provider.descriptor()), report, metadata.submittedAt().plusSeconds(120)));
        var registration = runtime.registered(reference).orElseThrow();
        submit(runtime, kernel, operator, metadata -> new Promote(metadata, reference,
                registration.certification().orElseThrow().certificationId(), "ready"));
        return runtime;
    }

    private AdaptiveExecutionEngine engine(FileService files, JournalCandidateCapabilities runtime) throws Exception {
        var llm = mock(EvolutionLLMAdapter.class);
        when(llm.evolve(any())).thenAnswer(invocation -> ((CycleContextData) invocation.getArgument(0))
                .withEvolutionOutcome(new EvolutionOutcome(List.of(), List.of(), "legacy fallback", "")));
        var agent = new EvolutionAgent(llm, new MutationApplier(files, mock(MutationSnapshotService.class)),
                mock(FingerprintService.class), mock(ProjectDiffService.class), mock(EvolutionGraphService.class),
                mock(EvaluationGraphFacade.class), mock(GoalPlannerService.class), new PromptTokenBudget());
        ReflectionTestUtils.setField(agent, "candidateCapabilities", runtime);
        var eligibility = mock(ExecutionEligibilityExplainer.class);
        when(eligibility.canExecute(eq("evolution"), any())).thenReturn(true);
        return new AdaptiveExecutionEngine(List.of(agent), mock(DeliberationService.class),
                mock(DeliberationExecutionGate.class), eligibility);
    }

    private CycleContextData cycle(String name) {
        return CycleContextData.builder().cycleName(name).currentGoalId("root")
                .currentGoalDescription("Maintain a ledger").outputPath("output").build();
    }

    private void submit(JournalCandidateCapabilities runtime, LegacyProjectKernel kernel, ActorId actor,
                        Function<CommandMetadata, KernelCommand> request) throws Exception {
        var now = Instant.now();
        var metadata = new CommandMetadata(UUID.randomUUID(), kernel.projectId(), null, runtime.journalRevision(), now);
        assertThat(runtime.govern(request.apply(metadata), new AuthorityContext(actor, now, "host fixture")))
                .isInstanceOf(SubmissionResult.Committed.class);
    }

    private static final class Writer implements CandidateCapability {
        private final CapabilityContract contract;
        private int calls;
        private String path = "Ledger.txt";

        private Writer(ContractVersion version) {
            contract = new CapabilityContract(new ContractReference(CONTRACT.input().id(), version),
                    new ContractReference(CONTRACT.output().id(), version));
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "ledger-writer"), new CapabilityVersion("1")),
                    "Ledger writer", Set.of(AgentCapability.role("evolution")), Set.of(), Set.of(contract),
                    Set.of(CapabilityExecutionHandlers.ARTIFACT_WRITE));
        }

        @Override
        public CapabilityResult<Changes> execute(Request input, ExecutionContext context) {
            calls++;
            assertThat(input.publishedFiles()).containsEntry("Ledger.txt", "baseline");
            assertThat(input.writablePaths()).containsExactly("Ledger.txt");
            assertThat(context.goalId()).isNotNull();
            return new CapabilityResult.Success<>(new Changes(Map.of(path, "from provider"), Set.of(), "update ledger"),
                    List.of(), Map.of());
        }
    }
}
