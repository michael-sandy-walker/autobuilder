package com.walpro.autobuilder.testsupport;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

/**
 * T4-MN: where Autobuilder's own sources are, now that they are split into Maven modules ({@code autobuilder-*}).
 * Tests that read the sources (architecture and contract checks) go through here instead of naming
 * {@code src/main/java}. Tests run from the repository root (surefire's working directory).
 */
public final class SourceRoots {

    private SourceRoots() {
    }

    /** Every module's {@code src/main/java}, in module order. */
    public static List<Path> main() {
        try (Stream<Path> modules = Files.list(Path.of("."))) {
            return modules.filter(m -> m.getFileName().toString().startsWith("autobuilder-"))
                    .filter(m -> Files.isRegularFile(m.resolve("pom.xml")))
                    .map(m -> m.resolve("src/main/java").normalize())
                    .filter(Files::isDirectory)
                    .sorted()
                    .toList();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Every main {@code .java} file of every module. */
    public static List<Path> mainJavaFiles() {
        return main().stream().flatMap(root -> {
            try (Stream<Path> files = Files.walk(root)) {
                return files.filter(p -> p.toString().endsWith(".java")).toList().stream();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }).toList();
    }

    /** The directory or file at {@code rel} (relative to {@code src/main/java}) in whichever module holds it. */
    public static Path main(String rel) {
        return main().stream().map(root -> root.resolve(rel)).filter(Files::exists).findFirst()
                .orElseThrow(() -> new IllegalStateException("no module holds " + rel));
    }

    /** The path of {@code file} relative to its module's {@code src/main/java} -- its package path. */
    public static Path relative(Path file) {
        var normal = file.normalize();
        return main().stream().filter(normal::startsWith).findFirst()
                .map(root -> root.relativize(normal))
                .orElseThrow(() -> new IllegalArgumentException(file + " is under no module's src/main/java"));
    }
}
