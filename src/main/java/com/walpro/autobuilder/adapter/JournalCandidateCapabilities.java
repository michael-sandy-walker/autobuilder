package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.capability.api.ResourceBudget;
import com.walpro.autobuilder.settings.CapabilityExecutionProperties;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Certify;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Start;
import com.walpro.autobuilder.kernel.command.capability.CapabilityExecutionCommands.Finish;
import com.walpro.autobuilder.kernel.command.mutation.ProposeMutationCommand;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionAttemptId;
import com.walpro.autobuilder.kernel.domain.execution.ExecutionStatus;
import com.walpro.autobuilder.kernel.domain.execution.InvocationId;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.authority.ActorRegistered;
import com.walpro.autobuilder.kernel.event.authority.AuthorityGranted;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityExecutionHandlers;
import com.walpro.autobuilder.kernel.handler.mutation.ProposeMutationHandler;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.persistence.FileContentStore;
import com.walpro.autobuilder.persistence.FileEventJournal;
import com.walpro.autobuilder.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import com.walpro.autobuilder.util.HashingUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

import static com.walpro.autobuilder.adapter.KernelIdentity.scopedId;
import static java.nio.charset.StandardCharsets.UTF_8;

/** Binds installed candidate providers to journal admission and the existing evaluation path. */
@Slf4j
@Component
public final class JournalCandidateCapabilities {
    private final ProjectKernel project;
    private final CandidateRecords observations;
    private final CapabilityExecutionProperties config;
    private final List<CandidateCapability> providers;
    private final CandidateCapability builtIn;
    private final ProviderJars jars;

    /**
     * @param providers the candidate providers in the application; {@code builtIn} among them is Autobuilder's own,
     *                  which the host installs itself and asks last, the others need registration, certification and
     *                  promotion by the configured actors
     * @param jars      T4-MO: providers proposed as jars, governed like the others
     */
    @org.springframework.beans.factory.annotation.Autowired
    public JournalCandidateCapabilities(ProjectKernel project, CandidateRecords observations,
                                        CapabilityExecutionProperties config, List<CandidateCapability> providers,
                                        com.walpro.autobuilder.agent.evolution.BuiltInEvolution builtIn,
                                        ProviderJars jars) {
        this.project = project;
        this.observations = observations;
        this.config = config;
        this.builtIn = builtIn;
        this.jars = jars;
        this.providers = providers.stream().filter(provider -> provider != builtIn)
                .sorted(Comparator.comparing(provider -> key(provider.descriptor().reference()))).toList();
        if (this.providers.stream().map(provider -> provider.descriptor().reference()).distinct().count() != this.providers.size()) {
            throw new IllegalArgumentException("Duplicate installed candidate capability version");
        }
    }

    public JournalCandidateCapabilities(ProjectKernel project, CandidateRecords observations,
                                        CapabilityExecutionProperties config, List<CandidateCapability> providers) {
        this(project, observations, config, providers, null, ProviderJars.none());
    }

    /**
     * The installed providers in order: the application's own, then those proposed as jars. A jar provider claiming a
     * version the application already has is left out.
     */
    private List<CandidateCapability> installed() {
        var all = new ArrayList<>(providers);
        var references = new HashSet<CapabilityReference>();
        all.forEach(provider -> references.add(provider.descriptor().reference()));
        for (var loaded : jars.loaded()) {
            if (references.add(loaded.provider().descriptor().reference())) all.add(loaded.provider());
        }
        return all;
    }

    /** Accepts governance requests from a trusted host adapter using provisioned kernel actors and grants. */
    public SubmissionResult govern(KernelCommand command, AuthorityContext authority) throws IOException {
        if (CapabilityCommandHandlers.access(command).isEmpty()) throw new IllegalArgumentException("Expected a capability governance command");
        if (!project.projectId().equals(command.metadata().correlationId())) {
            throw new IllegalArgumentException("Capability governance concerns another project");
        }
        if (command instanceof Certify certify && certify.report() != null && certify.report().payload() != null) {
            var report = certify.report().payload();
            try (var bytes = project.contentStore().retrieve(report)) {
                if (!HashingUtils.hashBytesSha256(bytes.readAllBytes()).equals(report.digest().value())) {
                    throw new IOException("Certification report does not match its stored content");
                }
            }
        }
        return runtime(project.journal()).submit(command, authority);
    }

