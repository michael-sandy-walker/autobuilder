package com.walpro.autobuilder.graph.core;

import com.walpro.autobuilder.graph.SharedNeo4jTestContainer;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T1-HI: the operator's view of what was done about a goal groups actions by type and status, so an evolution that
 * answered #NoDiff now shows as its own row instead of being counted among the applied mutations.
 */
@Testcontainers
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class GoalActivityNoDiffIT {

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
    private OrchestrationGraphExplorerService explorer;

    @BeforeEach
    void cleanData() {
        Assumptions.assumeTrue(explorer != null, "Neo4j beans not present; skipping.");
        try (Session s = driver.session()) {
            s.run("MATCH (n) DETACH DELETE n").consume();
            s.run("CREATE (:Goal {id: 'goal-sub-t1hi'})").consume();
        }
    }

    private void evolution(String status) {
        try (Session s = driver.session()) {
            s.run("""
                    MATCH (g:Goal {id: 'goal-sub-t1hi'})
                    CREATE (:Action {type: 'evolution', status: $status, timestamp: datetime()})-[:TARGETS_GOAL]->(g)
                    """, Map.of("status", status)).consume();
        }
    }

    @Test
    void aNoDiffEvolution_isItsOwnRow_notAnAppliedMutation() {
        evolution("MUTATION_APPLIED");
        evolution("NO_DIFF");
        evolution("NO_DIFF");

        var kinds = explorer.goalActivity("goal-sub-t1hi").orElseThrow().kinds();

        assertThat(kinds).extracting(k -> k.type() + "/" + k.status() + "=" + k.count())
                .containsExactlyInAnyOrder("evolution/NO_DIFF=2", "evolution/MUTATION_APPLIED=1");
    }
}
