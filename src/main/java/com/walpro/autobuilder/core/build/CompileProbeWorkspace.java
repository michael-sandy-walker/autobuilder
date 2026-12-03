package com.walpro.autobuilder.core.build;

import org.springframework.util.FileSystemUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileVisitResult;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;

/** A disposable copy of the output tree used for candidate builds. */
public final class CompileProbeWorkspace implements AutoCloseable {
    private final Path directory;

    private CompileProbeWorkspace(Path directory) {
        this.directory = directory;
    }

    static CompileProbeWorkspace copy(Path project, Path output) throws IOException {
        var root = project.toRealPath();
        var source = output.toRealPath();
        if (source.equals(root) || !source.startsWith(root) || !Files.isDirectory(source)) {
            throw new IOException("Expected an output directory inside the project");
        }
        var workspace = new CompileProbeWorkspace(Files.createTempDirectory(root, ".autobuilder-probe-"));
        try {
            Files.walkFileTree(source, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) throws IOException {
                    if (!dir.equals(source)) {
                        Files.createDirectory(workspace.directory.resolve(source.relativize(dir)));
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) throws IOException {
                    if (!attributes.isRegularFile()) {
                        throw new IOException("Unsupported file in compile-probe tree: " + source.relativize(file));
                    }
                    Files.copy(file, workspace.directory.resolve(source.relativize(file)),
                            java.nio.file.StandardCopyOption.COPY_ATTRIBUTES);
                    return FileVisitResult.CONTINUE;
                }
            });
            return workspace;
        } catch (IOException | RuntimeException e) {
            try {
                workspace.close();
            } catch (IOException cleanup) {
                e.addSuppressed(cleanup);
            }
            throw e;
        }
    }

    public Path directory() {
        return directory;
    }

    /** A subsequent build must not resolve a deleted or relocated type from old class files. */
    public void clearBuildOutputs(FileRoleClassifier roles) throws IOException {
        for (var module : ProjectLayout.moduleRoots(directory)) {
            if (!module.startsWith(directory)) throw new IOException("Build module outside candidate tree: " + module);
            if (!module.equals(directory)) validatePath(directory.toString(), directory.relativize(module).toString());
            try (var entries = Files.list(module)) {
                for (var entry : entries.toList()) {
                    if (roles.rolesOf(entry.getFileName().toString()).contains(FileRole.GENERATED_OUTPUT)) {
                        FileSystemUtils.deleteRecursively(entry);
                    }
                }
            }
        }
    }

    public static void validatePath(String tree, String path) throws IOException {
        var candidate = Path.of(path);
        if (candidate.isAbsolute() || candidate.normalize().startsWith("..")
                || !candidate.equals(candidate.normalize()) || candidate.normalize().toString().isBlank()
                || path.indexOf('\\') >= 0) {
            throw new IOException("Invalid compile-probe path: " + path);
        }
        var current = Path.of(tree);
        for (var segment : candidate) {
            current = current.resolve(segment);
            if (Files.isSymbolicLink(current)) {
                throw new IOException("Symbolic link in compile-probe path: " + path);
            }
        }
    }

    @Override
    public void close() throws IOException {
        FileSystemUtils.deleteRecursively(directory);
    }
}
