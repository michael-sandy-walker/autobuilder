package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.testsupport.CycleStepsOf;
import com.walpro.autobuilder.testsupport.SignalAgings;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.roles.evolution.CandidateCoordinator;
import com.walpro.autobuilder.agent.evolution.BuiltInEvolution;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.protocol.LLMAgentProtocolInvoker;
import com.walpro.autobuilder.protocol.LLMResponseResult;
import com.walpro.autobuilder.client.LLMClient;
import com.walpro.autobuilder.build.PackageConsolidationService;
import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.agent.evolution.EvolutionScript;
import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.run.analysis.ProjectDiffResult;
import com.walpro.autobuilder.analysis.diff.ProjectDiffService;
import com.walpro.autobuilder.run.merge.MergeRollbackPoint;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import com.walpro.autobuilder.run.build.BuildOutcome;
import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.core.deliberation.DeliberationService;
import com.walpro.autobuilder.core.lifecycle.CycleSteps;
import com.walpro.autobuilder.core.engine.AdaptiveExecutionStrategy;
import com.walpro.autobuilder.core.engine.DeliberationExecutionGate;
import com.walpro.autobuilder.core.engine.ExecutionEligibilityExplainer;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.FingerprintService;
import com.walpro.autobuilder.core.service.MutationApplier;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.graph.evaluation.EvaluationGraphFacade;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphService;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.*;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.ActorType;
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
import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import com.walpro.autobuilder.client.PromptTokenBudget;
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

import static com.walpro.autobuilder.adapter.ProjectKernelFixture.legacyKernel;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.build.VerifiedTree;
class JournalCandidateCapabilitiesTest {
    @TempDir Path directory;
    /** The operator the last {@link #promoted} provider was promoted by. */
    private ActorId operator;