    public ContentReference storeCertificationReport(byte[] report) throws IOException {
        return project.contentStore().store(new ByteArrayInputStream(report), "text/plain");
    }

    public long journalRevision() throws IOException {
        return project.committedRevision();
    }

    public Optional<RegisteredCapability> registered(CapabilityReference reference) throws IOException {
        return Optional.ofNullable(project.view().state().capabilities().get(reference));
    }

    /**
     * T4-MO slice 3: the operator's decisions on a version, each taken by the {@code operator} actor through the
     * kernel -- which refuses it when the operator proposed or certified that version under that role, when the
     * certificate does not hold, or when the version's status does not allow it. Empty when done, else why not.
     */
    public Optional<String> promote(CapabilityReference reference, String rationale) throws IOException {
        var registered = registered(reference);
        if (registered.isEmpty()) return Optional.of("this version is not registered");
        if (registered.get().certification().isEmpty()) return Optional.of("this version has no certificate");
        var certificate = registered.get().certification().get().certificationId();
        return decide(reference, CapabilityCommandHandlers.PROMOTE, metadata ->
                new com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Promote(metadata, reference,
                        certificate, rationale));
    }

    /** Takes the version out of selection, reversibly: a later rollback can resume it while its certificate holds. */
    public Optional<String> withdraw(CapabilityReference reference, String rationale) throws IOException {
        return decide(reference, CapabilityCommandHandlers.REVOKE, metadata ->
                new com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Suspend(metadata, reference, rationale));
    }

    /** Takes the version out for good. */
    public Optional<String> revoke(CapabilityReference reference, String rationale) throws IOException {
        return decide(reference, CapabilityCommandHandlers.REVOKE, metadata ->
                new com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Revoke(metadata, reference, rationale));
    }

    /**
     * Puts a withdrawn or superseded version back into selection; the version selected until now steps aside. Its jar
     * must still be in the capabilities folder, or nothing could be selected.
     */
    public Optional<String> rollBackTo(CapabilityReference reference, String rationale) throws IOException {
        if (jars.of(reference).isEmpty() && providers.stream().noneMatch(p -> p.descriptor().reference().equals(reference))) {
            return Optional.of("the jar of this version is not in the capabilities folder");
        }
        return decide(reference, CapabilityCommandHandlers.PROMOTE, metadata ->
                new com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Resume(metadata, reference, rationale));
    }

    private Optional<String> decide(CapabilityReference reference, Permission permission,
                                    java.util.function.Function<CommandMetadata, KernelCommand> command) throws IOException {
        if (registered(reference).isEmpty()) return Optional.of("this version is not registered");
        var operator = hostActor("operator", "Operator", ActorType.HUMAN, permission, reference);
        var now = Instant.now();
        var result = govern(command.apply(new CommandMetadata(UUID.randomUUID(), project.projectId(), null,
                journalRevision(), now)), new AuthorityContext(operator, now, "operator"));
        if (!(result instanceof SubmissionResult.Denied denied)) return Optional.empty();
        var status = registered(reference).map(registered -> registered.status().name()).orElse("unknown");
        return Optional.of(denied.rejection().violations().stream().map(violation -> switch (violation.code()) {
            case CAPABILITY_NOT_CERTIFIED -> "this version has no certificate that holds now";
            case INSUFFICIENT_AUTHORITY -> "the operator may not decide this for this version";
            case INVALID_STATE_TRANSITION -> "not possible while the version is " + status;
            case INVALID_COMMAND -> "a reason is needed";
            default -> violation.message();
        }).distinct().collect(Collectors.joining("; ")));
    }


    /** T4-MO: the evidence that records where a proposed provider came from. */
    public static final com.walpro.autobuilder.kernel.domain.evidence.EvidenceType PROVENANCE =
            new com.walpro.autobuilder.kernel.domain.evidence.EvidenceType("autobuilder", "capability-provenance", 1);

    /** One provider of a proposed jar, and what became of it: registered, or why not. */
    public record Proposal(CapabilityReference reference, String jar, String jarDigest, Optional<String> sourceRevision,
                           Optional<String> refused) {}

    /** Where a registered provider came from, as its proposal recorded it. */
    public record Provenance(String jar, String jarDigest, Optional<String> sourceRevision, String proposedBy,
                             Instant proposedAt) {}

