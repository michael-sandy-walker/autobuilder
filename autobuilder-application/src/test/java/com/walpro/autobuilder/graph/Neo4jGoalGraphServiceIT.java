package com.walpro.autobuilder.graph;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;
import com.walpro.autobuilder.graph.goal.Neo4jGoalGraphService;

import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.neo4j.driver.Driver;
import org.neo4j.driver.Session;
import org.neo4j.driver.Values;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.junit.jupiter.Testcontainers;

@Testcontainers
@SpringBootTest
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class Neo4jGoalGraphServiceIT {

    @DynamicPropertySource
    static void neo4jProps(DynamicPropertyRegistry registry) {
        // T4-ED: no project is bound by default any more; the test fixture tree, as the test profile uses.
        registry.add("file.base-path", () -> "./test-root");
        registry.add("spring.data.neo4j.uri", SharedNeo4jTestContainer.NEO4J::getBoltUrl);
        registry.add("spring.data.neo4j.username", () -> "neo4j");
        registry.add("spring.data.neo4j.password", () -> "test-password");
    }

    @Autowired
    private Driver driver;

    @Autowired(required = false)
    private Neo4jGoalGraphService goalGraph;

    @BeforeEach
    void cleanDb() {
        Assumptions.assumeTrue(goalGraph != null, "Neo4jGoalGraphService bean not present; skipping.");
        try (Session s = driver.session()) {
            s.run("MATCH (n) DETACH DELETE n").consume();
        }
    }

    @Test
    void save_findById_findSubgoals_roundTrip_includingParentRelationship() {
        GoalEntity root = new GoalEntity(
                "root",
                "Root goal",
                "planner",
                GoalType.GOAL,
                GoalStatus.ACTIVE,
                Instant.parse("2025-01-01T00:00:00Z"),
                null,
                Map.of("k", "v", "n", 1)
        );

        GoalEntity child = new GoalEntity(
                "child",
                "Child subgoal",
                "planner",
                GoalType.SUBGOAL,
                GoalStatus.ACTIVE,
                Instant.parse("2025-01-02T00:00:00Z"),
                "root",
                Map.of("x", true)
        );

        goalGraph.save(root);
        goalGraph.save(child);
        // save() is a properties-only upsert (documented: does NOT touch relationships);
        // the parent edge is an explicit topology operation, as in GoalPlannerService.
        goalGraph.setParent("child", "root");

        Optional<GoalEntity> loadedChild = goalGraph.findById("child");
        assertThat(loadedChild).isPresent();
        assertThat(loadedChild.get().getParentId()).isEqualTo("root");

        List<GoalEntity> subgoals = goalGraph.findSubgoals("root");
        assertThat(subgoals).hasSize(1);
        assertThat(subgoals.get(0).getId()).isEqualTo("child");

        // Sanity check relationship exists in DB
        try (Session s = driver.session()) {
            long relCount = s.run("""
                    MATCH (:Goal {id:$c})-[:SUBGOAL_OF]->(:Goal {id:$p})
                    RETURN count(*) AS c
                    """, Values.parameters("c", "child", "p", "root"))
                    .single().get("c").asLong();
            assertThat(relCount).isEqualTo(1);
        }

        // metadata round-trip (stored as JSON string; parsed back to map)
        assertThat(loadedChild.get().getMetadata())
                .containsEntry("x", true);

    }

    @Test
    void recordStatusTransition_appendsHistoryBesideTheCurrentStatus() {
        // T4-DQ blocker 1: the current status is still SET in place — that is what consumers read —
        // but the move now also leaves an appended (:GoalStatusTransition) node, so the graph can
        // say what a goal HAS BEEN and not only what it is.
        GoalEntity g = new GoalEntity("moved", "Moved goal", "planner", GoalType.GOAL,
                GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        goalGraph.save(g);

        goalGraph.recordStatusTransition(new com.walpro.autobuilder.run.goal.GoalTransition(
                7L, "cycle-3", "moved", "ACTIVE", "COMPLETED",
                com.walpro.autobuilder.run.goal.GoalTransition.Kind.CHANGED, "done", Instant.now()));

        try (Session s = driver.session()) {
            var record = s.run("""
                    MATCH (t:GoalStatusTransition)-[:TRANSITION_OF]->(:Goal {id:$id})
                    RETURN t.seq AS seq, t.fromStatus AS from, t.toStatus AS to, t.kind AS kind
                    """, Values.parameters("id", "moved")).single();
            assertThat(record.get("seq").asLong()).isEqualTo(7L);
            assertThat(record.get("from").asString()).isEqualTo("ACTIVE");
            assertThat(record.get("to").asString()).isEqualTo("COMPLETED");
            assertThat(record.get("kind").asString()).isEqualTo("CHANGED");
        }
    }

    @Test
    void markRewoundOut_removesTheGoalFromTheLiveTreeButKeepsItKnownToTheDedupCheck() {
        // T4-DQ slice 3: this pairing is what makes a rewind take a DIFFERENT path rather than
        // deterministically repeating the one that ground. A goal rewound out is gone from the
        // live tree findAll() loads at boot — so the loop is not still working it — but it stays
        // in the description corpus the planner's duplicate check reads, so the plan that led into
        // the grind is still known and still refused. Neither half is incidental; assert both.
        GoalEntity rewound = new GoalEntity("rewound", "Add the doomed endpoint", "planner",
                GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        GoalEntity kept = new GoalEntity("kept", "Add the good endpoint", "planner",
                GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        goalGraph.save(rewound);
        goalGraph.save(kept);

        goalGraph.markRewoundOut(List.of("rewound"), "cycle-9");

        assertThat(goalGraph.findAll()).extracting(GoalEntity::getId)
                .contains("kept")
                .doesNotContain("rewound");
        assertThat(goalGraph.findAllDescriptions(200))
                .contains("Add the doomed endpoint", "Add the good endpoint");
    }

    @Test
    void save_stampsRunAndLineageIdentity() {
        // T4-CJ slice 1: every graph write carries the run/lineage identity (write-only —
        // no read path consults it yet; the stamps make dumps distinguishable across runs).
        GoalEntity g = new GoalEntity("stamped", "Stamped goal", "planner", GoalType.GOAL,
                GoalStatus.ACTIVE, Instant.now(), null, Map.of());

        goalGraph.save(g);

        try (Session s = driver.session()) {
            var record = s.run("""
                    MATCH (g:Goal {id:$id})
                    RETURN g.lineageId AS lineageId, g.runId AS runId
                    """, Values.parameters("id", "stamped"))
                    .single();
            assertThat(record.get("lineageId").asString()).startsWith("lineage-");
            assertThat(record.get("runId").asString()).startsWith("run-");
        }
    }

    @Test
    void save_update_shouldRebindSubgoalRelationship_and_notLeaveOldEdgeBehind() {
        GoalEntity a = new GoalEntity("A", "A", "planner", GoalType.GOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        GoalEntity b = new GoalEntity("B", "B", "planner", GoalType.GOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());

        goalGraph.save(a);
        goalGraph.save(b);

        GoalEntity child = new GoalEntity("C", "C", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), "A", Map.of());
        goalGraph.save(child);
        goalGraph.setParent("C", "A");

        // re-parent A -> B: save() never touches relationships; setParent rebinds and
        // must not leave the old edge behind.
        GoalEntity updated = new GoalEntity("C", "C", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), "B", Map.of("m", "changed"));
        goalGraph.save(updated);
        goalGraph.setParent("C", "B");

        try (Session s = driver.session()) {
            long toA = s.run("""
                    MATCH (:Goal {id:$c})-[:SUBGOAL_OF]->(:Goal {id:$p})
                    RETURN count(*) AS c
                    """, Values.parameters("c", "C", "p", "A"))
                    .single().get("c").asLong();

            long toB = s.run("""
                    MATCH (:Goal {id:$c})-[:SUBGOAL_OF]->(:Goal {id:$p})
                    RETURN count(*) AS c
                    """, Values.parameters("c", "C", "p", "B"))
                    .single().get("c").asLong();

            assertThat(toA).isEqualTo(0);
            assertThat(toB).isEqualTo(1);
        }
    }

    @Test
    void markCompleted_shouldPersistStatus() {
        GoalEntity g = new GoalEntity("X", "X", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        goalGraph.save(g);

        goalGraph.markCompleted("X");

        // Validate via query (and via service if preferred)
        try (Session s = driver.session()) {
            String status = s.run("""
                    MATCH (g:Goal {id:$id})
                    RETURN g.status AS status
                    """, Values.parameters("id", "X"))
                    .single().get("status").asString();

            assertThat(status).isEqualTo("COMPLETED");
        }
    }

    @Test
    void save_givenUpGoal_persistsAndRoundTripsGivenUpTimestamp() {
        GoalEntity g = new GoalEntity("gu1", "A subgoal", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, Instant.now(), null, Map.of());
        goalGraph.save(g);

        Instant before = Instant.now();
        g.setStatus(GoalStatus.GIVEN_UP);
        g.setGivenUp(Instant.now());
        Instant after = Instant.now();
        goalGraph.save(g);

        Optional<GoalEntity> loaded = goalGraph.findById("gu1");
        assertThat(loaded).isPresent();
        assertThat(loaded.get().getStatus()).isEqualTo(GoalStatus.GIVEN_UP);
        assertThat(loaded.get().getGivenUp())
                .isNotNull()
                .isBetween(before.minusSeconds(1), after.plusSeconds(1));
        assertThat(loaded.get().getCompleted()).isNull();
    }

    @Test
    void findAllDescriptions_returnsAllGoalsUpToLimit_includingGivenUp() {
        goalGraph.purgeAll();

        goalGraph.save(new GoalEntity("g1", "Implement Persistence Layer", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, null, null, Map.of()));
        goalGraph.save(new GoalEntity("g2", "Add persistence tests", "planner", GoalType.SUBGOAL, GoalStatus.GIVEN_UP, null, null, Map.of()));
        goalGraph.save(new GoalEntity("g3", "Unrelated task", "planner", GoalType.SUBGOAL, GoalStatus.ACTIVE, null, null, Map.of()));

        List<String> all = goalGraph.findAllDescriptions(200);

        // GIVEN_UP goals are EXCLUDED from dedup candidates (deliberate: T2-F exclusion,
        // re-affirmed by the T2-BL/T3-BK/T2-BO retry-limit design) so a replan may retry
        // previously given-up work without dedup-blocking against its own corpse.
        assertThat(all).hasSize(2);
        assertThat(all).contains("Implement Persistence Layer", "Unrelated task");
        assertThat(all).doesNotContain("Add persistence tests");

        // Limit is respected
        List<String> limited = goalGraph.findAllDescriptions(1);
        assertThat(limited).hasSize(1);
    }

    @Test
    void theGoalKnowledgeReadsLeaveOutAnotherLineagesGoals() {
        // T4-MK: the reads that feed abandoned-goal and similarity decisions are LINEAGE-scoped; a goal another project
        // (another lineage) wrote into the same graph must not reach this one's dedup or backtrace.
        goalGraph.purgeAll();
        goalGraph.save(new GoalEntity("ours", "Parse ledger entries", "planner", GoalType.SUBGOAL,
                GoalStatus.GIVEN_UP, null, null, Map.of()));
        try (Session s = driver.session()) {
            s.run("""
                    CREATE (:Goal {id:'theirs', description:'Render the screensaver', status:'GIVEN_UP',
                                   type:'SUBGOAL', role:'planner', lineageId:'lineage-another-project', runId:'run-x'}),
                           (:Goal {id:'theirs-active', description:'Draw the stars', status:'ACTIVE',
                                   type:'SUBGOAL', role:'planner', lineageId:'lineage-another-project', runId:'run-x'})
                    """).consume();
        }

        assertThat(goalGraph.findAll()).extracting(GoalEntity::getId).containsExactly("ours");
        assertThat(goalGraph.findDescriptionsByStatus(GoalStatus.GIVEN_UP.name(), 200)).containsExactly("Parse ledger entries");
        goalGraph.save(new GoalEntity("ours-active", "Report the balance", "planner", GoalType.SUBGOAL,
                GoalStatus.ACTIVE, null, null, Map.of()));
        // The active foreign goal is what this read must leave out: it already drops GIVEN_UP goals by status.
        assertThat(goalGraph.findAllDescriptions(200)).containsExactly("Report the balance");
    }
}
