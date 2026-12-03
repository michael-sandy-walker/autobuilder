package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.service.FileService;

import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

final class LegacyKernelIdentity {
    private LegacyKernelIdentity() {}

    /**
     * The kernel's project identity follows the project's lineage ({@code meta/run-identity.json}), not its
     * folder: a project that is moved or copied together with {@code meta/} keeps its journal, and a reset,
     * which clears {@code meta/} and mints a new lineage, starts a new one.
     */
    static UUID projectId(RunIdentityService identity) {
        return UUID.nameUUIDFromBytes(("lineage\n" + identity.lineageId()).getBytes(UTF_8));
    }

    /** For callers built outside Spring: reads, or mints and persists, the lineage under the project root. */
    static RunIdentityService identityOf(FileService files) {
        return new RunIdentityService(files, new ObjectMapper());
    }

    static UUID scopedId(UUID namespace, String kind, String identity) {
        return UUID.nameUUIDFromBytes((namespace + "\n" + kind + "\n" + identity).getBytes(UTF_8));
    }
}
