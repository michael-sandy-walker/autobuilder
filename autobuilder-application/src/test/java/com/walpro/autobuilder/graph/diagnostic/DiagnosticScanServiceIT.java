package com.walpro.autobuilder.graph.diagnostic;

import com.walpro.autobuilder.graph.SharedNeo4jTestContainer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T1-GW: the scan no longer reports an evaluation as missing after an evolution. Inside a cycle the evaluation is
 * simply next; across cycles the engine itself keeps an unjudged candidate in evaluation (from the cycle's own state),
 * and the graph does not record the outcomes that settle one without an evaluation (#NoDiff, a refused repeat). In
 * Cypher, so tested on a real graph.
 */
@Testcontainers
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DiagnosticScanServiceIT {

    private static final String SUBGOAL = "goal-sub-t1gw";

    @DynamicPropertySource
    static void neo4jProps(DynamicPropertyRegistry registry) {
        registry.add("file.base-path", () -> "./test-root");
        registry.add("spring.data.neo4j.uri", SharedNeo4jTestContainer.NEO4J::getBoltUrl);
        registry.add("spring.data.neo4j.username", () -> "neo4j");
        registry.add("spring.data.neo4j.password", () -> "test-password");
    }

    @Autowired
    private Driver driver;

    @Autowired(required = false)
    private Neo4jClient neo4jClient;

    @Autowired(required = false)
    private DiagnosticScanService scan;

    @BeforeEach
    void cleanData() {
        Assumptions.assumeTrue(neo4jClient != null && scan != null, "Neo4j beans not present; skipping.");
        try (Session s = driver.session()) {
            s.run("MATCH (n) DETACH DELETE n").consume();
        }
    }

    private void action(String type, String cycle, String at) {
        try (Session s = driver.session()) {
            s.run("CREATE (:Action {type: $type, attemptId: $cycle, targetsGoalId: $sub, timestamp: datetime($at)})",
                    Map.of("type", type, "cycle", cycle, "sub", SUBGOAL, "at", at)).consume();
        }
    }

    private void action(String type, String status, String cycle, String at) {
        try (Session s = driver.session()) {
            s.run("CREATE (:Action {type: $type, status: $status, attemptId: $cycle, targetsGoalId: $sub, timestamp: datetime($at)})",
                    Map.of("type", type, "status", status, "cycle", cycle, "sub", SUBGOAL, "at", at)).consume();
        }
    }

    private java.util.Optional<DiagnosticMatch> evaluationWithoutChangeMatch(String scanningCycle) {
        return scan.scan("goal-root", SUBGOAL, scanningCycle, 30).matches().stream()
                .filter(m -> m.diagnosticId().equals("diag_eval_thrashing_no_change")).findFirst();
    }

    private boolean evaluationWithoutEvolution(String scanningCycle) {
        return evaluationWithoutChangeMatch(scanningCycle).isPresent();
    }

    private void threeEvaluations() {
        action("evaluation", "ACCEPTED", "cycle-1", "2026-11-18T20:01:00Z");
        action("evaluation", "ACCEPTED", "cycle-2", "2026-11-18T20:03:00Z");
        action("evaluation", "ACCEPTED", "cycle-3", "2026-11-18T20:05:00Z");
    }

    // T1-HI: A2 counts only evolutions that proposed a change.

    @Test
    void evaluationsWhoseEvolutionsAllAnsweredNoDiff_areEvaluationsWithoutEvolution() {
        action("evolution", "NO_DIFF", "cycle-1", "2026-11-18T20:00:00Z");
        action("evolution", "NO_DIFF", "cycle-2", "2026-11-18T20:02:00Z");
        threeEvaluations();
        DiagnosticMatch match = evaluationWithoutChangeMatch("cycle-3").orElseThrow();
        // the evolutions ran and answered that nothing needs to change: the finding says that, not "no evolution"
        assertThat(match.name()).isEqualTo("Repeated evaluation without a proposed change");
        assertThat(match.observation()).startsWith("evalCount=3, evolutionAnswersWithNoChange=2, lastEval=");
    }

    @Test
    void evaluationsWithNoEvolutionAtAll_reportZeroNoChangeAnswers() {
        threeEvaluations();
        assertThat(evaluationWithoutChangeMatch("cycle-3").orElseThrow().observation())
                .startsWith("evalCount=3, evolutionAnswersWithNoChange=0, lastEval=");
    }

    @Test
    void oneEvolutionThatProposedFiles_stillCounts() {
        action("evolution", "NO_DIFF", "cycle-1", "2026-11-18T20:00:00Z");
        action("evolution", "MUTATION_APPLIED", "cycle-2", "2026-11-18T20:02:00Z");
        threeEvaluations();
        assertThat(evaluationWithoutEvolution("cycle-3")).isFalse();
    }

    @Test
    void anEvolutionRecordedWithoutAStatus_stillCounts() {
        action("evolution", "cycle-1", "2026-11-18T20:00:00Z");
        threeEvaluations();
        assertThat(evaluationWithoutEvolution("cycle-3")).isFalse();
    }

    private boolean missingEvaluation(String scanningCycle) {
        return scan.scan("goal-root", SUBGOAL, scanningCycle, 30).matches().stream()
                .anyMatch(m -> m.diagnosticId().equals("diag_eval_missing_after_evo"));
    }

    @Test
    void thisCyclesEvolution_awaitingThisCyclesEvaluation_isNotAMissingEvaluation() {
        action("evolution", "cycle-1", "2026-11-18T20:00:00Z");
        action("evaluation", "cycle-1", "2026-11-18T20:01:00Z");
        action("evolution", "cycle-2", "2026-11-18T20:05:00Z"); // the analysis scans now, inside cycle-2
        assertThat(missingEvaluation("cycle-2")).isFalse();
    }

    @Test
    void anEarlierCyclesEvolution_withNoEvaluationRecorded_isNotReportedEither() {
        // what the graph shows after an evolution that answered #NoDiff, or a repeat refused without a new evaluation:
        // the candidate is settled, the engine knows it, the graph has no evaluation action for it
        action("evaluation", "cycle-0", "2026-11-18T19:55:00Z");
        action("evolution", "cycle-1", "2026-11-18T20:00:00Z");
        action("evolution", "cycle-2", "2026-11-18T20:05:00Z");
        assertThat(missingEvaluation("cycle-2")).isFalse();
    }

    @Test
    void theDebugTimestampsAreNoLongerAFinding() {
        action("evolution", "cycle-1", "2026-11-18T20:00:00Z");
        action("evaluation", "cycle-1", "2026-11-18T20:01:00Z");
        assertThat(scan.scan("goal-root", SUBGOAL, "cycle-2", 30).matches())
                .noneMatch(m -> m.diagnosticId().equals("diag_debug_last_evo_eval"));
    }
}