    /**
     * T4-MO: proposes the providers in the capabilities folder's jar {@code name}. Each is registered in the project
     * journal as {@code proposer}'s candidate, pinned to the jar's digest and its descriptor, with its provenance
     * recorded as evidence about it. Registration makes nothing selectable: certification and promotion by others come
     * after it. A provider in the host's own namespace, or of a version the application already has, is refused.
     */
    public List<Proposal> proposeJar(String name, String proposer) throws IOException {
        if (proposer == null || proposer.isBlank()) throw new IllegalArgumentException("A proposal names who proposes it");
        var proposals = new ArrayList<Proposal>();
        for (var loaded : jars.load(name)) {
            proposals.add(new Proposal(loaded.provider().descriptor().reference(), loaded.jar(), loaded.digest(),
                    loaded.sourceRevision(), register(loaded, proposer.strip())));
        }
        return proposals;
    }

    /** T4-MO: every provider version the project journal holds, the built-in's included. */
    public Collection<RegisteredCapability> registeredCapabilities() throws IOException {
        if (project.journal().readAfter(0, 1).isEmpty()) return List.of();
        return project.view().state().capabilities().values();
    }

    /** T4-MO: the capabilities folder and its jars. */
    public ProviderJars jars() {
        return jars;
    }

    /** The provenance a proposal recorded for {@code reference}; empty for the host's own providers. */
    public Optional<Provenance> provenance(CapabilityReference reference) throws IOException {
        var state = project.view().state();
        var recorded = state.evidence().values().stream()
                .filter(evidence -> evidence.type().equals(PROVENANCE))
                .filter(evidence -> evidence.subject() instanceof com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject.CapabilitySubject subject
                        && subject.capability().equals(reference))
                .findFirst();
        if (recorded.isEmpty()) return Optional.empty();
        try (var bytes = project.contentStore().retrieve(recorded.get().payload())) {
            return Optional.of(KernelPersistenceJson.createMapper().readValue(bytes.readAllBytes(), Provenance.class));
        }
    }

    private Optional<String> register(ProviderJars.Loaded loaded, String proposer) throws IOException {
        var descriptor = loaded.provider().descriptor();
        var reference = descriptor.reference();
        if ("autobuilder".equals(reference.id().value().namespace())) {
            return Optional.of("the namespace autobuilder is the host's own");
        }
        if (providers.stream().anyMatch(provider -> provider.descriptor().reference().equals(reference))) {
            return Optional.of("the application already has this version");
        }
        if (registered(reference).isPresent()) {
            return Optional.of("this version is already registered; a changed provider is proposed as a new version");
        }
        var proposerActor = hostActor("capability-proposer:" + proposer, "Capability proposer " + proposer,
                ActorType.HUMAN, CapabilityCommandHandlers.REGISTER, reference);
        var implementation = implementation(loaded.provider());
        var now = Instant.now();
        var result = govern(new com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.Register(
                        new CommandMetadata(UUID.randomUUID(), project.projectId(), null, journalRevision(), now),
                        descriptor, implementation.artifact(), implementation.digest()),
                new AuthorityContext(proposerActor, now, "capability-proposal"));
        if (result instanceof SubmissionResult.Denied denied) {
            return Optional.of(String.valueOf(denied.rejection().violations()));
        }
        recordProvenance(reference, implementation, proposerActor,
                new Provenance(loaded.jar(), loaded.digest(), loaded.sourceRevision(), proposer, now));
        return Optional.empty();
    }

