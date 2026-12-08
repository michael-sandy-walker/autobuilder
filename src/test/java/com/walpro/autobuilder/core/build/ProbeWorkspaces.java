package com.walpro.autobuilder.core.build;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Test support: a disposable probe workspace for agents whose compile probe is stubbed. */
public final class ProbeWorkspaces {

    private ProbeWorkspaces() {
    }

    /** An empty workspace copied from {@code dir/output}. */
    public static CompileProbeWorkspace empty(Path dir) throws IOException {
        return CompileProbeWorkspace.copy(dir, Files.createDirectories(dir.resolve("output")));
    }

    /** Stubs {@code probe} (a mock) to open a fresh empty workspace under {@code root} for each evaluation. */
    public static void serveEmpty(CompileProbeService probe, Path root) {
        try {
            org.mockito.Mockito.lenient().when(probe.openWorkspace(org.mockito.ArgumentMatchers.any()))
                    .thenAnswer(call -> empty(root));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