    @ParameterizedTest(name = "candidate contract version {0}")
    @ValueSource(strings = {"1", "2"})
    void promotedProviderDispatchRequiresTheSupportedContractVersion(String contractVersion) throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var provider = new Writer(new ContractVersion(contractVersion));
        var reference = provider.descriptor().reference();
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("test:ledger-writer@1", List.of("Ledger.txt")));
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(provider));
        var developer = runtime.hostActor("test-developer", "Developer", ActorType.HUMAN, CapabilityCommandHandlers.REGISTER, reference);
        var tester = runtime.hostActor("test-tester", "Tester", ActorType.HUMAN, CapabilityCommandHandlers.CERTIFY, reference);
        var operator = runtime.hostActor("operator", "Operator", ActorType.HUMAN, CapabilityCommandHandlers.PROMOTE, reference);
        runtime.hostActor("operator", "Operator", ActorType.HUMAN, CapabilityCommandHandlers.REVOKE, reference);
        var implementation = runtime.implementation(provider);
        submit(runtime, kernel, developer, metadata ->
                new Register(metadata, provider.descriptor(), implementation.artifact(), implementation.digest()));

        var engine = engine(files, runtime);
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-before")).kernelCandidateObservationId()).isNull();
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
            var fallback = engine.useWhenEligible("evolution", cycle("cycle-incompatible-contract"));
            assertThat(fallback.evolutionOutcome().summary()).isEqualTo("legacy fallback");
            assertThat(fallback.kernelCandidateObservationId()).isNull();
            assertThat(provider.calls).isZero();
            assertThat(runtime.journalRevision()).isEqualTo(revision);
            return;
        }

        provider.path = "outside.txt";
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-denied")).kernelCandidateObservationId()).isNull();
        assertThat(kernel.view().state().mutations()).isEmpty();
        assertThat(directory.resolve("mutations/cycle-denied/outside.txt")).doesNotExist();

        provider.path = "Ledger.txt";
        var result = engine.useWhenEligible("evolution", cycle("cycle-approved"));
        assertThat(provider.calls).isEqualTo(2);
        assertThat(directory.resolve("mutations/cycle-approved/Ledger.txt")).hasContent("from provider");
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("baseline");
        var id = result.kernelCandidateObservationId();
        var candidate = observations.load(id).orElseThrow();
        assertThat(observations.inspect(result, id, candidate.capturedAt())).contains(candidate);

        var evaluation = new EvaluationRecorder.Observation(UUID.randomUUID(), id, "cycle-approved", Instant.now(),
                new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-approved"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted candidate", null), List.of(),
                MutationAcceptanceState.ACCEPTED, null, new EvaluationRecorder.OriginatingGateObservation(
                "package-gate", EvaluationRecorder.GateStatus.PASSED, null));
        var evaluationPath = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(evaluationPath, evaluation);
        assertThat(new JournalAcceptance(kernel, idOfGoal -> root).record(candidate, evaluationPath))
                .isInstanceOf(SubmissionResult.Committed.class);
        var mutation = legacyKernel(files).view().state().mutations().get(new MutationId(id));
        assertThat(mutation.proposal().proposer()).isEqualTo(registration.executor());
        assertThat(mutation.status()).isEqualTo(MutationStatus.ACCEPTED);

        var contributors = new JournalContributors(kernel);
        var roles = new FileRoleClassifier(new BuildToolProbeProperties());
        var publisher = new KernelArtifactPublisher(kernel, files, roles, contributors);
        var baseline = Map.of("Ledger.txt", HashingUtils.hashSha256("baseline"));
        var changed = Map.of("Ledger.txt", HashingUtils.hashSha256("from provider"));
        var staged = new MergeRecorder.Staged(UUID.randomUUID(), candidate.project(), operator, "cycle-merge",
                Set.of("cycle-approved"), Set.of("Ledger.txt"), candidate.baseRevisions(), Optional.of(candidate.changes()),
                Instant.now());
        var revision = ((ArtifactModification) candidate.changes().changes().getFirst()).candidate();
        var manifest = new MergeRecorder.Manifest(staged.id(), baseline, changed, Map.of("cycle-approved",
                new MergeRecorder.Contribution(Map.of("Ledger.txt", revision.content()), Set.of())));
        var proof = new VerifiedTree("package-gate", evaluation.build(), baseline, changed,
                Map.of("Ledger.txt", "from provider"), Set.of());
        publisher.publishMerge(directory.resolve("output"), proof, staged, manifest);
        var published = legacyKernel(files).view();
        assertThat(published.state().mutations().get(new MutationId(id)).status()).isEqualTo(MutationStatus.VERIFIED);
        assertThat(published.state().integrations().values()).singleElement()
                .satisfies(integration -> assertThat(integration.status()).isEqualTo(IntegrationStatus.VERIFIED));
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("from provider");

        submit(runtime, kernel, operator, metadata -> new Revoke(metadata, reference, "stop"));
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-revoked")).kernelCandidateObservationId()).isNull();
        assertThat(provider.calls).isEqualTo(2);
    }

    @Test
    void aRepairedCandidateIsTheRepairsOwnProposalLinkedToTheProvidersAttempt() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        var runtime = promoted(kernel, observations, provider);

        var proposed = engine(files, runtime).useWhenEligible("evolution", cycle("cycle-repaired"));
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

        var evaluation = new EvaluationRecorder.Observation(UUID.randomUUID(), repaired.id(), "cycle-repaired",
                Instant.now(), new BuildOutcome(BuildResult.COMPILE_OK, "", 1, "compile", "cycle-repaired"),
                new EvaluationOutcome(0.9, MutationAcceptanceState.ACCEPTED, GoalProgressState.PROGRESSING, "accepted", null),
                List.of(), MutationAcceptanceState.ACCEPTED, null, null);
        var report = observations.storageDirectory().resolve("evaluation-" + evaluation.id() + ".json");
        observations.writeObservation(report, evaluation);
        assertThat(new JournalAcceptance(kernel, id -> root).record(repaired, report))
                .isInstanceOf(SubmissionResult.Committed.class);

        var state = legacyKernel(files).view().state();
        var repair = state.mutations().get(new MutationId(repaired.id()));
        assertThat(repair.status()).isEqualTo(MutationStatus.ACCEPTED);
        assertThat(repair.proposal().proposer()).isEqualTo(KernelIdentity.repairAuthor(kernel.projectId()));
        var attempt = state.attempts().get(repair.proposal().attemptId());
        assertThat(attempt.capability()).isEqualTo(KernelIdentity.COMPILE_REPAIR);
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
        var staged = new MergeRecorder.Staged(UUID.randomUUID(), repaired.project(), ActorId.random(), "cycle-merge",
                Set.of("cycle-repaired"), Set.of("Ledger.txt", "Helper.txt"), repaired.baseRevisions(),
                Optional.of(repaired.changes()), Instant.now());
        var manifest = new MergeRecorder.Manifest(staged.id(), baseline, changed, Map.of("cycle-repaired",
                new MergeRecorder.Contribution(Map.copyOf(contents), Set.of())));
        var proof = new VerifiedTree("package-gate", evaluation.build(), baseline, changed,
                Map.of("Ledger.txt", "repaired", "Helper.txt", "helper"), Set.of());
        new KernelArtifactPublisher(kernel, files, new FileRoleClassifier(new BuildToolProbeProperties()),
                new JournalContributors(kernel)).publishMerge(directory.resolve("output"), proof, staged, manifest);
        assertThat(legacyKernel(files).view().state().mutations().get(new MutationId(repaired.id())).status())
                .isEqualTo(MutationStatus.VERIFIED);
        assertThat(directory.resolve("output/Ledger.txt")).hasContent("repaired");
        assertThat(directory.resolve("output/Helper.txt")).hasContent("helper");
    }

    /**
     * T4-ME, evolution role: the built-in is installed by the host and asked last; the same scripted edit from it and
     * from an installed provider is recorded with the same base revision and bytes, each under its own attempt, executor
     * and write scope.
     */
    @Test
    void theBuiltInRecordsTheSameEditLikeAnInstalledProvider_underItsOwnAttemptAndAWholeProjectScope() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        var builtIn = scriptedBuiltIn("Ledger.txt", "from provider");
        var installed = promoted(kernel, observations, provider);
        var runtime = new JournalCandidateCapabilities(kernel, observations, new CapabilityExecutionProperties() {{
            setWritablePaths(Map.of("test:ledger-writer@1", List.of("Ledger.txt")));
        }}, List.of(provider, builtIn), builtIn, ProviderJars.none());
        new BuiltInCapabilities(kernel, List.of(builtIn)).install();
        var script = new EvolutionScript();
        var agent = new CandidateCoordinator(script.briefing, builtIn, script.registrar, script.graph,
                new MutationApplier(files, mock(MutationSnapshotService.class)), mock(FingerprintService.class),
                mock(ProjectDiffService.class), mock(EvolutionGraphService.class), mock(EvaluationGraphFacade.class),
                mock(com.walpro.autobuilder.goal.GoalTree.class), new PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath());
        ReflectionTestUtils.setField(agent, "candidateCapabilities", runtime);

        var byInstalled = agent.carryOut(cycle("cycle-installed")).kernelCandidateObservationId();
        assertThat(provider.calls).isEqualTo(1);
        var builtInReference = builtIn.descriptor().reference();
        var registration = kernel.view().state().capabilities().get(builtInReference);
        assertThat(registration.eligibleAt(Instant.now())).as("the host installed its own built-in").isTrue();

        submit(installed, kernel, operator, metadata -> new Revoke(metadata,
                provider.descriptor().reference(), "make way for the built-in"));
        var byBuiltIn = agent.carryOut(cycle("cycle-built-in")).kernelCandidateObservationId();
        assertThat(provider.calls).isEqualTo(1);
        long revision = installed.journalRevision();
        agent.carryOut(cycle("cycle-again"));
        assertThat(kernel.view().state().capabilities().values().stream()
                .filter(c -> c.descriptor().reference().id().equals(builtInReference.id()))).hasSize(1);

        var state = legacyKernel(files).view().state();
        var first = state.mutations().get(new MutationId(byInstalled));
        var second = state.mutations().get(new MutationId(byBuiltIn));
        var a = (ArtifactModification) first.proposal().changeSet().changes().getFirst();
        var b = (ArtifactModification) second.proposal().changeSet().changes().getFirst();
        assertThat(b.base()).as("same base revision").isEqualTo(a.base());
        assertThat(b.candidate().content().digest()).as("same bytes").isEqualTo(a.candidate().content().digest());
        var attemptA = state.attempts().get(first.proposal().attemptId());
        var attemptB = state.attempts().get(second.proposal().attemptId());
        assertThat(attemptA.capability()).isEqualTo(provider.descriptor().reference());
        assertThat(attemptB.capability()).isEqualTo(builtInReference);
        assertThat(second.proposal().proposer()).isEqualTo(registration.executor()).isNotEqualTo(first.proposal().proposer());
        assertThat(attemptB.goalId()).isEqualTo(attemptA.goalId());
        assertThat(state.authorityGrants().get(new GrantId(attemptA.id().value())).scope().resources())
                .contains(CandidateWrite.artifact(a.artifactId())).doesNotContain(CandidateWrite.WHOLE_PROJECT);
        assertThat(state.authorityGrants().get(new GrantId(attemptB.id().value())).scope().resources())
                .contains(CandidateWrite.WHOLE_PROJECT);
        assertThat(revision).isPositive();
    }

    /**
     * T4-ME, field run 2026-12-07_16-51-43: an answer that writes and deletes the same file contradicts itself; the
     * journal refuses it, the candidate gets no proposal and nothing else records it.
     */
    @Test
    void aCandidateThatWritesAndDeletesOneFileIsRefusedAndRecordedNowhere() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var invoker = mock(LLMAgentProtocolInvoker.class);
        when(invoker.callWithValidation(any(), any(), any(), any(), any(), any(), any())).thenReturn(LLMResponseResult.success(
                new EvolutionOutcome(List.of(new FileMutation("Ledger.txt", "edited")), List.of("Ledger.txt"), "edit and delete", "#raw"), "#raw"));
        var consolidation = mock(PackageConsolidationService.class);
        when(consolidation.consolidate(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        var client = mock(LLMClient.class);
        when(client.longestAsk()).thenReturn(java.time.Duration.ofMinutes(1));
        var builtIn = new BuiltInEvolution(client, invoker, consolidation, new PromptTokenBudget());
        var runtime = new JournalCandidateCapabilities(kernel, observations, new CapabilityExecutionProperties(),
                List.of(builtIn), builtIn, ProviderJars.none());
        new BuiltInCapabilities(kernel, List.of(builtIn)).install();
        var script = new EvolutionScript();
        var agent = new CandidateCoordinator(script.briefing, builtIn, script.registrar, script.graph,
                new MutationApplier(files, mock(MutationSnapshotService.class)), mock(FingerprintService.class),
                mock(ProjectDiffService.class), mock(EvolutionGraphService.class), mock(EvaluationGraphFacade.class),
                mock(com.walpro.autobuilder.goal.GoalTree.class), new PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath());
        ReflectionTestUtils.setField(agent, "candidateCapabilities", runtime);

        var result = agent.carryOut(cycle("cycle-contradiction"));

        assertThat(result.evolutionOutcome().deletedFiles()).containsExactly("Ledger.txt");
        assertThat(result.kernelCandidateObservationId()).isNull();
        var state = kernel.view().state();
        assertThat(state.mutations()).isEmpty();
        assertThat(state.attempts().values()).singleElement()
                .satisfies(attempt -> assertThat(attempt.status()).isEqualTo(ExecutionStatus.FAILED));
        var records = observations.storageDirectory();
        if (java.nio.file.Files.isDirectory(records)) {
            try (var listed = java.nio.file.Files.list(records)) {
                assertThat(listed.filter(p -> p.getFileName().toString().matches("[0-9a-f-]{36}\\.json"))).isEmpty();
            }
        }
    }

    // ---- T4-MM: how an attempt ends when its call does not answer ----

    @Test
    void aProviderThatThrowsEndsItsAttemptFailed_andProposesNothing() throws Exception {
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        provider.during = () -> { throw new IllegalStateException("the provider broke"); };
        var setup = installed(provider);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> setup.runtime().propose(attemptCycle("c1"), request("c1")))
                .hasMessageContaining("the provider broke");

        var state = setup.kernel().view().state();
        assertThat(state.attempts().values()).singleElement()
                .satisfies(attempt -> assertThat(attempt.status()).isEqualTo(ExecutionStatus.FAILED));
        assertThat(state.mutations()).isEmpty();
    }

    @Test
    void anInterruptedCallIsRecordedCancelled_andTheThreadStaysInterrupted() throws Exception {
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        provider.during = () -> {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for the model");
        };
        var setup = installed(provider);

        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> setup.runtime().propose(attemptCycle("c1"), request("c1")))
                    .hasMessageContaining("interrupted");
            assertThat(Thread.currentThread().isInterrupted()).as("the interruption is handed back to the caller").isTrue();
        } finally {
            Thread.interrupted();
        }
        assertThat(setup.kernel().view().state().attempts().values()).singleElement()
                .satisfies(attempt -> assertThat(attempt.status()).isEqualTo(ExecutionStatus.CANCELLED));
    }

    @Test
    void anAttemptACrashLeftRunningIsClosedTimedOut_beforeTheNextOneStarts() throws Exception {
        var provider = new Writer(CandidateCapability.CONTRACT.input().version());
        provider.longest = java.time.Duration.ofMillis(300);
        var journal = directory.resolve("meta/kernel/project-events.json");
        var duringTheCall = directory.resolve("journal-during-the-call.json");
        provider.during = () -> {
            try {
                java.nio.file.Files.copy(journal, duringTheCall, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        };
        var setup = installed(provider);
        setup.runtime().propose(attemptCycle("c1"), request("c1"));
        // the JVM ended during the call: the journal is as it stood then, the attempt RUNNING and never finished
        java.nio.file.Files.copy(duringTheCall, journal, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        var abandoned = setup.kernel().view().state().attempts().values().stream().findFirst().orElseThrow();
        assertThat(abandoned.status()).isEqualTo(ExecutionStatus.RUNNING);
        Thread.sleep(400);   // past its deadline

        provider.during = () -> { };
        setup.runtime().propose(attemptCycle("c2"), request("c2"));

        var attempts = setup.kernel().view().state().attempts();
        assertThat(attempts.get(abandoned.id()).status()).isEqualTo(ExecutionStatus.TIMED_OUT);
        assertThat(attempts.values()).filteredOn(a -> !a.id().equals(abandoned.id())).singleElement()
                .satisfies(next -> assertThat(next.status()).isEqualTo(ExecutionStatus.SUCCEEDED));
    }

    private record Installed(ProjectKernel kernel, JournalCandidateCapabilities runtime) {}

    private Installed installed(Writer provider) throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        return new Installed(kernel, promoted(kernel, observations, provider));
    }

    private CycleContextData attemptCycle(String name) {
        return cycle(name).withLastAttemptId(name + "-attempt");
    }

    private CandidateCapability.Request request(String cycle) {
        return new CandidateCapability.Request("Maintain a ledger", List.of(), Map.of("Ledger.txt", "baseline"),
                Set.of("Ledger.txt"), false, List.of(), cycle, directory.toString(), false);
    }

    private static BuiltInEvolution scriptedBuiltIn(String path, String content) {
        var invoker = mock(LLMAgentProtocolInvoker.class);
        when(invoker.callWithValidation(any(), any(), any(), any(), any(), any(), any())).thenReturn(LLMResponseResult.success(
                new EvolutionOutcome(List.of(new FileMutation(path, content)), List.of(), "scripted edit", "#raw"), "#raw"));
        var consolidation = mock(PackageConsolidationService.class);
        when(consolidation.consolidate(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        var client = mock(LLMClient.class);
        when(client.longestAsk()).thenReturn(java.time.Duration.ofMinutes(1));
        return new BuiltInEvolution(client, invoker, consolidation, new PromptTokenBudget());
    }

    private JournalCandidateCapabilities promoted(ProjectKernel kernel, CandidateRecords observations,
                                                  Writer provider) throws Exception {
        var reference = provider.descriptor().reference();
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("test:ledger-writer@1", List.of("Ledger.txt")));
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(provider));
        var developer = runtime.hostActor("test-developer", "Developer", ActorType.HUMAN, CapabilityCommandHandlers.REGISTER, reference);
        var tester = runtime.hostActor("test-tester", "Tester", ActorType.HUMAN, CapabilityCommandHandlers.CERTIFY, reference);
        operator = runtime.hostActor("operator", "Operator", ActorType.HUMAN, CapabilityCommandHandlers.PROMOTE, reference);
        runtime.hostActor("operator", "Operator", ActorType.HUMAN, CapabilityCommandHandlers.REVOKE, reference);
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

    @Test
    void aProviderProposedAsAJarIsRegisteredByItsProposerAndGovernedLikeAnyOther() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var folder = directory.resolve("capabilities");
        var jar = com.walpro.autobuilder.testsupport.ProviderJarFixture.build(folder, "ledger.jar", "LedgerProvider",
                "fixture", "ledger-writer", "from the jar", "", "abc1234");
        com.walpro.autobuilder.testsupport.ProviderJarFixture.build(folder, "host.jar", "HostProvider",
                "autobuilder", "evolution-imitation", "x", "", null);
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("fixture:ledger-writer@1", List.of("Ledger.txt")));
        var jars = new ProviderJars(folder);
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(), null, jars);

        var proposals = runtime.proposeJar("ledger.jar", "operator");

        assertThat(proposals).singleElement().satisfies(proposal -> {
            assertThat(proposal.refused()).isEmpty();
            assertThat(proposal.sourceRevision()).contains("abc1234");
        });
        var reference = proposals.getFirst().reference();
        var registered = runtime.registered(reference).orElseThrow();
        var jarDigest = HashingUtils.hashBytesSha256(java.nio.file.Files.readAllBytes(jar));
        assertThat(registered.status()).isEqualTo(CapabilityStatus.REGISTERED);
        assertThat(registered.implementationDigest().value()).as("pinned to the whole jar").isEqualTo(jarDigest);
        assertThat(kernel.view().state().actors().get(registered.registeredBy()).displayName())
                .isEqualTo("Capability proposer operator");
        assertThat(runtime.provenance(reference)).hasValueSatisfying(provenance -> {
            assertThat(provenance.jar()).isEqualTo("ledger.jar");
            assertThat(provenance.jarDigest()).isEqualTo(jarDigest);
            assertThat(provenance.sourceRevision()).contains("abc1234");
            assertThat(provenance.proposedBy()).isEqualTo("operator");
        });
        assertThat(runtime.proposeJar("ledger.jar", "operator")).singleElement()
                .satisfies(again -> assertThat(again.refused()).hasValueSatisfying(why -> assertThat(why).contains("already registered")));
        assertThat(runtime.proposeJar("host.jar", "operator")).singleElement()
                .satisfies(host -> assertThat(host.refused()).contains("the namespace autobuilder is the host's own"));

        // Registered is not selectable; certified by one actor and promoted by another, it is.
        var engine = engine(files, runtime);
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-registered")).kernelCandidateObservationId()).isNull();
        var tester = runtime.hostActor("test-tester", "Tester", ActorType.HUMAN, CapabilityCommandHandlers.CERTIFY, reference);
        var provider = jars.of(reference).orElseThrow().provider();
        var implementation = runtime.implementation(provider);
        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), tester, Optional.empty(),
                runtime.storeCertificationReport("independent run passed".getBytes(UTF_8)), Instant.now());
        submit(runtime, kernel, tester, metadata -> new Certify(metadata, reference, implementation.digest(),
                CapabilityDescriptorDigest.of(provider.descriptor()), report, metadata.submittedAt().plusSeconds(120)));
        assertThat(runtime.promote(reference, "ready")).as("the operator promotes").isEmpty();

        assertThat(engine.useWhenEligible("evolution", cycle("cycle-jar")).kernelCandidateObservationId()).isNotNull();
        assertThat(directory.resolve("mutations/cycle-jar/Ledger.txt")).hasContent("from the jar");
        assertThat(directory.resolve(CandidateTasks.DIRECTORY + "/cycle-jar.json"))
                .as("the task is recorded as the providers were asked it").exists();

        assertThat(runtime.withdraw(reference, "withdrawn")).isEmpty();
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-withdrawn")).kernelCandidateObservationId()).isNull();
        assertThat(runtime.rollBackTo(reference, "back")).as("withdrawn, not revoked: it can come back").isEmpty();
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-back")).kernelCandidateObservationId()).isNotNull();
        assertThat(runtime.revoke(reference, "for good")).isEmpty();
        assertThat(runtime.rollBackTo(reference, "again")).hasValueSatisfying(why -> assertThat(why).contains("REVOKED"));
    }

    @Test
    void approvalsDoNotCarryAcrossVersionsAndARollbackBringsTheEarlierOneBack() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var folder = directory.resolve("capabilities");
        com.walpro.autobuilder.testsupport.ProviderJarFixture.build(folder, "ledger-1.jar", "LedgerOne", "fixture",
                "ledger-writer", "1", "Ledger.txt", "from version 1", "", null);
        com.walpro.autobuilder.testsupport.ProviderJarFixture.build(folder, "ledger-2.jar", "LedgerTwo", "fixture",
                "ledger-writer", "2", "Ledger.txt", "from version 2", "", null);
        var config = new CapabilityExecutionProperties();
        config.setWritablePaths(Map.of("fixture:ledger-writer@1", List.of("Ledger.txt"),
                "fixture:ledger-writer@2", List.of("Ledger.txt")));
        var jars = new ProviderJars(folder);
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(), null, jars);
        var engine = engine(files, runtime);
        var one = runtime.proposeJar("ledger-1.jar", "operator").getFirst().reference();
        var two = runtime.proposeJar("ledger-2.jar", "operator").getFirst().reference();
        certifyAsTester(runtime, one);
        assertThat(runtime.promote(one, "version 1")).isEmpty();
        assertThat(engine.useWhenEligible("evolution", cycle("cycle-one")).kernelCandidateObservationId()).isNotNull();
        assertThat(directory.resolve("mutations/cycle-one/Ledger.txt")).hasContent("from version 1");

        assertThat(runtime.promote(two, "version 2")).as("version 1's certificate is not version 2's")
                .hasValueSatisfying(why -> assertThat(why).contains("no certificate"));
        certifyAsTester(runtime, two);
        assertThat(runtime.promote(two, "version 2")).isEmpty();
        assertThat(runtime.registered(one).orElseThrow().status()).isEqualTo(CapabilityStatus.SUSPENDED);
        engine.useWhenEligible("evolution", cycle("cycle-two"));
        assertThat(directory.resolve("mutations/cycle-two/Ledger.txt")).hasContent("from version 2");

        assertThat(runtime.rollBackTo(one, "version 2 regressed")).isEmpty();
        assertThat(runtime.registered(two).orElseThrow().status()).isEqualTo(CapabilityStatus.SUSPENDED);
        engine.useWhenEligible("evolution", cycle("cycle-rolled-back"));
        assertThat(directory.resolve("mutations/cycle-rolled-back/Ledger.txt")).hasContent("from version 1");
    }

    /**
     * T4-MO slice 4: a provider the application carries itself is not installed the way the built-in is. It is proposed
     * (pinned to its class bytes, provenance naming the class), certified and promoted like a jar's; with the whole
     * project as its scope it may write any file, but unlike the built-in an answer the journal refuses is not taken --
     * the built-in is asked next.
     */
    @Test
    void anInstalledProviderIsProposedAndGovernedLikeAJar_andWhatTheJournalRefusesFallsToTheBuiltIn() throws Exception {
        var files = new FileService(directory.toString(), new ObjectMapper());
        files.writeFile("output/Ledger.txt", "baseline");
        var root = new GoalEntity("root", "Maintain a ledger", "system", GoalType.GOAL, null);
        var kernel = legacyKernel(files);
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        var observations = new CandidateRecords(files);
        ReflectionTestUtils.setField(observations, "projectKernel", kernel);
        var anywhere = new Anywhere();
        var builtIn = scriptedBuiltIn("Ledger.txt", "from the built-in");
        var config = new CapabilityExecutionProperties();
        config.setWholeProject(List.of("test:anywhere"));
        var runtime = new JournalCandidateCapabilities(kernel, observations, config, List.of(anywhere, builtIn), builtIn,
                ProviderJars.none());
        new BuiltInCapabilities(kernel, List.of(builtIn)).install();
        var script = new EvolutionScript();
        var agent = new CandidateCoordinator(script.briefing, builtIn, script.registrar, script.graph,
                new MutationApplier(files, mock(MutationSnapshotService.class)), mock(FingerprintService.class),
                mock(ProjectDiffService.class), mock(EvolutionGraphService.class), mock(EvaluationGraphFacade.class),
                mock(com.walpro.autobuilder.goal.GoalTree.class), new PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath());
        ReflectionTestUtils.setField(agent, "candidateCapabilities", runtime);

        assertThat(runtime.installedByTheApplication()).containsExactly(anywhere);
        agent.carryOut(cycle("cycle-unproposed"));
        assertThat(anywhere.calls).as("not installed by itself").isZero();

        var proposal = runtime.proposeInstalled("test:anywhere", "operator");
        assertThat(proposal.refused()).isEmpty();
        var reference = proposal.reference();
        assertThat(runtime.registered(reference).orElseThrow().implementationDigest())
                .isEqualTo(runtime.implementation(anywhere).digest());
        assertThat(runtime.provenance(reference)).hasValueSatisfying(provenance -> {
            assertThat(provenance.installedClass()).isEqualTo(Anywhere.class.getName());
            assertThat(provenance.jar()).isNull();
            assertThat(provenance.proposedBy()).isEqualTo("operator");
        });
        assertThat(runtime.proposeInstalled("test:anywhere", "operator").refused())
                .hasValueSatisfying(why -> assertThat(why).contains("already registered"));
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> runtime.proposeInstalled("autobuilder:evolution", "operator"))
                .hasMessageContaining("the built-in installs itself");

        agent.carryOut(cycle("cycle-registered"));
        assertThat(anywhere.calls).as("registered is not selectable").isZero();
        certifyAsTester(runtime, reference);
        assertThat(runtime.promote(reference, "ready")).isEmpty();

        anywhere.path = "Notes.txt";
        var admitted = agent.carryOut(cycle("cycle-anywhere")).kernelCandidateObservationId();
        assertThat(anywhere.calls).isEqualTo(1);
        assertThat(admitted).isNotNull();
        assertThat(directory.resolve("mutations/cycle-anywhere/Notes.txt")).as("a file no path list names")
                .hasContent("from anywhere");
        var state = kernel.view().state();
        var attempt = state.attempts().get(state.mutations().get(new MutationId(admitted)).proposal().attemptId());
        assertThat(attempt.capability()).isEqualTo(reference);
        assertThat(state.authorityGrants().get(new GrantId(attempt.id().value())).scope().resources())
                .contains(CandidateWrite.WHOLE_PROJECT);

        anywhere.path = "../outside.txt";
        var fellThrough = agent.carryOut(cycle("cycle-refused")).kernelCandidateObservationId();
        assertThat(anywhere.calls).isEqualTo(2);
        assertThat(fellThrough).isNotNull();
        assertThat(directory.resolve("mutations/cycle-refused/Ledger.txt")).as("the built-in answered")
                .hasContent("from the built-in");
        assertThat(kernel.view().state().attempts().values()).filteredOn(a -> a.capability().equals(reference))
                .extracting(a -> a.status()).containsExactlyInAnyOrder(ExecutionStatus.SUCCEEDED, ExecutionStatus.FAILED);

        assertThat(runtime.withdraw(reference, "too slow")).isEmpty();
        agent.carryOut(cycle("cycle-withdrawn"));
        assertThat(anywhere.calls).isEqualTo(2);
    }

    /** An installed provider allowed to write anywhere in the project. */
    private static final class Anywhere implements CandidateCapability {
        private int calls;
        private String path = "Ledger.txt";

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "anywhere"), new CapabilityVersion("1")),
                    "Writes anywhere", Set.of(CapabilityTypes.ofCycle("evolution")), Set.of(), Set.of(CONTRACT),
                    Set.of(CandidateWrite.ARTIFACT_WRITE), Optional.of(VerificationProcedure.TASK_REPLAY));
        }

        @Override
        public java.time.Duration longestInvocation() {
            return java.time.Duration.ofMinutes(2);
        }

        @Override
        public CapabilityResult<Answer> execute(Request input, ExecutionContext context) {
            calls++;
            assertThat(input.writablePaths()).as("no path list: the whole project").isEmpty();
            return new CapabilityResult.Success<>(new Changes(List.of(new Write(path, "from anywhere")), List.of(),
                    "write anywhere", null), List.of(), Map.of());
        }
    }

    /** An independent tester certifies the version, as the certifier would on a passing report. */
    private void certifyAsTester(JournalCandidateCapabilities runtime, CapabilityReference reference)
            throws Exception {
        var tester = runtime.hostActor("test-tester", "Tester", ActorType.HUMAN, CapabilityCommandHandlers.CERTIFY, reference);
        var provider = runtime.provider(reference).orElseThrow();
        var implementation = runtime.implementation(provider);
        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), tester, Optional.empty(),
                runtime.storeCertificationReport("independent run passed".getBytes(UTF_8)), Instant.now());
        var now = Instant.now();
        var metadata = new CommandMetadata(UUID.randomUUID(), projectOf(runtime), null, runtime.journalRevision(), now);
        assertThat(runtime.govern(new Certify(metadata, reference, implementation.digest(),
                CapabilityDescriptorDigest.of(provider.descriptor()), report, now.plusSeconds(120)),
                new AuthorityContext(tester, now, "test"))).isInstanceOf(SubmissionResult.Committed.class);
    }

    private static UUID projectOf(JournalCandidateCapabilities runtime) {
        return ((ProjectKernel) ReflectionTestUtils.getField(runtime, "project")).projectId();
    }

    private CycleSteps engine(FileService files, JournalCandidateCapabilities runtime) throws Exception {
        var script = new EvolutionScript().answers(new EvolutionOutcome(List.of(), List.of(), "legacy fallback", ""));
        var agent = new CandidateCoordinator(script.briefing, script.builtIn, script.registrar, script.graph, new MutationApplier(files, mock(MutationSnapshotService.class)),
                mock(FingerprintService.class), mock(ProjectDiffService.class), mock(EvolutionGraphService.class),
                mock(EvaluationGraphFacade.class), mock(com.walpro.autobuilder.goal.GoalTree.class), new PromptTokenBudget(), com.walpro.autobuilder.testsupport.JournalStandIns.noProviderPath());
        ReflectionTestUtils.setField(agent, "candidateCapabilities", runtime);
        var eligibility = mock(ExecutionEligibilityExplainer.class);
        when(eligibility.canExecute(eq("evolution"), any())).thenReturn(true);
        return CycleStepsOf.strategy(List.of(agent),
                new AdaptiveExecutionStrategy(mock(DeliberationService.class), mock(DeliberationExecutionGate.class), eligibility, SignalAgings.plain()), eligibility);
    }

    private CycleContextData cycle(String name) {
        return CycleContextData.builder().cycleName(name).currentGoalId("root")
                .currentGoalDescription("Maintain a ledger").outputPath("output").build();
    }

    private void submit(JournalCandidateCapabilities runtime, ProjectKernel kernel, ActorId actor,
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
        /** T4-MM: what happens during the call, before the answer (a failure, an interruption, a snapshot of the journal). */
        private Runnable during = () -> { };
        private java.time.Duration longest = java.time.Duration.ofMinutes(2);

        private Writer(ContractVersion version) {
            contract = new CapabilityContract(new ContractReference(CONTRACT.input().id(), version),
                    new ContractReference(CONTRACT.output().id(), version));
        }

        @Override
        public CapabilityDescriptor descriptor() {
            return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("test", "ledger-writer"), new CapabilityVersion("1")),
                    "Ledger writer", Set.of(CapabilityTypes.ofCycle("evolution")), Set.of(), Set.of(contract),
                    Set.of(CandidateWrite.ARTIFACT_WRITE), Optional.of(VerificationProcedure.TASK_REPLAY));
        }

        @Override
        public java.time.Duration longestInvocation() {
            return longest;
        }

        @Override
        public CapabilityResult<Answer> execute(Request input, ExecutionContext context) {
            calls++;
            during.run();
            assertThat(input.files()).containsEntry("Ledger.txt", "baseline");
            assertThat(input.writablePaths()).containsExactly("Ledger.txt");
            assertThat(context.goalId()).isNotNull();
            return new CapabilityResult.Success<>(new Changes(List.of(new Write(path, "from provider")), List.of(),
                    "update ledger", null), List.of(), Map.of());
        }
    }
}
