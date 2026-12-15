package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.testsupport.SourceRoots;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards production import declarations. Fully qualified references in method bodies are outside this check. */
class KernelBoundaryTest {
    private static final Path PACKAGE = Path.of("com/walpro/autobuilder");
    private static final String KERNEL = "com.walpro.autobuilder.kernel.";
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\h*import\\s+(?:static\\s+)?([\\w.*]+)\\s*;");

    /**
     * The kernel's public contract: application use cases submit its commands and read its decisions, domain types,
     * events and state. Its handlers, rules and storage stay behind it; the adapters (adapter/) and the capability API may use those.
     */
    private static final java.util.List<String> PUBLIC_CONTRACT = java.util.List.of(
            KERNEL + "KernelSubmissionService", KERNEL + "command.", KERNEL + "decision.", KERNEL + "domain.",
            KERNEL + "event.", KERNEL + "state.KernelSnapshot");

    @Test
    void productionSourceImportsRespectTheKernelAndCapabilityBoundaries() throws IOException {
        var violations = new ArrayList<String>();
        try (var sources = SourceRoots.mainJavaFiles().stream()) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String file = PACKAGE.relativize(SourceRoots.relative(source)).toString().replace('\\', '/');
                var imports = IMPORT.matcher(Files.readString(source));
                while (imports.find()) {
                    String name = imports.group(1);
                    String edge = file + " -> " + name;
                    if (file.startsWith("kernel/")) {
                        if (!name.startsWith("java.") && !name.startsWith(KERNEL)) violations.add(edge);
                    } else if (file.startsWith("capability/api/")) {
                        if (!name.startsWith("java.") && !name.startsWith(KERNEL + "domain.")) violations.add(edge);
                    } else if (file.startsWith("persistence/")) {
                        if (!name.startsWith("java.") && !name.startsWith("com.fasterxml.jackson.")
                                && !name.startsWith(KERNEL)) violations.add(edge);
                    } else if (!file.startsWith("capability/") && !file.startsWith("adapter/") && name.startsWith(KERNEL)
                            && PUBLIC_CONTRACT.stream().noneMatch(name::startsWith)) {
                        violations.add(edge);
                    }
                }
            }
        }
        assertThat(violations).as("prohibited kernel, capability API or storage adapter imports").isEmpty();
    }
}
