package com.walpro.autobuilder.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.walpro.autobuilder.platform.FileService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

import com.walpro.autobuilder.run.goal.GoalEntity;
/**
 * {@code meta/GoalStack.json}: the planner's own record of its goal tree, nested from the root, with the root and
 * current-subgoal pointers -- the order of its goals (children by creation), its pointer and its run-scoped working
 * state. The planner loads it at startup; the journal is the source of every goal it holds (T4-MJ).
 */
final class GoalStackFile {
    static final String PATH = "meta/GoalStack.json";
    /** T4-MJ: the format this build writes; a file without a version predates versioning and reads as before. */
    static final int FORMAT_VERSION = 1;
    private static final ObjectMapper MAPPER = new ObjectMapper().findAndRegisterModules();

    private final FileService files;

    /** The document written last; a load or a graph sync starts a new one. */
    private ObjectNode document;

    GoalStackFile(FileService files) {
        this.files = files;
    }

    /**
     * What the file holds.
     *
     * @param root             the nested tree, or null when the file has none
     * @param currentSubGoalId the stored pointer, or null
     */
    record Loaded(GoalEntity root, String currentSubGoalId) {}

    /** The stored tree and pointer; empty when there is no file. */
    Optional<Loaded> read() throws IOException {
        Path path = files.resolveSecurePath(PATH);
        if (!files.existsResolved(path)) return Optional.empty();
        ObjectNode json = (ObjectNode) MAPPER.readTree(path.toFile());
        com.walpro.autobuilder.persistence.StoredFormat.requireReadable(PATH,
                json.hasNonNull(com.walpro.autobuilder.persistence.StoredFormat.FIELD)
                        ? json.get(com.walpro.autobuilder.persistence.StoredFormat.FIELD).asInt() : null, FORMAT_VERSION);
        GoalEntity root = null;
        if (json.has("goalTree")) {
            root = MAPPER.treeToValue(json.get("goalTree"), GoalEntity.class);
            startOver();
        }
        String current = json.hasNonNull("currentSubGoalId") ? json.get("currentSubGoalId").asText(null) : null;
        return Optional.of(new Loaded(root, current));
    }

    /** Forgets the document written last, so the next write starts a new one. */
    void startOver() {
        document = null;
    }

    /**
     * Writes the tree nested from {@code rootGoalId}, children in creation order. Sets each goal's sub-goal list as a
     * side effect, as the nested form is built on the goals themselves.
     */
    void write(Collection<GoalEntity> goals, String rootGoalId, String currentSubGoalId) throws IOException {
        if (document == null) document = MAPPER.createObjectNode();
        document.put(com.walpro.autobuilder.persistence.StoredFormat.FIELD, FORMAT_VERSION);
        document.put("currentGoalId", rootGoalId);
        document.put("currentSubGoalId", currentSubGoalId);
        GoalEntity root = rootGoalId == null ? null : goals.stream()
                .filter(g -> rootGoalId.equals(g.getId())).findFirst().orElse(null);
        if (root != null) {
            attachChildren(root, goals);
            document.set("goalTree", MAPPER.valueToTree(root));
        }
        files.writeFile(PATH, MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(document));
    }

    private static void attachChildren(GoalEntity parent, Collection<GoalEntity> goals) {
        var children = goals.stream()
                .filter(g -> Objects.equals(g.getParentId(), parent.getId()))
                .sorted(Comparator.comparing(GoalEntity::getCreated, Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        parent.getSubGoals().clear();
        parent.getSubGoals().addAll(children);
        for (GoalEntity child : children) attachChildren(child, goals);
    }
}
