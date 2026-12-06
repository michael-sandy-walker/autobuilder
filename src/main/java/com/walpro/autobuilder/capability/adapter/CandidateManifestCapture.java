package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.kernel.domain.artifact.Artifact;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactRevision;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactType;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactVersion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChangeSet;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Translates observed project files into exact candidate revisions for shadow
 * evaluation. The base is the captured set of current artifact revisions.
 */
public final class CandidateManifestCapture {

    static final ArtifactType FILE_TYPE = new ArtifactType("autobuilder", "project-file", 1);

    private final ArtifactStore contentStore;

    public CandidateManifestCapture(ArtifactStore contentStore) {
        this.contentStore = contentStore;
    }

    public ArtifactId artifactId(UUID projectId, String relativePath) {
        return artifactIdentity(projectId, relativePath);
    }

    static ArtifactId artifactIdentity(UUID projectId, String relativePath) {
        requireCanonicalPath(relativePath);
        var name = Objects.requireNonNull(projectId) + "\n" + relativePath;
        return new ArtifactId(UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8)));
    }

    /** Assigns a reproducible initial revision to bytes observed in a legacy output tree. */
    public ArtifactRevision captureBaseline(
            UUID projectId, String path, byte[] bytes, ActorId observer, Instant at
    ) {
        return revision(artifactId(projectId, path), null, store(bytes), observer, at);
    }

    /**
     * Both maps represent the same tracked scope. A path missing from the
     * candidate map is a deletion. Identical bytes produce no change.
     */
    public Optional<ArtifactChangeSet> capture(
            UUID projectId,
            Map<String, ArtifactRevision> base,
            Map<String, byte[]> candidate,
            ActorId author,
            Instant capturedAt
    ) {
        var paths = new TreeSet<>(base.keySet());
        paths.addAll(candidate.keySet());
        var changes = new ArrayList<ArtifactChange>();
        for (String path : paths) {
            var id = artifactId(projectId, path);
            var previous = base.get(path);
            if (previous != null && !previous.reference().id().equals(id)) {
                throw new IllegalArgumentException("Base revision belongs to another artifact: " + path);
            }
            if (!candidate.containsKey(path)) {
                changes.add(new ArtifactDeletion(previous.reference()));
                continue;
            }

            var content = store(candidate.get(path));
            if (previous != null && previous.content().id().equals(content.id())) {
                continue;
            }
            var next = revision(id, previous, content, author, capturedAt);
            if (previous == null) {
                changes.add(new ArtifactCreation(new Artifact(id, FILE_TYPE, path, Optional.empty(), Map.of()), next));
            } else {
                changes.add(new ArtifactModification(previous.reference(), next));
            }
        }
        return changes.isEmpty() ? Optional.empty() : Optional.of(new ArtifactChangeSet(changes));
    }

    private ContentReference store(byte[] bytes) {
        return contentStore.store(new ByteArrayInputStream(bytes), "application/octet-stream");
    }

    private ArtifactRevision revision(
            ArtifactId id, ArtifactRevision previous, ContentReference content, ActorId author, Instant at
    ) {
        var digest = content.digest();
        var parent = previous == null ? "" : previous.reference().version().value();
        var material = parent.length() + ":" + parent + ":" + digest.algorithm() + ":" + digest.value();
        var version = new ArtifactVersion("sha256:" + digest(material));
        var predecessors = previous == null ? Set.<ArtifactReference>of() : Set.of(previous.reference());
        return new ArtifactRevision(new ArtifactReference(id, version), content, predecessors, author, at);
    }

    private String digest(String material) {
        try {
            var hash = MessageDigest.getInstance("SHA-256").digest(material.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM does not support SHA-256", e);
        }
    }

    private static void requireCanonicalPath(String relativePath) {
        var path = Path.of(relativePath);
        if (relativePath.isBlank() || relativePath.indexOf('\\') >= 0 || path.isAbsolute()
                || path.startsWith("..") || relativePath.equals(".")
                || !relativePath.equals(path.normalize().toString().replace(java.io.File.separatorChar, '/'))) {
            throw new IllegalArgumentException("Expected a canonical project-relative path: " + relativePath);
        }
    }
}
