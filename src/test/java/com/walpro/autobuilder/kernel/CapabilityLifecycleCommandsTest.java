package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.authority.AuthorityVerifier;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.command.KernelCommand;
import com.walpro.autobuilder.kernel.command.capability.CapabilityCommands.*;
import com.walpro.autobuilder.kernel.decision.SubmissionResult;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.authority.*;
import com.walpro.autobuilder.kernel.domain.capability.*;
import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.contract.*;
import com.walpro.autobuilder.kernel.domain.evidence.*;
import com.walpro.autobuilder.kernel.domain.policy.RegisteredPolicyEngine;
import com.walpro.autobuilder.kernel.handler.capability.CapabilityCommandHandlers;
import com.walpro.autobuilder.kernel.invariant.InvariantEngine;
import com.walpro.autobuilder.kernel.persistence.FileContentStore;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;

class CapabilityLifecycleCommandsTest {
    @TempDir Path directory;
    private final UUID project = UUID.randomUUID();
    private final Instant now = Instant.EPOCH.plusSeconds(10);
    private final ActorId developer = ActorId.random();
    private final ActorId certifier = ActorId.random();
    private final ActorId operator = ActorId.random();
    private final CapabilityReference reference = new CapabilityReference(
            new CapabilityId("test", "writer"), new CapabilityVersion("1"));
    private final ArtifactReference implementation = new ArtifactReference(ArtifactId.random(), new ArtifactVersion("1"));
    private final ContentDigest digest = new ContentDigest("sha256", "a".repeat(64));
    private final ContractReference contract = new ContractReference(ContractId.random(), new ContractVersion("1"));
    private final CapabilityDescriptor descriptor = new CapabilityDescriptor(reference, "Write entries",
            Set.of(new CapabilityType("test", "write", 1)), Set.of(), Set.of(new CapabilityContract(contract, contract)), Set.of());

    @Test
    void promotionRequiresIndependentChecksAndReplaysExpirationAndRevocation() {
        var kernel = kernel();
        assertThat(submit(kernel, developer, metadata -> new Register(metadata, descriptor, implementation, digest)))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel.snapshot().capabilities().get(reference).eligibleAt(now)).isFalse();
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, UUID.randomUUID(), "approved")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, developer, digest)).isInstanceOf(SubmissionResult.Denied.class);
        assertThat(certify(kernel, certifier, new ContentDigest("sha256", "b".repeat(64))))
                .isInstanceOf(SubmissionResult.Denied.class);

        assertThat(certify(kernel, certifier, digest)).isInstanceOf(SubmissionResult.Committed.class);
        var certified = kernel.snapshot().capabilities().get(reference);
        var certificate = certified.certification().orElseThrow();
        assertThat(certified.eligibleAt(now)).isFalse();
        assertThat(submit(kernel, certifier, metadata -> new Promote(metadata, reference, certificate.certificationId(), "approved")))
                .isInstanceOf(SubmissionResult.Denied.class);
        assertThat(submit(kernel, operator, metadata -> new Promote(metadata, reference, certificate.certificationId(), "approved")))
                .isInstanceOf(SubmissionResult.Committed.class);

        var replayed = kernel();
        assertThat(replayed.snapshot().capabilities().get(reference).eligibleAt(now)).isTrue();
        assertThat(replayed.snapshot().capabilities().get(reference).eligibleAt(now.plusSeconds(90))).isFalse();
        assertThat(replayed.snapshot().evidence().keySet()).containsAll(certificate.certificationEvidence());
        assertThat(submit(replayed, operator, metadata -> new Revoke(metadata, reference, "Withdraw writer")))
                .isInstanceOf(SubmissionResult.Committed.class);
        assertThat(kernel().snapshot().capabilities().get(reference).status()).isEqualTo(CapabilityStatus.REVOKED);
        assertThat(certify(replayed, certifier, digest)).isInstanceOf(SubmissionResult.Denied.class);
    }

    private SubmissionResult certify(KernelSubmissionService kernel, ActorId actor, ContentDigest checked) {
        var content = new FileContentStore(directory.resolve("content")).store(
                new ByteArrayInputStream("independent test report".getBytes(StandardCharsets.UTF_8)), "text/plain");
        var report = new Evidence(EvidenceId.random(), CapabilityCommandHandlers.CERTIFICATION_REPORT,
                new EvidenceSubject.CapabilitySubject(reference), Map.of(implementation.id(), implementation.version()),
                actor, Optional.empty(), content, now);
        return submit(kernel, actor, metadata -> new Certify(metadata, reference, checked,
                CapabilityDescriptorDigest.of(descriptor), report, now.plusSeconds(90)));
    }

    private KernelSubmissionService kernel() {
        var grants = new HashMap<GrantId, AuthorityGrant>();
        var scope = new ResourceScope(Set.of(CapabilityCommandHandlers.resource(reference)));
        for (var actor : List.of(developer, certifier, operator)) {
            for (var permission : List.of(CapabilityCommandHandlers.REGISTER, CapabilityCommandHandlers.CERTIFY,
                    CapabilityCommandHandlers.PROMOTE, CapabilityCommandHandlers.REVOKE)) {
                var id = new GrantId(UUID.randomUUID());
                grants.put(id, new AuthorityGrant(id, actor, operator, permission, scope, Instant.EPOCH, Instant.MAX));
            }
        }
        var actors = Map.of(developer, actor(developer), certifier, actor(certifier), operator, actor(operator));
        var state = new KernelSnapshot(0, Map.of(), Set.of(), Map.of(), Map.of(), Map.of(), List.of(), List.of(),
                Map.of(), Map.of(), Map.of(), Map.of(), actors, grants, Set.of());
        return new KernelSubmissionService(state, new FileEventJournal(directory.resolve("journal.json")),
                new AuthorityVerifier((command, unused) -> CapabilityCommandHandlers.access(command)),
                new InvariantEngine(List.of()), new RegisteredPolicyEngine(List.of()), CapabilityCommandHandlers.all());
    }

    private Actor actor(ActorId id) {
        return new Actor(id, id.toString(), ActorType.HUMAN, Set.of(), true);
    }

    private SubmissionResult submit(KernelSubmissionService kernel, ActorId actor,
                                    Function<CommandMetadata, KernelCommand> command) {
        return kernel.submit(command.apply(new CommandMetadata(UUID.randomUUID(), project, null, kernel.snapshot().revision(), now)),
                new AuthorityContext(actor, now, "test"));
    }
}
