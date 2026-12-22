package com.walpro.autobuilder.util;

import java.io.IOException;
import java.io.UncheckedIOException;

/** The SHA-256 of a class's bytes: a build that changes the class changes the digest. */
public final class ClassDigest {
    private ClassDigest() {}

    public static String of(Class<?> type) {
        var resource = "/" + type.getName().replace('.', '/') + ".class";
        try (var bytes = type.getResourceAsStream(resource)) {
            if (bytes == null) throw new IllegalStateException("Cannot read " + resource);
            return HashingUtils.hashBytesSha256(bytes.readAllBytes());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The first 16 hex digits, enough to name a build of the class. */
    public static String shortOf(Class<?> type) {
        return of(type).substring(0, 16);
    }
}
