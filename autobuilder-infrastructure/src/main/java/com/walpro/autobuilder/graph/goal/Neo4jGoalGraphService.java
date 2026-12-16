package com.walpro.autobuilder.graph.goal;

import com.walpro.autobuilder.graph.HistoryRead;
import com.walpro.autobuilder.graph.HistorySpan;
import com.walpro.autobuilder.graph.HistoryUse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalType;

import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.neo4j.driver.Driver;
import org.neo4j.driver.Value;
import org.neo4j.driver.types.Node;
import org.springframework.core.env.Environment;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.*;

@Transactional("transactionManager")
@Slf4j
@Service
@RequiredArgsConstructor
public class Neo4jGoalGraphService implements GoalGraphService {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final Neo4jClient neo4jClient;
    private final Environment env;
    private final Driver driver;
    private final ObjectMapper objectMapper;
    private final com.walpro.autobuilder.platform.RunIdentityService runIdentity;

    @PostConstruct
    public void logNeo4jConfig() {
        log.info("Using Neo4j URI: " + env.getProperty("spring.data.neo4j.uri"));
        log.info("Using Neo4j user: " + env.getProperty("spring.data.neo4j.username"));
    }
    
    @PostConstruct
    public void logDriverAuthDetails() {
        log.info("Neo4j driver config: {}", driver);
    }

    /**
     * Properties-only upsert. Does NOT touch relationships.
     */
    @Override
    public void save(GoalEntity g) {
        neo4jClient.query("""
            MERGE (n:Goal {id: $id})
            ON CREATE SET
                n.description = $description,
                n.role = $role,
                n.type = $type,
                n.status = $status,
                n.created = $created,
                n.metadata = $metadata,
                n.lineageId = $lineageId,
                // T4-CJ slice 2: WRITE-ONCE creator stamp. `n.runId` below is deliberately
                // last-writer, so it cannot answer "which run created this goal?" — the root of a
                // 4-run lineage reads as the LAST run's. Separating a lineage's tree by run needs
                // the origin, so it is stamped here (ON CREATE) beside the origin lineageId.
                n.createdInRunId = $runId
            ON MATCH SET
                n.description = CASE
                    WHEN $description IS NULL OR trim(toString($description)) = '' THEN n.description
                    ELSE $description
                END,
                n.role = CASE
                    WHEN $role IS NULL OR trim(toString($role)) = '' THEN n.role
                    ELSE $role
                END,
                n.type = CASE
                    WHEN $type IS NULL OR trim(toString($type)) = '' THEN n.type
                    ELSE $type
                END,
                n.status = CASE
                    WHEN $status IS NULL OR trim(toString($status)) = '' THEN n.status
                    ELSE $status
                END,
                n.created = CASE
                    WHEN $created IS NULL OR trim(toString($created)) = '' THEN n.created
                    ELSE $created
                END,
                n.metadata = CASE
                    WHEN $metadata IS NULL OR trim(toString($metadata)) = '' THEN n.metadata
                    ELSE $metadata
                END,
                n.givenUp = CASE
                    WHEN $givenUp IS NULL OR trim(toString($givenUp)) = '' THEN n.givenUp
                    ELSE $givenUp
                END,
                n.resolution = CASE
                    WHEN $resolution IS NULL OR trim(toString($resolution)) = '' THEN n.resolution
                    ELSE $resolution
                END
            // T1-FM: lineageId is an ORIGIN stamp (ON CREATE only) — a later run re-saving the
            // node must not overwrite whose lineage created it, or a foreign root gets adopted
            // and re-stamped ("laundered") past the resume gate's ownership check. runId stays
            // last-writer (which run touched it most recently).
            SET n.runId = $runId
            """)
                .bindAll(serialize(g))
                .run();
    }

    /**
     * Explicit topology operation.
     */
    @Override
    public void setParent(String childId, String parentId) {
        if (childId == null || childId.isBlank()) {
            throw new IllegalArgumentException("childId must not be null/blank");
        }
        if (parentId == null || parentId.isBlank()) {
            throw new IllegalArgumentException("parentId must not be null/blank");
        }

        neo4jClient.query("""
            MATCH (child:Goal {id: $childId})
            MATCH (parent:Goal {id: $parentId})
            OPTIONAL MATCH (child)-[r:SUBGOAL_OF]->(:Goal)
            DELETE r
            MERGE (child)-[:SUBGOAL_OF]->(parent)
            """)
                .bind(childId).to("childId")
                .bind(parentId).to("parentId")
                .run();
    }

