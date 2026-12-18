package com.walpro.autobuilder.core.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.build.RecurringDefectTracker;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * T4-CD slice 2: the run end report — written once per pause episode, ownership-checked on read,
 * rendered as an advisory prompt block that carries only what the live goal tree cannot say.
 */
class RunEndReportServiceTest {

    @TempDir
    Path tempDir;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private FileService fileService;
    private GoalFixture goalPlannerService;
    private RecurringDefectTracker tracker;
    private RunEndReportService service;

    @BeforeEach
    void setUp() {
        fileService = new FileService(tempDir.toString(), objectMapper);
        goalPlannerService = mock(GoalFixture.class);
        tracker = mock(RecurringDefectTracker.class);
        service = new RunEndReportService(fileService, com.walpro.autobuilder.testsupport.Tree.of(goalPlannerService), com.walpro.autobuilder.testsupport.Purpose.of(goalPlannerService), objectMapper);
        service.setRecurringDefectTracker(tracker);
        lenient().when(tracker.dominantDefect()).thenReturn(Optional.empty());
        lenient().when(goalPlannerService.getRemainingGoals()).thenReturn(List.of());
        lenient().when(goalPlannerService.getCompletedGoals()).thenReturn(List.of());
        lenient().when(goalPlannerService.getAbandonedGoals()).thenReturn(List.of());
        lenient().when(goalPlannerService.getCriteriaPassStatus(org.mockito.ArgumentMatchers.any(GoalEntity.class)))
                .thenReturn(Map.of());
    }

    private GoalEntity goal(String id, GoalStatus status, String description, List<String> criteria) {
        GoalEntity g = new GoalEntity(id, description, null, GoalType.SUBGOAL, "root-1");
        g.setStatus(status);
        if (criteria != null) {
            com.walpro.autobuilder.run.goal.LegacyGoalDefinition.put(g, "acceptanceCriteria", criteria);
        }
        return g;
    }

    private GoalEntity root(GoalStatus status) {
        GoalEntity g = new GoalEntity("root-1", "Evolve the app", null, GoalType.GOAL, null);
        g.setStatus(status);
        return g;
    }

    private CycleContextData context() {
        return CycleContextData.builder()
                .cycleName("cycle-77")
                .rejectionFeedback(List.of("the change does not persist the loan"))
                .build();
    }

    @Test
    void write_recordsTerminalDiagnosis() throws IOException {
        when(goalPlannerService.getRootGoal()).thenReturn(root(GoalStatus.GIVEN_UP));
        GoalEntity open = goal("g-1", GoalStatus.ACTIVE, "POST /loans returns 201", List.of("returns 201"));
        GoalEntity blocked = goal("g-2", GoalStatus.GIVEN_UP, "GET /loans lists loans", List.of("lists all loans"));
        GoalEntity cascade = goal("g-3", GoalStatus.GIVEN_UP, "bookkeeping child", null);
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(open));
        when(goalPlannerService.getAbandonedGoals()).thenReturn(List.of(blocked, cascade));
        when(tracker.dominantDefect()).thenReturn(Optional.of(
                new RecurringDefectTracker.DominantDefect("CANNOT_FIND_SYMBOL|LoanRepository", 0.8, 3, false)));

        service.write(context(), "exhaustion-runaway");

        var t = objectMapper.readValue(
                tempDir.resolve("meta/run-end-report.json").toFile(),
                RunEndReportService.RunEndReport.class);
        assertThat(t.terminalReason()).isEqualTo("exhaustion-runaway");
        assertThat(t.haltCycle()).isEqualTo("cycle-77");
        assertThat(t.rootGoalId()).isEqualTo("root-1");
        assertThat(t.rootStatus()).isEqualTo("GIVEN_UP");
        assertThat(t.openWork()).hasSize(1);
        assertThat(t.openWork().get(0).unmetCriteria()).containsExactly("returns 201");
        // only abandoned goals WITH recorded unmet criteria are blockers — cascade bookkeeping is not
        assertThat(t.abandonedBlockers()).hasSize(1);
        assertThat(t.abandonedBlockers().get(0).goalId()).isEqualTo("g-2");
        assertThat(t.dominantDefect().missingToken()).isEqualTo("LoanRepository");
        assertThat(t.lastRejectionReasons()).containsExactly("the change does not persist the loan");
    }

    @Test
    void write_bankedCriteriaAreNotUnmet() throws IOException {
        when(goalPlannerService.getRootGoal()).thenReturn(root(GoalStatus.ACTIVE));
        GoalEntity open = goal("g-1", GoalStatus.ACTIVE, "loans endpoints", List.of("returns 201", "returns 409"));
        when(goalPlannerService.getRemainingGoals()).thenReturn(List.of(open));
        when(goalPlannerService.getCriteriaPassStatus(open)).thenReturn(Map.of(1, true, 2, false));

        service.write(context(), "deadline");

        var t = objectMapper.readValue(
                tempDir.resolve("meta/run-end-report.json").toFile(),
                RunEndReportService.RunEndReport.class);
        assertThat(t.openWork().get(0).unmetCriteria()).containsExactly("returns 409");
    }

    @Test
    void write_claimsProvenance_onlyFromItsOwnEpisode() throws IOException {
        when(goalPlannerService.getRootGoal()).thenReturn(root(GoalStatus.GIVEN_UP));
        // provenance from the SAME episode (haltCycle matches the context)
        Files.createDirectories(tempDir.resolve("meta"));
        objectMapper.writeValue(tempDir.resolve("meta/preserved-artifact-provenance.json").toFile(),
                new PreservedArtifactService.Provenance("cycle-50", true, true,
                        "COMPILE_OK", "COMPILE_OK", 1, 7, "cycle-77", Instant.now()));

        service.write(context(), "exhaustion-runaway");

        var t = objectMapper.readValue(
                tempDir.resolve("meta/run-end-report.json").toFile(),
                RunEndReportService.RunEndReport.class);
        assertThat(t.preservedFromCycle()).isEqualTo("cycle-50");
        assertThat(t.preservedVerifiedBuild()).isEqualTo("COMPILE_OK");
    }

    @Test
    void write_parentProvenance_isNotClaimed() throws IOException {
        // A stale provenance (parent run's — haltCycle differs) must not be attributed to this run.
        when(goalPlannerService.getRootGoal()).thenReturn(root(GoalStatus.GIVEN_UP));
        Files.createDirectories(tempDir.resolve("meta"));
        objectMapper.writeValue(tempDir.resolve("meta/preserved-artifact-provenance.json").toFile(),
                new PreservedArtifactService.Provenance("cycle-50", true, true,
                        "COMPILE_OK", "COMPILE_OK", 1, 7, "cycle-of-the-parent", Instant.now()));

        service.write(context(), "goal-fulfilled");

        var t = objectMapper.readValue(
                tempDir.resolve("meta/run-end-report.json").toFile(),
                RunEndReportService.RunEndReport.class);
        assertThat(t.preservedFromCycle()).isNull();
        assertThat(t.preservedVerifiedBuild()).isNull();
    }

    @Test
    void write_neverThrows() {
        when(goalPlannerService.getRootGoal()).thenThrow(new RuntimeException("graph down"));
        service.write(context(), "deadline"); // must not propagate
        assertThat(tempDir.resolve("meta/run-end-report.json")).doesNotExist();
    }




}