    /**
     * T4-MO: an actor the host speaks for in capability governance -- a proposer, the certifier -- registered once,
     * with {@code permission} for {@code reference} only.
     */
    ActorId hostActor(String name, String displayName, ActorType type, Permission permission,
                      CapabilityReference reference) throws IOException {
        var actor = new ActorId(scopedId(project.projectId(), "actor", name));
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var snapshot = project.view().state();
            var bootstrap = journal.readAfter(0, 1).getFirst().actor();
            var events = new ArrayList<DomainEvent>();
            if (!snapshot.actors().containsKey(actor)) {
                events.add(new ActorRegistered(new Actor(actor, displayName, type, Set.of(), true)));
            }
            var grant = new GrantId(scopedId(actor.value(), "capability-grant:" + permission.operation(), key(reference)));
            if (!snapshot.authorityGrants().containsKey(grant)) {
                events.add(new AuthorityGranted(new AuthorityGrant(grant, actor, bootstrap, permission,
                        new ResourceScope(Set.of(CapabilityCommandHandlers.resource(reference))), Instant.EPOCH, Instant.MAX)));
            }
            appendBootstrapEvents(journal, snapshot.revision(), UUID.randomUUID(), events);
            return null;
        });
        return actor;
    }

    /** T4-MO: records evidence about a capability that no command carries -- its provenance, a refused certification. */
    void recordEvidence(com.walpro.autobuilder.kernel.domain.evidence.Evidence evidence) throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            appendBootstrapEvents(journal, project.view().state().revision(), UUID.randomUUID(),
                    List.of(new com.walpro.autobuilder.kernel.event.evidence.EvidenceRecorded(evidence)));
            return null;
        });
    }

    /** T4-MO: stores a capability record's bytes, returning what evidence points at. */
    ContentReference storeContent(byte[] bytes, String mediaType) throws IOException {
        return project.contentStore().store(new ByteArrayInputStream(bytes), mediaType);
    }

    private void recordProvenance(CapabilityReference reference, Implementation implementation, ActorId proposer,
                                  Provenance provenance) throws IOException {
        var stored = project.contentStore().store(new ByteArrayInputStream(
                KernelPersistenceJson.createMapper().writeValueAsBytes(provenance)), "application/json");
        var evidence = new com.walpro.autobuilder.kernel.domain.evidence.Evidence(
                com.walpro.autobuilder.kernel.domain.evidence.EvidenceId.random(), PROVENANCE,
                new com.walpro.autobuilder.kernel.domain.evidence.EvidenceSubject.CapabilitySubject(reference),
                Map.of(implementation.artifact().id(), implementation.artifact().version()), proposer, Optional.empty(),
                stored, provenance.proposedAt());
        recordEvidence(evidence);
    }

    /** Identity of the installed class that is admitted by registration and independent testing. */
    public record Implementation(ArtifactReference artifact, ContentDigest digest) {}

    public Implementation implementation(CandidateCapability provider) throws IOException {
        // T4-MO: a provider proposed as a jar is the whole jar -- every class and resource in it.
        var jar = jars.of(provider);
        if (jar.isPresent()) {
            var digest = new ContentDigest("sha256", jar.get().digest());
            var id = new ArtifactId(scopedId(project.projectId(), "capability-implementation", key(provider.descriptor().reference())));
            return new Implementation(new ArtifactReference(id, new ArtifactVersion(digest.value())), digest);
        }
        var type = provider.getClass();
        var classResource = "/" + type.getName().replace('.', '/') + ".class";
        try (var bytes = type.getResourceAsStream(classResource)) {
            if (bytes == null) throw new IOException("Cannot read implementation " + classResource);
            var digest = new ContentDigest("sha256", HashingUtils.hashBytesSha256(bytes.readAllBytes()));
            var id = new ArtifactId(scopedId(project.projectId(), "capability-implementation", key(provider.descriptor().reference())));
            return new Implementation(new ArtifactReference(id, new ArtifactVersion(digest.value())), digest);
        }
    }

    /** A provider's answer, and the journal proposal its changes became, when they became one. */
    public record Answered(CandidateCapability.Answer answer, UUID observation) {}

    /**
     * Offers the host's request to the eligible installed providers in turn, then to the built-in. An installed
     * provider's answer is taken only when its changes are admitted; the built-in's is taken whatever it is, admitted
     * or not. Empty when nothing could be asked: no journal goal for this cycle, or no eligible provider.
     */
    public Optional<Answered> propose(CycleContextData input, CandidateCapability.Request host) throws IOException {
        if (input.cycleName() == null || input.lastAttemptId() == null) return Optional.empty();
        var legacyGoal = input.currentSubGoalId() == null ? input.currentGoalId() : input.currentSubGoalId();
        if (legacyGoal == null || project.journal().readAfter(0, 1).isEmpty()) return Optional.empty();
        if (builtIn != null) installBuiltIn();
        var before = project.view();
        var goal = new GoalId(scopedId(before.projectId(), "goal", legacyGoal));
        if (!before.state().isGoalActive(goal)) return Optional.empty();
        var selections = select(before.state());
        if (selections.isEmpty()) return Optional.empty();
        var publishedInputs = project.checkPublishedInputs(before);
        var files = project.publishedFileContents(before);
        var definition = before.state().goals().get(goal);
        // T4-MO: the task as the providers are asked it, for certifying a candidate provider on it later.
        new CandidateTasks(project).record(new CandidateTasks.Task(host.cycle(), legacyGoal,
                definition.specification().objective(),
                definition.requiredCriteria().stream().map(criterion -> criterion.description()).toList(),
                host.evidence(), host.divergent(), host.retry(), before.state().revision(), Instant.now()));
        for (var selected : selections) {
            var request = new CandidateCapability.Request(definition.specification().objective(),
                    definition.requiredCriteria().stream().map(criterion -> criterion.description()).toList(),
                    selected.wholeProject() ? host.files() : files, selected.paths(), host.divergent(), host.evidence(),
                    host.cycle(), host.projectDirectory(), host.retry());
            var answered = ask(selected, before, publishedInputs, input, legacyGoal, goal, request);
            if (answered.isPresent()) return answered;
        }
        return Optional.empty();
    }

    /** One provider asked under its own attempt; empty when an installed provider gave nothing the journal admitted. */
    private Optional<Answered> ask(Selection selected, JournalView before, Map<String, String> publishedInputs,
                                   CycleContextData input, String legacyGoal, GoalId goal,
                                   CandidateCapability.Request request) throws IOException {
        var journal = project.journal();
        var attempt = journal.withWriteLock(() -> start(journal, before.projectId(), goal, selected));
        if (attempt.isEmpty()) return Optional.empty();
        var invocation = attempt.orElseThrow();
        var timeBudget = Duration.between(Instant.now(), invocation.deadline());
        var budget = new ResourceBudget(timeBudget.isNegative() ? Duration.ZERO : timeBudget, Long.MAX_VALUE, Long.MAX_VALUE);
        var scope = new ExecutionContext(InvocationId.random(), invocation.id(), goal,
                selected.registered().executor(), invocation.deadline(), budget);
        var status = ExecutionStatus.FAILED;
        try {
            var output = selected.provider().execute(request, scope);
            if (output instanceof CapabilityResult.Failure<CandidateCapability.Answer> failure) {
                log.info("Capability {} declined work: {}", selected.reference(), failure.errorCode());
                return Optional.empty();
            }
            var answer = ((CapabilityResult.Success<CandidateCapability.Answer>) output).output();
            UUID observation = null;
            if (answer instanceof CandidateCapability.Changes changes) {
                observation = journal.withWriteLock(() -> admit(journal, before, publishedInputs, input,
                        legacyGoal, invocation, selected, changes)).orElse(null);
            }
            if (observation != null || answer instanceof CandidateCapability.NothingToChange) status = ExecutionStatus.SUCCEEDED;
            if (observation == null && !selected.wholeProject()) {
                log.info("Capability {} proposed nothing the journal admitted", selected.reference());
                return Optional.empty();
            }
            return Optional.of(new Answered(answer, observation));
        } finally {
            // T4-MM: a call that ended because its thread was interrupted was cancelled, not failed. The flag is cleared
            // while the attempt is recorded (an interrupted thread cannot be trusted with file I/O) and set again after.
            boolean interrupted = Thread.interrupted();
            var finished = interrupted && status == ExecutionStatus.FAILED ? ExecutionStatus.CANCELLED : status;
            try {
                journal.withWriteLock(() -> {
                    var kernel = runtime(journal);
                    var at = Instant.now();
                    requireCommit(kernel.submit(new Finish(metadata(kernel, before.projectId(), at), invocation.id(),
                            finished, finished.name()), new AuthorityContext(invocation.orchestrator(), at, "adaptive-execution")));
                    return null;
                });
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
        }
    }

    /**
     * The host's own built-in, recorded as installed for this build: registered, certified by the host for as long as
     * this build runs and promoted, its executor an actor of its own. An earlier build's version is revoked; a version
     * someone revoked stays revoked.
     */
    private void installBuiltIn() throws IOException {
        var journal = project.journal();
        journal.withWriteLock(() -> {
            var snapshot = project.view().state();
            var descriptor = builtIn.descriptor();
            var reference = descriptor.reference();
            var effects = new ArrayList<DomainEvent>();
            for (var registered : snapshot.capabilities().values()) {
                var other = registered.descriptor().reference();
                if (other.id().equals(reference.id()) && !other.equals(reference)
                        && registered.status() != CapabilityStatus.REVOKED && registered.status() != CapabilityStatus.RETIRED) {
                    effects.add(new com.walpro.autobuilder.kernel.event.capability.CapabilityRevoked(other, Set.of(),
                            "Replaced by build " + reference.version().value()));
                }
            }
            if (!snapshot.capabilities().containsKey(reference)) {
                var host = journal.readAfter(0, 1).getFirst().actor();
                var installed = implementation(builtIn);
                var executor = new ActorId(scopedId(project.projectId(), "actor", "built-in:" + key(reference)));
                var descriptorDigest = CapabilityDescriptorDigest.of(descriptor);
                var at = Instant.now();
                var certification = new CapabilityCertification(scopedId(project.projectId(), "certification", key(reference)),
                        reference, installed.digest(), descriptorDigest, Set.of(), Set.of(), host, at, Instant.MAX);
                effects.add(new ActorRegistered(new Actor(executor, descriptor.description(), ActorType.CAPABILITY, Set.of(), true)));
                effects.add(new com.walpro.autobuilder.kernel.event.capability.CapabilityRegistered(new RegisteredCapability(
                        descriptor, installed.artifact(), installed.digest(), descriptorDigest, host, executor,
                        CapabilityStatus.REGISTERED, Optional.empty())));
                effects.add(new com.walpro.autobuilder.kernel.event.capability.CapabilityCertified(certification));
                effects.add(new com.walpro.autobuilder.kernel.event.capability.CapabilityPromoted(new CapabilityPromotion(
                        reference, certification.certificationId(), host, Set.of(),
                        "Autobuilder's own evolution, installed with this build", at)));
            }
            appendBootstrapEvents(journal, snapshot.revision(), scopedId(project.projectId(), "command",
                    "install-built-in:" + key(reference) + ":" + snapshot.revision()), effects);
            return null;
        });
    }

    /** The installed providers whose journal registration matches the code here, in order, then the built-in. */
    private List<Selection> select(KernelSnapshot snapshot) throws IOException {
        var now = Instant.now();
        var selections = new ArrayList<Selection>();
        for (var provider : installed()) {
            var paths = Set.copyOf(config.getWritablePaths().getOrDefault(key(provider.descriptor().reference()), List.of()));
            if (!paths.isEmpty()) eligible(snapshot, provider, now, paths, false).ifPresent(selections::add);
        }
        if (builtIn != null) eligible(snapshot, builtIn, now, Set.of(), true).ifPresent(selections::add);
        return selections;
    }

    private Optional<Selection> eligible(KernelSnapshot snapshot, CandidateCapability provider, Instant now,
                                         Set<String> paths, boolean wholeProject) throws IOException {
        var descriptor = provider.descriptor();
        var reference = descriptor.reference();
        var registered = snapshot.capabilities().get(reference);
        if (registered == null || !registered.eligibleAt(now)
                || !descriptor.provides().contains(AgentCapability.role("evolution"))
                || !descriptor.contracts().contains(CandidateCapability.CONTRACT)
                || !descriptor.requires().isEmpty()
                || !descriptor.permissions().equals(Set.of(CandidateWrite.ARTIFACT_WRITE))
                || !registered.descriptorDigest().equals(CapabilityDescriptorDigest.of(descriptor))) return Optional.empty();
        var installed = implementation(provider);
        if (!installed.artifact().equals(registered.implementation()) || !installed.digest().equals(registered.implementationDigest())) {
            return Optional.empty();
        }
        return Optional.of(new Selection(provider, reference, registered, paths, wholeProject));
    }

    private Optional<Invocation> start(FileEventJournal journal, UUID projectId, GoalId goal, Selection selected) throws IOException {
        var kernel = runtime(journal);
        var snapshot = kernel.snapshot();
        var current = snapshot.capabilities().get(selected.reference());
        if (!selected.registered().equals(current) || !snapshot.isGoalActive(goal)) return Optional.empty();
        var orchestrator = new ActorId(scopedId(projectId, "actor", "adaptive-capability-strategy"));
        ensureOrchestratorGrant(journal, snapshot, orchestrator, goal);
        var now = Instant.now();
        closeAbandonedAttempts(kernel, projectId, orchestrator, now);
        var id = ExecutionAttemptId.random();
        var expires = current.certification().orElseThrow().validUntil();
        var longest = now.plus(selected.provider().longestInvocation());
        var deadline = longest.isBefore(expires) ? longest : expires;
        WriteScope writable = selected.wholeProject() ? new WriteScope.WholeProject()
                : new WriteScope.Artifacts(selected.paths().stream()
                        .map(path -> CandidateManifestCapture.artifactIdentity(projectId, path)).collect(Collectors.toSet()));
        var started = kernel.submit(new Start(metadata(kernel, projectId, now), id, goal, selected.reference(), writable, deadline),
                new AuthorityContext(orchestrator, now, "adaptive-execution"));
        return started instanceof SubmissionResult.Committed ? Optional.of(new Invocation(id, orchestrator, deadline)) : Optional.empty();
    }

    /**
     * T4-MM: the attempts this orchestrator started that never reported back -- the JVM ended during the call, so the
     * {@code finally} that records the outcome never ran -- are closed once their deadline has passed; the kernel
     * records them {@code TIMED_OUT}. Calls run one at a time, so an attempt still {@code RUNNING} here and past its
     * deadline is one nobody will finish.
     */
    private void closeAbandonedAttempts(KernelSubmissionService kernel, UUID projectId, ActorId orchestrator, Instant now) {
        for (var attempt : List.copyOf(kernel.snapshot().attempts().values())) {
            if (attempt.status() != ExecutionStatus.RUNNING) continue;
            var grant = kernel.snapshot().authorityGrants().get(new GrantId(attempt.id().value()));
            if (grant == null || !grant.grantedBy().equals(orchestrator) || now.isBefore(grant.expiresAt())) continue;
            var closed = kernel.submit(new Finish(metadata(kernel, projectId, now), attempt.id(), ExecutionStatus.FAILED,
                    "never reported back before its deadline"), new AuthorityContext(orchestrator, now, "adaptive-execution"));
            if (closed instanceof SubmissionResult.Denied denied) {
                log.warn("An abandoned capability attempt {} could not be closed: {}", attempt.id().value(), denied.rejection());
            } else {
                log.info("Closed capability attempt {}: it never reported back before its deadline", attempt.id().value());
            }
        }
    }

    private void ensureOrchestratorGrant(FileEventJournal journal, KernelSnapshot snapshot, ActorId orchestrator, GoalId goal) {
        var grantId = new GrantId(scopedId(goal.value(), "grant", "adaptive-capability-strategy"));
        if (snapshot.authorityGrants().containsKey(grantId)) return;
        var actor = journal.readAfter(0, 1).getFirst().actor();
        var resource = CapabilityExecutionHandlers.goalResource(goal);
        var effects = new ArrayList<DomainEvent>();
        if (!snapshot.actors().containsKey(orchestrator)) {
            effects.add(new ActorRegistered(new Actor(orchestrator, "Adaptive capability execution", ActorType.ORCHESTRATOR, Set.of(), true)));
        }
        effects.add(new AuthorityGranted(new AuthorityGrant(grantId, orchestrator, actor, CapabilityExecutionHandlers.MANAGE_EXECUTION,
                new ResourceScope(Set.of(resource)), Instant.EPOCH, Instant.MAX)));
        var command = scopedId(goal.value(), "command", "enable-adaptive-capability-execution");
        appendBootstrapEvents(journal, snapshot.revision(), command, effects);
    }

    private void appendBootstrapEvents(FileEventJournal journal, long revision, UUID command, List<DomainEvent> effects) {
        if (effects.isEmpty()) return;
        var bootstrap = journal.readAfter(0, 1).getFirst();
        var events = new ArrayList<EventEnvelope>();
        long sequence = revision;
        var at = Instant.now();
        for (var effect : effects) {
            events.add(EventEnvelope.current(EventId.random(), command, bootstrap.correlationId(), Optional.empty(),
                    ++sequence, bootstrap.actor(), at, effect));
        }
        journal.appendAtomically(command, revision, events);
    }

    /** The journal proposal the changes became, under the attempt's grant; empty when the journal does not admit them. */
    private Optional<UUID> admit(FileEventJournal journal, JournalView before,
                                 Map<String, String> publishedInputs, CycleContextData input, String legacyGoal,
                                 Invocation invocation, Selection selected, CandidateCapability.Changes proposed) throws IOException {
        var paths = new TreeSet<String>();
        for (var write : proposed.writes()) {
            if (!paths.add(write.path())) return refused(selected, "it writes " + write.path() + " twice");
        }
        var both = new TreeSet<>(paths);
        both.retainAll(proposed.deletes());
        if (!both.isEmpty()) return refused(selected, "it both writes and deletes " + String.join(", ", both));
        if (new HashSet<>(proposed.deletes()).size() != proposed.deletes().size()) {
            return refused(selected, "it deletes a file twice");
        }
        paths.addAll(proposed.deletes());
        if (paths.isEmpty()) return refused(selected, "it changes no file");
        if (!selected.wholeProject() && !selected.paths().containsAll(paths)) {
            return refused(selected, "it changes files outside its permitted paths");
        }
        var current = project.view();
        var goal = new GoalId(scopedId(before.projectId(), "goal", legacyGoal));
        if (!Objects.equals(before.state().goals().get(goal), current.state().goals().get(goal))
                || !before.state().artifacts().equals(current.state().artifacts())
                || !publishedInputs.equals(project.checkPublishedInputs(current))) {
            return refused(selected, "the goal or the published tree changed while it worked");
        }

        var store = project.contentStore();
        var capture = new CandidateManifestCapture(store);
        var bases = new HashMap<String, ArtifactRevision>();
        for (var path : paths) {
            var revision = current.publishedRevisions().get(capture.artifactId(current.projectId(), path));
            if (revision != null) bases.put(path, revision);
        }
        if (!bases.keySet().containsAll(proposed.deletes())) return refused(selected, "it deletes a file the journal has not published");
        var writes = new TreeMap<String, byte[]>();
        proposed.writes().forEach(write -> writes.put(write.path(), write.content().getBytes(UTF_8)));
        var author = selected.registered().executor();
        var at = Instant.now();
        var changes = capture.capture(current.projectId(), bases, writes, author, at);
        if (changes.isEmpty()) return refused(selected, "every file it writes already says that");

        var kernel = runtime(journal);
        var id = MutationId.random();
        var rationale = proposed.rationale() == null ? "Capability candidate" : proposed.rationale();
        var submitted = kernel.submit(new ProposeMutationCommand(metadata(kernel, current.projectId(), at), id,
                        goal, invocation.id(), changes.orElseThrow(), rationale),
                new AuthorityContext(author, at, "scoped-capability-execution"));
        if (submitted instanceof SubmissionResult.Denied denied) return refused(selected, "the kernel refused it: " + denied.rejection());

        var directory = observations.storageDirectory();
        var shadow = new FileContentStore(directory.resolve("content"));
        for (var base : bases.values()) LegacyProjectImport.copy(base.content(), store, shadow);
        for (var change : changes.orElseThrow().changes()) {
            switch (change) {
                case ArtifactCreation creation -> LegacyProjectImport.copy(creation.candidate().content(), store, shadow);
                case ArtifactModification modification -> LegacyProjectImport.copy(modification.candidate().content(), store, shadow);
                default -> { }
            }
        }
        observations.writeObservation(directory.resolve(id.value() + ".json"),
                new CandidateRecords.Observation(id.value(), current.projectId(), legacyGoal, input.lastAttemptId(),
                        at, bases, changes.orElseThrow(), null));
        return Optional.of(id.value());
    }

    /** A candidate the journal does not admit, and why: the one line an operator reads to tell a refusal from a loss. */
    private static Optional<UUID> refused(Selection selected, String why) {
        log.info("Journal refused the candidate of {}: {}", key(selected.reference()), why);
        return Optional.empty();
    }

    private KernelSubmissionService runtime(FileEventJournal journal) {
        var handlers = new ArrayList<>(CapabilityCommandHandlers.all());
        handlers.addAll(CapabilityExecutionHandlers.all());
        handlers.add(new ProposeMutationHandler());
        return new KernelSubmissionService(KernelSnapshot.empty(), journal,
                new AuthorityVerifier((command, snapshot) -> CapabilityCommandHandlers.access(command)
                        .or(() -> CapabilityExecutionHandlers.access(command, snapshot))),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), handlers);
    }

    private static CommandMetadata metadata(KernelSubmissionService kernel, UUID project, Instant now) {
        return new CommandMetadata(UUID.randomUUID(), project, null, kernel.snapshot().revision(), now);
    }

    static String key(CapabilityReference reference) {
        return reference.id().value() + "@" + reference.version().value();
    }

    private static void requireCommit(SubmissionResult result) throws IOException {
        if (result instanceof SubmissionResult.Denied denied) throw new IOException("Capability command refused: " + denied.rejection());
    }

    /** A provider the journal lets run now: an installed one with its configured paths, or the built-in over the whole project. */
    private record Selection(CandidateCapability provider, CapabilityReference reference, RegisteredCapability registered,
                             Set<String> paths, boolean wholeProject) {}
    private record Invocation(ExecutionAttemptId id, ActorId orchestrator, Instant deadline) {}
}
