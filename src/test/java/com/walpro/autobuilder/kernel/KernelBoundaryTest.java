package com.walpro.autobuilder.kernel;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/** Guards production import declarations. Fully qualified references in method bodies are outside this check. */
class KernelBoundaryTest {
    private static final Path SOURCES = Path.of("src/main/java/com/walpro/autobuilder");
    private static final String KERNEL = "com.walpro.autobuilder.kernel.";
    private static final Pattern IMPORT = Pattern.compile("(?m)^\\h*import\\s+(?:static\\s+)?([\\w.*]+)\\s*;");

    // T4-MB moves the journal codec and file adapter outside the kernel.
    private static final Set<String> JACKSON_FILES = Set.of(
            "kernel/persistence/FileEventJournal.java", "kernel/persistence/KernelPersistenceJson.java");

    // Remove an entry with its legacy caller when the owning slice crosses the capability boundary.
    private static final Set<String> APPLICATION_IMPORTS = Set.of(
            "agent/merge/MergeAgent.java -> " + KERNEL + "domain.mutation.MutationId",
            "core/engine/AgentCapabilityExecutor.java -> " + KERNEL + "domain.authority.ActorId",
            "core/engine/AgentCapabilityExecutor.java -> " + KERNEL + "domain.capability.CapabilityResult",
            "core/engine/AgentCapabilityExecutor.java -> " + KERNEL + "domain.execution.ExecutionAttemptId",
            "core/engine/AgentCapabilityExecutor.java -> " + KERNEL + "domain.execution.InvocationId",
            "core/engine/AgentCapabilityExecutor.java -> " + KERNEL + "domain.goal.GoalId",
            "goal/GoalPlannerService.java -> " + KERNEL + "event.goal.GoalDispositionRecorded.Kind");

    @Test
    void productionSourceImportsRespectTheKernelAndCapabilityBoundaries() throws IOException {
        var violations = new ArrayList<String>();
        var jacksonFiles = new TreeSet<String>();
        var applicationImports = new TreeSet<String>();
        try (var sources = Files.walk(SOURCES)) {
            for (Path source : sources.filter(path -> path.toString().endsWith(".java")).toList()) {
                String file = SOURCES.relativize(source).toString().replace('\\', '/');
                var imports = IMPORT.matcher(Files.readString(source));
                while (imports.find()) {
                    String name = imports.group(1);
                    String edge = file + " -> " + name;
                    if (file.startsWith("kernel/")) {
                        if (name.startsWith("com.fasterxml.jackson.")) jacksonFiles.add(file);
                        else if (!name.startsWith("java.") && !name.startsWith(KERNEL)) violations.add(edge);
                    } else if (file.startsWith("capability/api/")) {
                        if (!name.startsWith("java.") && !name.startsWith(KERNEL + "domain.")) violations.add(edge);
                    } else if (!file.startsWith("capability/") && name.startsWith(KERNEL)) {
                        applicationImports.add(edge);
                    }
                }
            }
        }
        assertThat(violations).as("prohibited kernel or capability API imports").isEmpty();
        assertThat(jacksonFiles).as("temporary kernel Jackson importers").containsExactlyInAnyOrderElementsOf(JACKSON_FILES);
        assertThat(applicationImports).as("temporary application imports of kernel types")
                .containsExactlyInAnyOrderElementsOf(APPLICATION_IMPORTS);
    }
}
