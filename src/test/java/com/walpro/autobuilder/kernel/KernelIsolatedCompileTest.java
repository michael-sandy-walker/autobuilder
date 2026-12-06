package com.walpro.autobuilder.kernel;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T4-MB: the kernel compiles with the JDK alone. Unlike {@link KernelBoundaryTest}, which reads import lines, this
 * compiles every kernel source against an empty class path and source path, so a fully qualified reference or a type
 * reached through another package fails here too.
 */
class KernelIsolatedCompileTest {

    private static final Path KERNEL = Path.of("src/main/java/com/walpro/autobuilder/kernel");

    @Test
    void theKernelCompilesAgainstTheJdkAlone(@TempDir Path classPath, @TempDir Path sourcePath, @TempDir Path output)
            throws IOException {
        List<Path> sources;
        try (var files = Files.walk(KERNEL)) {
            sources = files.filter(file -> file.toString().endsWith(".java")).toList();
        }
        assertThat(sources).as("kernel sources").isNotEmpty();

        var compiler = ToolProvider.getSystemJavaCompiler();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fileManager = compiler.getStandardFileManager(diagnostics, null, null)) {
            var units = fileManager.getJavaFileObjectsFromPaths(sources);
            var options = List.of("-classpath", classPath.toString(), "-sourcepath", sourcePath.toString(),
                    "-d", output.toString(), "-proc:none", "-implicit:none");
            boolean compiled = compiler.getTask(null, fileManager, diagnostics, options, null, units).call();

            assertThat(compiled).as("kernel compile errors: %s", diagnostics.getDiagnostics()).isTrue();
        }
    }
}
