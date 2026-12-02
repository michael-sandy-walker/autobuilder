package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.integration.ArtifactReservation;
import com.walpro.autobuilder.kernel.domain.integration.ExecutionReceipt;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import com.walpro.autobuilder.kernel.persistence.KernelPersistenceJson;
import com.walpro.autobuilder.kernel.persistence.ReplayingStateRepository;
import com.walpro.autobuilder.kernel.port.ContentStore;
import com.walpro.autobuilder.kernel.state.KernelEventReducer;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Applies reserved revisions in a tree whose writers share the kernel journal lock.
 * A receipt is an executor report. An independent verifier still has to attest it.
 */
public final class FencedTreePublisher {
    private final Path output;
    private final FileEventJournal journal;
    private final ReplayingStateRepository state;
    private final ContentStore content;
    private final Clock clock;

    public FencedTreePublisher(
            Path output, FileEventJournal journal, KernelSnapshot seed, ContentStore content, Clock clock
    ) {
        this.output = output.toAbsolutePath().normalize();
        this.journal = journal;
        this.state = new ReplayingStateRepository(seed, journal, new KernelEventReducer());
        this.content = content;
        this.clock = clock;
    }

    public ExecutionReceipt publish(WriteRequest request) throws IOException {
        return journal.withWriteLock(() -> perform(request, false));
    }

    public ExecutionReceipt restoreBaseline(WriteRequest request) throws IOException {
        return journal.withWriteLock(() -> perform(request, true));
    }

    private ExecutionReceipt perform(WriteRequest request, boolean restoring) throws IOException {
        var snapshot = state.load();
        var integration = snapshot.integrations().get(request.integration());
        var requiredStatus = restoring ? IntegrationStatus.RECOVERY_REQUIRED : IntegrationStatus.IN_PROGRESS;
        if (integration == null || integration.status() != requiredStatus) {
            throw new IOException("Integration does not permit the requested write");
        }

        var reservations = new HashMap<ArtifactId, ArtifactReservation>();
        for (var reservation : integration.reservations()) {
            var id = reservation.artifactId();
            if (!reservation.equals(snapshot.reservations().get(id))
                    || !reservation.reservedFor().equals(request.worker())
                    || !Long.valueOf(reservation.fencingToken()).equals(request.tokens().get(id))) {
                throw new IOException("Stale or foreign artifact reservation");
            }
            checkDeadline(reservation, restoring);
            reservations.put(id, reservation);
        }
        if (!reservations.keySet().equals(request.tokens().keySet())) {
            throw new IOException("Fencing tokens must cover exactly the reserved artifacts");
        }

        var root = output.toRealPath();
        if (!root.equals(output) || !Files.isDirectory(root)) {
            throw new IOException("Expected a canonical publication root");
        }
        List<Write> writes = new ArrayList<>();
        for (var change : integration.proposal().changes().changes()) {
            var id = change.artifactId();
            var reservation = reservations.get(id);
            if (reservation == null) {
                throw new IOException("No reservation for artifact " + id);
            }
            var baseline = request.baselines().get(id);
            if (!reservation.expectedBaseVersion().equals(java.util.Optional.ofNullable(baseline)
                    .map(revision -> revision.reference().version()))
                    || (baseline != null && !baseline.reference().id().equals(id))) {
                throw new IOException("Baseline does not match the reservation");
            }

            var write = switch (change) {
                case ArtifactCreation creation ->
                        new Write(id, path(root, creation.artifact().name()), baseline, creation.candidate());
                case ArtifactModification modification ->
                        new Write(id, path(root, snapshot.artifacts().get(id).name()), baseline, modification.candidate());
                case ArtifactDeletion deletion ->
                        new Write(id, path(root, snapshot.artifacts().get(id).name()), baseline, null);
            };
            for (var existing : writes) {
                if (write.path().startsWith(existing.path()) || existing.path().startsWith(write.path())) {
                    throw new IOException("Conflicting paths in integration manifest");
                }
            }
            writes.add(write);
        }

        for (var write : writes) {
            verifyPreimage(write.path(), write.baseline(), write.candidate());
        }

        Map<ArtifactId, ArtifactReference> results = new HashMap<>();
        for (var write : writes) {
            var desired = restoring ? write.baseline() : write.candidate();
            var alternative = restoring ? write.candidate() : write.baseline();
            verifyPreimage(write.path(), desired, alternative);
            writeRevision(root, write.path(), desired, reservations.get(write.id()), restoring);
            if (desired != null) {
                results.put(write.id(), desired.reference());
            }
        }
        for (var write : writes) {
            checkDeadline(reservations.get(write.id()), restoring);
            if (!matches(write.path(), restoring ? write.baseline() : write.candidate())) {
                throw new IOException("Publication bytes differ from the reserved revision");
            }
        }
        var id = UUID.randomUUID();
        var report = KernelPersistenceJson.createMapper().writeValueAsBytes(new WriteReport(
                id, request.integration(), request.worker(), restoring, request.tokens(), results
        ));
        try {
            return new ExecutionReceipt(id, request.integration(), request.worker(), request.tokens(), results,
                    content.store(new ByteArrayInputStream(report), "application/json"), clock.instant());
        } catch (UncheckedIOException e) {
            throw new IOException("Unable to persist the publication receipt", e);
        }
    }

