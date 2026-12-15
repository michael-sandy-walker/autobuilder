package com.walpro.autobuilder.persistence;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.persistence.CommitResult;
import com.walpro.autobuilder.kernel.persistence.EventJournal;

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
    private static final ThreadLocal<Path> HELD_JOURNAL = new ThreadLocal<>();
    private static final TypeReference<List<EventEnvelope>> EVENTS = new TypeReference<>() {};

    private final Path file;
    private final Path lockFile;
    private final ObjectMapper json = KernelPersistenceJson.createMapper();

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
        batch.forEach(EventEnvelope::requireSupportedSchema);

        try {
            return withWriteLock(() -> append(commandId, expectedRevision, batch));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot commit kernel journal " + file, e);
        }
    }

    /**
     * Serializes filesystem integration effects and their decisions with all appends to this journal.
     * A command or publisher called inside the operation reuses the lock for the same journal.
     */
    public <T> T withWriteLock(WriteOperation<T> operation) throws IOException {
        synchronized (WRITER_LOCK) {
            var held = HELD_JOURNAL.get();
            if (lockFile.equals(held)) return operation.run();
            if (held != null) throw new IOException("Cannot lock another project journal during publication");
            Files.createDirectories(file.getParent());
            try (var lockChannel = FileChannel.open(lockFile, CREATE, WRITE);
                 var ignored = lockChannel.lock()) {
                HELD_JOURNAL.set(lockFile);
                try {
                    return operation.run();
                } finally {
                    HELD_JOURNAL.remove();
                }
            }
        }
    }

    @FunctionalInterface
    public interface WriteOperation<T> {
        T run() throws IOException;
    }

    private CommitResult append(UUID commandId, long expectedRevision, List<EventEnvelope> batch) throws IOException {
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

    private List<EventEnvelope> load() {
        try {
            return parse(readBytes());
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot read kernel journal " + file, e);
        }
    }

    /** The journal as stored; empty before the first append. */
    public byte[] readBytes() throws IOException {
        try {
            return Files.readAllBytes(file);
        } catch (NoSuchFileException ignored) {
            return new byte[0];
        }
    }

    /**
     * The events of bytes read by {@link #readBytes}, so a caller can key work on exactly what it parsed. Every read
     * and append passes here, so an event schema this build does not read is refused before anything uses or rewrites it.
     */
    public List<EventEnvelope> parse(byte[] bytes) throws IOException {
        if (bytes.length == 0) return List.of();
        List<EventEnvelope> events = json.readValue(bytes, EVENTS);
        events.forEach(EventEnvelope::requireSupportedSchema);
        return events;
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
}
