package com.walpro.autobuilder.persistence;

import com.walpro.autobuilder.kernel.persistence.ArtifactStore;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/** Binds the journal and content store to one configured run root. */
public final class ProjectKernelStorage {
    public static final String JOURNAL_PATH = "meta/kernel/project-events.json";

    private final Path projectRoot;

    public ProjectKernelStorage(Path projectRoot) {
        this.projectRoot = projectRoot;
    }

    public FileEventJournal journal() throws IOException {
        Path path = projectRoot.toRealPath();
        for (String segment : JOURNAL_PATH.split("/")) {
            path = withoutSymlink(path.resolve(segment));
        }
        withoutSymlink(path.resolveSibling(path.getFileName() + ".lock"));
        return new FileEventJournal(path);
    }

    public ArtifactStore contentStore() throws IOException {
        Path content = projectRoot.toRealPath().resolve(JOURNAL_PATH).getParent().resolve("content");
        return new FileContentStore(withoutSymlink(content));
    }

    private static Path withoutSymlink(Path path) throws IOException {
        if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link in kernel storage path: " + path);
        return path;
    }
}
