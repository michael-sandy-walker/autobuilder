package com.walpro.autobuilder.kernel;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

class GoalKernelArchitectureTest {
    private static final Path SOURCES = Path.of("src/main/java/com/walpro/autobuilder");

    @Test
    void kernelImportsOnlyJavaAndGoalValueTypes() throws IOException {
        var imports = Pattern.compile("(?m)^import (.*);");
        List<String> prohibited = new ArrayList<>();
        for (Path file : javaFiles(SOURCES.resolve("kernel"))) {
            var matcher = imports.matcher(Files.readString(file));
            while (matcher.find()) {
                String name = matcher.group(1);
                if (!name.startsWith("java.") && !name.startsWith("com.walpro.autobuilder.kernel.")
                        && !name.equals("com.walpro.autobuilder.goal.GoalStatus")
                        && !name.equals("com.walpro.autobuilder.goal.SubsumptionReason")
                        && !name.equals("com.walpro.autobuilder.goal.ClaimRefutation")) {
                    prohibited.add(file.getFileName() + ": " + name);
                }
            }
        }
        assertThat(prohibited).isEmpty();
    }

    @Test
    void callersUseTheGoalServiceForLiveStatusAndEvidenceWrites() throws IOException {
        var directWrite = Pattern.compile(
                "\\.setStatus\\(GoalStatus\\.|\\.mark(?:Completed|GivenUp)\\(\\)"
                        + "|getMetadata\\(\\)\\.(?:put|remove)\\(\"(?:criteriaPassStatus|criteriaFailStreak|mergeCount|plannedOnce|criteriaBinding|consecutiveSuppressedEvictions|closureEdgeReopens)\"");
        List<String> violations = new ArrayList<>();
        for (Path file : javaFiles(SOURCES)) {
            String name = file.getFileName().toString();
            if (name.equals("GoalPlannerService.java") || name.equals("GoalEntity.java")) continue;
            var matcher = directWrite.matcher(Files.readString(file));
            if (matcher.find()) violations.add(file + ": " + matcher.group());
        }
        assertThat(violations).isEmpty();
    }

    @Test
    void lifecycleCommandsEnterThroughTheKnownApplicationAdapters() throws IOException {
        var commands = Pattern.compile("\\.(?:applyGoalProgress|transitionGoal|saveCriteriaPassStatus"
                + "|verifyAndPromoteBeforePause|autoCompleteRootIfSatisfied|repairCurrentSubGoalIfStale"
                + "|promoteSatisfiedLeaves|reactivateGoal|activateSubGoal|setCurrentSubGoal"
                + "|rescopeResidueSubGoal|divideExhaustedSubGoal|injectGraduationMicroSubgoals|exhaustParentIfStuck)\\(");
        Set<String> adapters = Set.of("AutobuilderService.java", "CycleExecutor.java", "GoalExplorerService.java",
                "PlannerAgent.java", "BlockerSubgoalInjector.java", "GoalConsolidationService.java",
                "CycleContextCoordinator.java", "RootConvergenceTracker.java", "GoalPlannerService.java");
        List<Path> unexpected = new ArrayList<>();
        for (Path file : javaFiles(SOURCES)) {
            if (!adapters.contains(file.getFileName().toString())
                    && commands.matcher(Files.readString(file)).find()) {
                unexpected.add(file);
            }
        }
        assertThat(unexpected).isEmpty();
    }

    private static List<Path> javaFiles(Path directory) throws IOException {
        try (var files = Files.walk(directory)) {
            return files.filter(file -> file.toString().endsWith(".java")).toList();
        }
    }
}
