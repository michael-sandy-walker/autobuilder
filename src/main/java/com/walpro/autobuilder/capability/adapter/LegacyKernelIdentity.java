package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;

import java.util.UUID;

import static java.nio.charset.StandardCharsets.UTF_8;

final class LegacyKernelIdentity {
    /** What made a repaired candidate: the compile probe's fixes, run by the loop on a candidate it did not write. */
    static final CapabilityReference COMPILE_REPAIR = new CapabilityReference(
            new CapabilityId("autobuilder", "compile-repair"), new CapabilityVersion("1"));

    private LegacyKernelIdentity() {}

    /** The author of a repaired candidate; the candidate it repaired keeps its own author. */
    static ActorId repairAuthor(UUID project) {
        return new ActorId(scopedId(project, "actor", "compile-repair"));
    }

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
        return com.walpro.autobuilder.kernel.domain.ScopedId.of(namespace, kind, identity);
    }
}
