package com.walpro.autobuilder.persistence;

import com.walpro.autobuilder.kernel.domain.content.ContentDigest;
import com.walpro.autobuilder.kernel.domain.content.ContentId;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.persistence.ArtifactStore;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

import static java.nio.file.StandardCopyOption.ATOMIC_MOVE;
import static java.nio.file.StandardCopyOption.REPLACE_EXISTING;
import static java.nio.file.StandardOpenOption.READ;
import static java.nio.file.StandardOpenOption.WRITE;

/** Stores exact payload bytes under their SHA-256 identity. */
public final class FileContentStore implements ArtifactStore {

    private final Path directory;

    public FileContentStore(Path directory) {
        this.directory = directory.toAbsolutePath().normalize();
    }

    @Override
    public ContentReference store(InputStream content, String mediaType) {
        try {
            Files.createDirectories(directory);
            var temporary = Files.createTempFile(directory, "content-", ".tmp");
            try {
                var digest = sha256();
                var input = new DigestInputStream(content, digest);
                long size = Files.copy(input, temporary, REPLACE_EXISTING);
                var id = new ContentId(new ContentDigest("sha256", HexFormat.of().formatHex(digest.digest())));
                try (var channel = FileChannel.open(temporary, WRITE)) {
                    channel.force(true);
                }
                Files.move(temporary, path(id), ATOMIC_MOVE, REPLACE_EXISTING);
                try (var channel = FileChannel.open(directory, READ)) {
                    channel.force(true);
                }
                return new ContentReference(id, mediaType, size);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot store content in " + directory, e);
        }
    }

    @Override
    public InputStream retrieve(ContentReference reference) {
        var id = reference.id();
        try {
            return Files.newInputStream(path(id));
        } catch (IOException e) {
            throw new UncheckedIOException("Cannot retrieve content " + id, e);
        }
    }

    @Override
    public boolean exists(ContentReference reference) {
        return Files.isRegularFile(path(reference.id()));
    }

    private Path path(ContentId id) {
        var digest = id.value();
        if (!digest.algorithm().equals("sha256") || !digest.value().matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Expected a SHA-256 content ID");
        }
        return directory.resolve(digest.value());
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM does not support SHA-256", e);
        }
    }
}
