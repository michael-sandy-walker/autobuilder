package com.walpro.autobuilder.kernel.persistence;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jdk8.Jdk8Module;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.event.DomainEvent;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.mutation.MutationAccepted;
import com.walpro.autobuilder.kernel.event.mutation.MutationProposed;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.CREATE;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/**
 * Small journal adapter for prototype runs. Writers use a lock and replace the
 * journal atomically, so a reader sees either the whole batch or the prior log.
 * The storage directory must support file locks, atomic rename and directory sync.
 */
public final class FileEventJournal implements EventJournal {
    private static final Object WRITER_LOCK = new Object();
    private static final TypeReference<List<EventEnvelope>> EVENTS = new TypeReference<>() {};

    private final Path file;
    private final Path lockFile;
    private final ObjectMapper json = JsonMapper.builder()
            .disable(MapperFeature.AUTO_DETECT_IS_GETTERS)
            .addModule(new Jdk8Module())
            .addModule(new JavaTimeModule())
            .addMixIn(DomainEvent.class, StoredEvent.class)
            .addMixIn(ArtifactChange.class, StoredArtifactChange.class)
            .build();

    public FileEventJournal(Path file) {
        this.file = file.toAbsolutePath().normalize();
        this.lockFile = this.file.resolveSibling(this.file.getFileName() + ".lock");
    }

    @Override
    public Optional<CommitResult.Duplicate> findCommand(UUID commandId) {
        return findCommand(load(), commandId);
    }

    @Override
    public List<EventEnvelope> readAfter(long revision, int limit) {
        return load().stream().filter(event -> event.sequence() > revision).limit(limit).toList();
    }

    @Override
    public CommitResult appendAtomically(UUID commandId, long expectedRevision, List<EventEnvelope> events) {
        var batch = List.copyOf(events);
        if (batch.isEmpty()) {
            throw new IllegalArgumentException("Expected a non-empty event batch");
        }

        synchronized (WRITER_LOCK) {
            try {
                Files.createDirectories(file.getParent());
                try (var lockChannel = FileChannel.open(lockFile, CREATE, WRITE);
                     var ignored = lockChannel.lock()) {
                    var existing = load();
                    var duplicate = findCommand(existing, commandId);
                    if (duplicate.isPresent()) {
                        return duplicate.get();
                    }
                    long revision = existing.isEmpty() ? 0 : existing.getLast().sequence();
                    if (revision != expectedRevision) {
                        return new CommitResult.Conflict(expectedRevision, revision);
                    }
                    var actor = batch.getFirst().actor();
                    for (var event : batch) {
                        if (event.sequence() != ++revision || !commandId.equals(event.commandId())
                                || !actor.equals(event.actor())) {
                            throw new IllegalArgumentException("Invalid event batch");
                        }
                    }
                    var updated = new ArrayList<>(existing);
                    updated.addAll(batch);
                    replace(updated);
                    return new CommitResult.Committed(revision, batch);
                }
            } catch (IOException e) {
                throw new UncheckedIOException("Cannot commit kernel journal " + file, e);
            }
        }
    }

    private List<EventEnvelope> load() {
        try {
            return json.readValue(Files.readAllBytes(file), EVENTS);
        } catch (NoSuchFileException ignored) {
            return List.of();
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read kernel journal " + file, e);
        }
    }

    private Optional<CommitResult.Duplicate> findCommand(List<EventEnvelope> events, UUID commandId) {
        var batch = events.stream().filter(event -> commandId.equals(event.commandId())).toList();
        return batch.isEmpty() ? Optional.empty()
                : Optional.of(new CommitResult.Duplicate(batch.getLast().sequence(), batch));
    }

    private void replace(List<EventEnvelope> events) throws IOException {
        var temporary = Files.createTempFile(file.getParent(), "kernel-journal-", ".tmp");
        try {
            json.writerFor(EVENTS).writeValue(temporary.toFile(), events);
            try (var channel = FileChannel.open(temporary, WRITE)) {
                channel.force(true);
            }
            Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING);
            try (var directory = FileChannel.open(file.getParent(), READ)) {
                directory.force(true);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "payloadType")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = GoalCreated.class, name = "GoalCreated"),
            @JsonSubTypes.Type(value = MutationProposed.class, name = "MutationProposed"),
            @JsonSubTypes.Type(value = MutationAccepted.class, name = "MutationAccepted")
    })
    private interface StoredEvent {}

    @JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "changeType")
    @JsonSubTypes({
            @JsonSubTypes.Type(value = ArtifactCreation.class, name = "creation"),
            @JsonSubTypes.Type(value = ArtifactModification.class, name = "modification"),
            @JsonSubTypes.Type(value = ArtifactDeletion.class, name = "deletion")
    })
    private interface StoredArtifactChange {}
}