    @HistoryRead(span = HistorySpan.KEY_OWNER, use = HistoryUse.BINDING,
            note = "Loads one goal by id; the id comes from the live, lineage-scoped tree.")
    @Override
    public Optional<GoalEntity> findById(String id) {
        return neo4jClient.query("""
                MATCH (g:Goal {id: $id})
                OPTIONAL MATCH (g)-[:SUBGOAL_OF]->(parent:Goal)
                RETURN g, parent.id AS parentId
                """)
            .bind(id).to("id")
            .fetch()
            .all()
            .stream()
            .findFirst()
            .map(this::mapRowToGoalEntity);
    }


    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "The goal tree, read at boot only when GoalStack is gone (T4-MJ). A previous lineage's goals loaded here crashed GoalPlannerService.init(), which is why it is scoped.")
    @Override
    public List<GoalEntity> findAll() {
        return neo4jClient.query("""
                MATCH (g:Goal)
                // T4-CJ slice 2 / T1-D: LINEAGE-SCOPED. Every consumer is goal-domain logic
                // (the planner's fallback when GoalStack is gone, abandoned-goal queries) that means "this run's tree".
                // Before reset kept history the wipe made that true implicitly; now it must be
                // said. Field-caught: a prior lineage's goals were loaded at boot and crashed
                // GoalPlannerService.init(). The graph BROWSER reads history through
                // OrchestrationGraphExplorerService, which is deliberately not scoped.
                // T4-DQ: a goal a rewind put back out of existence stays in the graph as
                // history but must not reload into the live tree on the next boot.
                WHERE g.lineageId = $lineageId AND g.rewoundOutInCycle IS NULL
                OPTIONAL MATCH (g)-[:SUBGOAL_OF]->(parent:Goal)
                RETURN g, parent.id AS parentId
                """)
                .bind(runIdentity.lineageId()).to("lineageId")
        		.fetch()
        		.all()
        		.stream()
        		.map(this::mapRowToGoalEntity)
        		.toList();
    }



    @HistoryRead(span = HistorySpan.KEY_OWNER, use = HistoryUse.ADVISORY,
            note = "Children of one goal; no production caller today.")
    @Override
    public List<GoalEntity> findSubgoals(String parentId) {
        return neo4jClient.query("""
                MATCH (parent:Goal {id: $parentId})<-[:SUBGOAL_OF]-(g:Goal)
                RETURN g, parent.id AS parentId
                """)
            .bind(parentId).to("parentId")
    		.fetch()
    		.all()
    		.stream()
    		.map(this::mapRowToGoalEntity)
    		.toList();
    }



    @Override
    public void markCompleted(String id) {
        neo4jClient.query("""
                MATCH (g:Goal {id: $id})
                SET g.status = 'COMPLETED', g.completed = $completed
                """)
                .bind(id).to("id")
                .bind(Instant.now().toString()).to("completed")
                .run();
    }

    @Override
    public void markCompleted(String id, String resolution) {
        neo4jClient.query("""
                MATCH (g:Goal {id: $id})
                SET g.status = 'COMPLETED', g.completed = $completed, g.resolution = $resolution
                """)
                .bind(id).to("id")
                .bind(Instant.now().toString()).to("completed")
                .bind(resolution).to("resolution")
                .run();
    }

    /**
     * T4-DQ blocker 1: the append-only projection of the goal-status history. Goal status is
     * still SET in place on the {@code (:Goal)} node — that is the CURRENT value and consumers
     * read it directly — but every move now also leaves a {@code (:GoalStatusTransition)} node
     * so the graph browser can see what a goal has been, not only what it is. The rewind fold
     * reads the file log, never this.
     */
    @Override
    public void recordStatusTransition(com.walpro.autobuilder.run.goal.GoalTransition t) {
        if (t == null || t.goalId() == null) return;
        neo4jClient.query("""
                MATCH (g:Goal {id: $goalId})
                CREATE (tr:GoalStatusTransition {
                    seq: $seq, goalId: $goalId, fromStatus: $fromStatus, toStatus: $toStatus,
                    kind: $kind, cycleId: $cycleId, resolution: $resolution, at: $at,
                    lineageId: $lineageId, runId: $runId
                })
                CREATE (tr)-[:TRANSITION_OF]->(g)
                """)
                .bind(t.goalId()).to("goalId")
                .bind(t.seq()).to("seq")
                .bind(t.from()).to("fromStatus")
                .bind(t.to()).to("toStatus")
                .bind(t.kind() != null ? t.kind().name() : null).to("kind")
                .bind(t.cycleId()).to("cycleId")
                .bind(t.resolution()).to("resolution")
                .bind(t.at() != null ? t.at().toString() : null).to("at")
                .bind(runIdentity.lineageId()).to("lineageId")
                .bind(runIdentity.runId()).to("runId")
                .run();
    }

    @Override
    public void markRewoundOut(java.util.List<String> goalIds, String cycleId) {
        if (goalIds == null || goalIds.isEmpty()) return;
        neo4jClient.query("""
                MATCH (g:Goal)
                WHERE g.id IN $goalIds
                SET g.rewoundOutInCycle = $cycleId, g.rewoundOutAt = $at
                """)
                .bind(goalIds).to("goalIds")
                .bind(cycleId).to("cycleId")
                .bind(Instant.now().toString()).to("at")
                .run();
    }

    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "Rebuilds the goal-transition log from the graph when the file is gone, and folds the transitions of the lineage a rewind was directed at. Filtered to the lineage the caller names.")
    @Override
    public java.util.List<com.walpro.autobuilder.run.goal.GoalTransition> transitionsForLineage(
            String lineageId, int limit) {
        if (lineageId == null || lineageId.isBlank()) return java.util.List.of();
        return neo4jClient.query("""
                MATCH (t:GoalStatusTransition)
                WHERE t.lineageId = $lineageId
                RETURN t ORDER BY t.seq ASC LIMIT $limit
                """)
                .bind(lineageId).to("lineageId")
                .bind(Math.max(1, limit)).to("limit")
                .fetch().all().stream()
                .map(row -> toTransition(row.get("t")))
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "Which of this lineage's goals existed at a point, used by a rewind to reconstruct the tree.")
    @Override
    public List<GoalEntity> goalsCreatedAtOrBefore(String lineageId, String at) {
        if (lineageId == null || lineageId.isBlank() || at == null || at.isBlank()) {
            return List.of();
        }
        // A goal with no `created` stamp is deliberately EXCLUDED rather than assumed old: this
        // answers "what existed at the cut", and a goal that cannot say when it began cannot
        // support that claim. Excluding it loses a goal; including it invents one.
        return neo4jClient.query("""
                MATCH (g:Goal)
                WHERE g.lineageId = $lineageId AND g.created IS NOT NULL AND g.created <= $at
                OPTIONAL MATCH (g)-[:SUBGOAL_OF]->(parent:Goal)
                RETURN g, parent.id AS parentId
                """)
                .bind(lineageId).to("lineageId")
                .bind(at).to("at")
                .fetch().all().stream()
                .map(this::mapRowToGoalEntity)
                .filter(java.util.Objects::nonNull)
                .toList();
    }

    private com.walpro.autobuilder.run.goal.GoalTransition toTransition(Object node) {
        if (!(node instanceof Node t)) return null;
        try {
            String kind = t.containsKey("kind") ? t.get("kind").asString(null) : null;
            String at = t.containsKey("at") ? t.get("at").asString(null) : null;
            return new com.walpro.autobuilder.run.goal.GoalTransition(
                    t.containsKey("seq") ? t.get("seq").asLong(0L) : 0L,
                    t.containsKey("cycleId") ? t.get("cycleId").asString(null) : null,
                    t.get("goalId").asString(null),
                    t.containsKey("fromStatus") ? t.get("fromStatus").asString(null) : null,
                    t.containsKey("toStatus") ? t.get("toStatus").asString(null) : null,
                    kind == null ? com.walpro.autobuilder.run.goal.GoalTransition.Kind.CHANGED
                            : com.walpro.autobuilder.run.goal.GoalTransition.Kind.valueOf(kind),
                    t.containsKey("resolution") ? t.get("resolution").asString(null) : null,
                    at == null ? null : Instant.parse(at));
        } catch (Exception e) {
            log.debug("T4-DQ: unreadable transition node: {}", e.getMessage());
            return null;
        }
    }

    // Helper to serialize GoalEntity to parameter map
    private Map<String, Object> serialize(GoalEntity g) {
        Map<String, Object> map = new HashMap<>();
        map.put("id", g.getId());
        map.put("description", g.getDescription());
        map.put("role", g.getRole());
        map.put("type", g.getType() != null ? g.getType().name() : null);
        map.put("status", g.getStatus() != null ? g.getStatus().name() : null);

        // Avoid null created turning into NPE elsewhere and avoid writing junk.
        Instant created = g.getCreated();
        map.put("created", created != null ? created.toString() : null);

        Instant givenUp = g.getGivenUp();
        map.put("givenUp", givenUp != null ? givenUp.toString() : null);
        map.put("resolution", g.getResolution());

        try {
            // The graph keeps a goal's definition with its working state, under the keys it was stored under before
            // 2026-12-16; a goal loaded from here takes them back into its typed fields.
            map.put("metadata", objectMapper.writeValueAsString(
                    com.walpro.autobuilder.run.goal.LegacyGoalDefinition.withDefinition(g)));
        } catch (JsonProcessingException e) {
            log.warn("Failed to serialize metadata for goal {}: {}", g.getId(), e.getMessage());
            map.put("metadata", "{}");
        }

        // T4-CJ: run/lineage identity stamps (write-only in slice 1).
        map.put("lineageId", runIdentity.lineageId());
        map.put("runId", runIdentity.runId());

        return map;
    }
    
    private GoalEntity mapRowToGoalEntity(Map<String, Object> row) {
    	Node g = (Node) row.get("g");

    	String id = g.get("id").asString();
    	String description = g.get("description").asString(null);
    	String role = g.get("role").asString(null);
    	String type = g.get("type").asString(null);
    	String status = g.get("status").asString(null);
    	String createdStr = g.get("created").asString(null);
    	String completedStr = g.get("completed").asString(null);
    	String givenUpStr = g.containsKey("givenUp") ? g.get("givenUp").asString(null) : null;
    	String parentId = row.get("parentId") != null ? row.get("parentId").toString() : null;

    	GoalType goalType = type != null ? GoalType.valueOf(type) : GoalType.SUBGOAL;
    	GoalStatus goalStatus = status != null ? GoalStatus.valueOf(status) : GoalStatus.ACTIVE;
    	Instant created = createdStr != null ? Instant.parse(createdStr) : Instant.now();
    	Instant completed = completedStr != null ? Instant.parse(completedStr) : null;
    	Instant givenUp = givenUpStr != null ? Instant.parse(givenUpStr) : null;

        Map<String, Object> metadata = Collections.emptyMap();
        if (g.containsKey("metadata")) {
            Value mv = g.get("metadata");
            if (mv != null && !mv.isNull()) {
                // stored as JSON string
                if (mv.type().name().equals("STRING")) {
                    String json = mv.asString("");
                    if (!json.isBlank() && !json.equals("{}")) {
                        try {
                            metadata = objectMapper.readValue(json, MAP_TYPE);
                        } catch (Exception e) {
                            log.warn("Failed to parse metadata JSON for goal {}: {}", id, e.getMessage());
                            metadata = Collections.emptyMap();
                        }
                    }
                } else {
                    // fallback if someday it is stored as a Neo4j map
                    try {
                        metadata = mv.asMap();
                    } catch (Exception ignored) {
                        metadata = Collections.emptyMap();
                    }
                }
            }
        }

        String resolution = g.containsKey("resolution") ? g.get("resolution").asString(null) : null;

        GoalEntity entity = new GoalEntity(
            id,
            description,
            role,
            goalType,
            goalStatus,
            created,
            parentId,
            metadata
        );
        entity.setCompleted(completed);
        entity.setGivenUp(givenUp);
        entity.setResolution(resolution);
        return entity;
    }

    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "The lineage a root goal belongs to, read on resume to decide whether a run continues it.")
    @Override
    public Optional<String> findLineageId(String goalId) {
        if (goalId == null || goalId.isBlank()) return Optional.empty();
        return neo4jClient.query("""
                MATCH (g:Goal {id: $id})
                RETURN g.lineageId AS lineageId
                """)
                .bind(goalId).to("id")
                .fetch()
                .one()
                .map(row -> (String) row.get("lineageId"))
                .filter(s -> s != null && !s.isBlank());
    }

    @HistoryRead(span = HistorySpan.ALL_LINEAGES, use = HistoryUse.BINDING,
            note = "The one SystemState node: the root and current-subgoal pointers written by whichever run saved last.",
            crossLineageBecause = "Both consumers honour a pointer only when it names a goal in the lineage-scoped goal map (findAll), so another lineage's pointer falls through to the tree's own inferred root.")
    @Override
    public Optional<GoalGraphState> getState() {
        return neo4jClient.query("""
        MATCH (s:SystemState {id: 'autobuilder'})
        RETURN s.rootGoalId AS rootGoalId, s.currentSubGoalId AS currentSubGoalId
        """)
                .fetch()
                .one()
                .map(row -> new GoalGraphState(
                        (String) row.get("rootGoalId"),
                        (String) row.get("currentSubGoalId")
                ));
    }

    @Override
    public void setState(String rootGoalId, String currentSubGoalId) {
        if (rootGoalId == null || rootGoalId.isBlank()) {
            throw new IllegalArgumentException("rootGoalId must not be null/blank");
        }

        neo4jClient.query("""
        MERGE (s:SystemState {id: 'autobuilder'})
        SET s.rootGoalId = $rootGoalId,
            s.currentSubGoalId = $currentSubGoalId,
            s.updated = $updated,
            s.lineageId = $lineageId,
            s.runId = $runId
        """)
                .bind(rootGoalId).to("rootGoalId")
                .bind(currentSubGoalId).to("currentSubGoalId") // may be null
                .bind(Instant.now().toString()).to("updated")
                .bind(runIdentity.lineageId()).to("lineageId")
                .bind(runIdentity.runId()).to("runId")
                .run();
    }

    @Override
    public void purgeAll() {
//        // Remove pointer/state first, then goals. DETACH DELETE ensures relationships are removed.
//        neo4jClient.query("""
//                MATCH (s:SystemState)
//                DETACH DELETE s
//                """).run();
//
//        neo4jClient.query("""
//                MATCH (g:Goal)
//                DETACH DELETE g
//                """).run();
//
//        log.warn("Purged Neo4j goal graph: deleted all (Goal) and (SystemState) nodes.");
        // TODO: use above code instead of the below one to not wipe all data from the database, but only the actual goals instead
        neo4jClient.query("""
                MATCH (n)
                DETACH DELETE n
                """).run();

        log.warn("Purged Neo4j graph: deleted all nodes.");
    }

    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "Goal dedup's reference list. Scoped 2026-07-26: a previous lineage's goals were rejecting a live subgoal as a duplicate.")
    @Override
    public List<String> findAllDescriptions(int limit) {
        int capped = Math.max(1, limit);

        return neo4jClient.query("""
                MATCH (g:Goal)
                // T4-CJ slice 2: LINEAGE-SCOPED. Once reset keeps history instead of wiping,
                // an unscoped dedup would reject a fresh lineage's subgoals for resembling a
                // PREVIOUS lineage's goals. lineageId is the ON CREATE origin stamp (T1-FM).
                WHERE g.description IS NOT NULL AND g.status <> 'GIVEN_UP'
                  AND g.lineageId = $lineageId
                RETURN g.description AS d
                LIMIT $limit
                """)
                .bind(runIdentity.lineageId()).to("lineageId")
                .bind(capped).to("limit")
                .fetch()
                .all()
                .stream()
                .map(row -> (String) row.get("d"))
                .filter(Objects::nonNull)
                .toList();
    }

    @HistoryRead(span = HistorySpan.LINEAGE, use = HistoryUse.BINDING,
            note = "The GIVEN_UP list behind the unachievable guard. Scoped 2026-07-26: a previous lineage's abandoned work was blocking a fresh attempt.")
    @Override
    public List<String> findDescriptionsByStatus(String status, int limit) {
        int capped = Math.max(1, limit);

        return neo4jClient.query("""
                MATCH (g:Goal)
                // T4-CJ slice 2: LINEAGE-SCOPED — see findAllDescriptions. The GIVEN_UP list
                // feeds the unachievable guard; a previous lineage's abandoned goals must not
                // block a fresh one.
                WHERE g.description IS NOT NULL AND g.status = $status
                  AND g.lineageId = $lineageId
                RETURN g.description AS d
                LIMIT $limit
                """)
                .bind(status).to("status")
                .bind(runIdentity.lineageId()).to("lineageId")
                .bind(capped).to("limit")
                .fetch()
                .all()
                .stream()
                .map(row -> (String) row.get("d"))
                .filter(Objects::nonNull)
                .toList();
    }
}

