package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * T4-MD step 2: the one path that creates a goal or changes its definition or status. A change is shown to the
 * journal first, as the goal would read after it, and applied to the planner's goal only once the journal has
 * committed it: a refused change is never visible in the tree, not even while the journal decides. Before the
 * project's journal exists, the journal admits every change and the planner's own records are the store.
 *
 * <p>The tree is the planner's goal map until the goal tree becomes a read model of its own (step 6). Working state
 * that is not part of a goal's definition (counters, banks) is written here too, without the journal (step 5 gives
 * it an owner).
 */
final class GoalCommands {

    private final GoalLifecycleCommands journal;
    private final Supplier<Map<String, GoalEntity>> tree;

    GoalCommands(GoalLifecycleCommands journal, Supplier<Map<String, GoalEntity>> tree) {
        this.journal = journal;
        this.tree = tree;
    }

    /**
     * A proposed change to one goal's definition: a new wording, a new parent, definition keys to set. A null
     * wording or parent leaves it as it is; a key mapped to null is removed.
     */
    record Redefinition(GoalEntity goal, String description, String parentId, Map<String, Object> keys) {

        static Redefinition wording(GoalEntity goal, String description) {
            return new Redefinition(goal, description, null, Map.of());
        }

        static Redefinition keys(GoalEntity goal, Map<String, ?> keys) {
            return new Redefinition(goal, null, null, new HashMap<>(keys));
        }

        static Redefinition parent(GoalEntity goal, String parentId) {
            return new Redefinition(goal, null, parentId, Map.of());
        }

        /** The goal as it would read after the change. */
        GoalView proposed() {
            var metadata = new HashMap<String, Object>(goal.getMetadata() == null ? Map.of() : goal.getMetadata());
            putAll(metadata, keys);
            return GoalView.revised(goal, description != null ? description : goal.getDescription(),
                    parentId != null ? parentId : goal.getParentId(), metadata);
        }

        private void apply() {
            if (description != null) goal.setDescription(description);
            if (parentId != null) goal.setParentId(parentId);
            if (goal.getMetadata() == null) goal.setMetadata(new HashMap<>());
            putAll(goal.getMetadata(), keys);
        }
    }

    /** Creates {@code goal}, built but not yet in the tree: the journal admits its definition, then it joins. */
    void create(GoalEntity goal) {
        var proposed = new ArrayList<GoalView>(tree.get().values());
        proposed.add(goal);
        submit(proposed, "new goal " + goal.getId());
        tree.get().put(goal.getId(), goal);
    }

    /**
     * Changes goal definitions as {@code changes} propose. A changed definition of a fulfilled goal reopens it and
     * its fulfilled ancestors in the journal, and the tree takes those statuses at once.
     *
     * @return the goals whose status changed
     */
    List<GoalEntity> redefine(List<Redefinition> changes) {
        if (changes.isEmpty()) return List.of();
        submit(changes.stream().map(Redefinition::proposed).toList(),
                "the changed definition of " + changes.stream().map(change -> change.goal().getId()).toList());
        changes.forEach(Redefinition::apply);
        return applyCommittedStatuses();
    }

    /**
     * Sets metadata on a goal: the definition keys among {@code entries} as a redefinition, the rest (working
     * state) directly.
     *
     * @return the goals whose status changed
     */
    List<GoalEntity> putMetadata(GoalEntity goal, Map<String, ?> entries) {
        var definition = new HashMap<String, Object>();
        var working = new HashMap<String, Object>();
        entries.forEach((key, value) -> (GoalEntityMapping.DEFINITION_KEYS.contains(key) ? definition : working)
                .put(key, value));
        var changed = definition.isEmpty() ? List.<GoalEntity>of() : redefine(List.of(Redefinition.keys(goal, definition)));
        if (goal.getMetadata() == null) goal.setMetadata(new HashMap<>());
        putAll(goal.getMetadata(), working);
        return changed;
    }

    /** Submits a disposition with the current plan, and puts the status the journal committed onto the goal. */
    void dispose(GoalEntity goal, GoalDisposition kind, List<String> followUp, String rationale) {
        try {
            journal.define(tree.get().values());
            journal.dispose(goal.getId(), kind, followUp, rationale);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        applyCommittedStatus(goal);
    }

    /** Sets the goal's status, timestamps and resolution from the journal, as recovery does after a restart. */
    void applyCommittedStatus(GoalEntity goal) {
        try {
            var published = journal.committedGoal(goal.getId(), tree.get().values())
                    .orElseThrow(() -> new IllegalStateException("Goal " + goal.getId() + " is missing from the journal"));
            GoalEntityMapping.applyCommittedStatus(goal, published);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private List<GoalEntity> applyCommittedStatuses() {
        var changed = new ArrayList<GoalEntity>();
        try {
            for (var published : journal.committedGoals(tree.get().values())) {
                GoalEntity goal = tree.get().get(published.source());
                if (goal != null && GoalEntityMapping.applyCommittedStatus(goal, published)) changed.add(goal);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return changed;
    }

    private void submit(List<? extends GoalView> goals, String what) {
        try {
            journal.define(goals);
        } catch (IOException | RuntimeException e) {
            throw new IllegalStateException("The journal refused " + what, e);
        }
    }

    private static void putAll(Map<String, Object> metadata, Map<String, ?> entries) {
        entries.forEach((key, value) -> {
            if (value == null) metadata.remove(key);
            else metadata.put(key, value);
        });
    }
}
