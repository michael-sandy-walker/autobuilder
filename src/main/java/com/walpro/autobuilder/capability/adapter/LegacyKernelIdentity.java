package com.walpro.autobuilder.capability.adapter;

import java.nio.file.Path;
import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

final class LegacyKernelIdentity {
    private LegacyKernelIdentity() {}

    static UUID projectId(Path canonicalRoot) {
        return UUID.nameUUIDFromBytes(canonicalRoot.toString().getBytes(UTF_8));
    }

    static UUID scopedId(UUID namespace, String kind, String identity) {
        return UUID.nameUUIDFromBytes((namespace + "\n" + kind + "\n" + identity).getBytes(UTF_8));
    }
}
