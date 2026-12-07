package com.walpro.autobuilder.goal;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.walpro.autobuilder.core.service.FileService;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Comparator;
import java.util.Objects;
import java.util.Optional;

/**
 * {@code meta/GoalStack.json}: the goal tree, nested from the root, with the root and current-subgoal pointers. A view
 * derived from the planner's tree; the planner reads it at startup when the graph is not the source.
 */
final class GoalStackFile {
    static final String PATH = "meta/GoalStack.json";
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
