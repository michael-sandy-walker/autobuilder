package com.walpro.autobuilder.kernel.domain;

import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A stable id derived from a namespace, the kind of thing it names and a source key: the same source always maps to the same id. */
public final class ScopedId {
    private ScopedId() {}

    public static UUID of(UUID namespace, String kind, String identity) {
        return UUID.nameUUIDFromBytes((namespace + "\n" + kind + "\n" + identity).getBytes(UTF_8));
    }
}