    private void checkDeadline(ArtifactReservation reservation, boolean restoring) throws IOException {
        if (!restoring && !clock.instant().isBefore(reservation.expiresAt())) {
            throw new IOException("Artifact reservation has expired");
        }
    }

    private void verifyPreimage(Path path, ArtifactRevision desired, ArtifactRevision alternative) throws IOException {
        if (!matches(path, desired) && !matches(path, alternative)) {
            throw new IOException("Unexpected bytes at reserved path " + path.getFileName());
        }
    }

    private boolean matches(Path path, ArtifactRevision revision) throws IOException {
        try {
            var attributes = Files.readAttributes(path, BasicFileAttributes.class, NOFOLLOW_LINKS);
            if (revision == null || !attributes.isRegularFile()) {
                return false;
            }
            if (attributes.size() != revision.content().sizeBytes()) {
                return false;
            }
            try (var bytes = Files.newInputStream(path, READ, NOFOLLOW_LINKS)) {
                return digestMatches(bytes.readAllBytes(), revision);
            }
        } catch (NoSuchFileException ignored) {
            return revision == null;
        }
    }

    private Path path(Path root, String name) throws IOException {
        var relative = Path.of(name);
        if (relative.isAbsolute() || relative.normalize().toString().isBlank()
                || relative.startsWith("..") || !relative.equals(relative.normalize()) || name.indexOf('\\') >= 0) {
            throw new IOException("Expected a canonical artifact path");
        }
        var current = root;
        for (var segment : relative) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in publication path");
            }
        }
        return current;
    }

    private void writeRevision(
            Path root, Path path, ArtifactRevision desired, ArtifactReservation reservation, boolean restoring
    ) throws IOException {
        if (matches(path, desired)) {
            return;
        }
        if (desired == null) {
            checkDeadline(reservation, restoring);
            Files.delete(path);
            syncDirectory(path.getParent());
            return;
        }
        byte[] bytes;
        try (var stored = content.retrieve(desired.content().id())) {
            bytes = stored.readAllBytes();
        } catch (UncheckedIOException e) {
            throw new IOException("Unable to read reserved artifact content", e);
        }
        if (bytes.length != desired.content().sizeBytes() || !digestMatches(bytes, desired)) {
            throw new IOException("Stored content does not match the reserved revision");
        }
        checkDeadline(reservation, restoring);
        Files.createDirectories(path.getParent());
        var temp = Files.createTempFile(path.getParent(), ".kernel-write-", ".tmp");
        try {
            Files.write(temp, bytes);
            try (var channel = FileChannel.open(temp, WRITE)) {
                channel.force(true);
            }
            checkDeadline(reservation, restoring);
            Files.move(temp, path, ATOMIC_MOVE, REPLACE_EXISTING);
            for (var parent = path.getParent(); parent.startsWith(root); parent = parent.getParent()) {
                syncDirectory(parent);
                if (parent.equals(root)) break;
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    private void syncDirectory(Path directory) throws IOException {
        try (var channel = FileChannel.open(directory, READ)) {
            channel.force(true);
        }
    }

    private boolean digestMatches(byte[] bytes, ArtifactRevision revision) throws IOException {
        var digest = revision.content().digest();
        if (!"sha256".equals(digest.algorithm())) {
            throw new IOException("Unsupported artifact digest algorithm: " + digest.algorithm());
        }
        try {
            return digest.value().equals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM does not support SHA-256", e);
        }
    }

    public record WriteRequest(
            IntegrationId integration, ActorId worker, Map<ArtifactId, Long> tokens,
            Map<ArtifactId, ArtifactRevision> baselines
    ) {
        public WriteRequest {
            tokens = Map.copyOf(tokens);
            baselines = Map.copyOf(baselines);
        }
    }

    private record Write(ArtifactId id, Path path, ArtifactRevision baseline, ArtifactRevision candidate) {}

    private record WriteReport(
            UUID id, IntegrationId integration, ActorId worker, boolean baselineRestored,
            Map<ArtifactId, Long> tokens, Map<ArtifactId, ArtifactReference> results
    ) {}
}
