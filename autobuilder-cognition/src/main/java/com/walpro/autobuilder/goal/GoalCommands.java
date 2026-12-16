package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.kernel.domain.goal.GoalPlanning;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.SubgoalOrigin;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

/**
 * T4-MD step 2: the one path that creates a goal or changes its definition or status. A change is shown to the
 * journal first, as the goal would read after it, and applied to the planner's goal only once the journal has
 * committed it: a refused change is never visible in the tree, not even while the journal decides. Before the
 * project's journal exists, the journal admits every change and the planner's own records are the store.
 *
 * <p>A goal's definition is its wording, parent, declared criteria, origin and planning -- typed fields a goal's
 * working state (its metadata map) cannot hold. The tree is the planner's goal map until the goal tree becomes a read
 * model of its own (step 6). Working state is written here too, without the journal (step 5 gives it an owner).
 */
final class GoalCommands {

    private final GoalLifecycleCommands journal;
    private final Supplier<Map<String, GoalEntity>> tree;

    GoalCommands(GoalLifecycleCommands journal, Supplier<Map<String, GoalEntity>> tree) {
        this.journal = journal;
        this.tree = tree;
    }

    /**
     * A proposed change to one goal's definition: its wording, parent, declared criteria, origin and planning. A null
     * part is left as it is.
     */
    record Redefinition(GoalEntity goal, String description, String parentId, List<String> criteria,
                        SubgoalOrigin origin, GoalPlanning planning) {

        static Redefinition of(GoalEntity goal) {
            return new Redefinition(goal, null, null, null, null, null);
        }

        Redefinition wording(String value) {
            return new Redefinition(goal, value, parentId, criteria, origin, planning);
        }

        Redefinition parent(String value) {
            return new Redefinition(goal, description, value, criteria, origin, planning);
        }

        Redefinition criteria(List<String> value) {
            return new Redefinition(goal, description, parentId, value, origin, planning);
        }

        Redefinition origin(SubgoalOrigin value) {
            return new Redefinition(goal, description, parentId, criteria, value, planning);
        }

        Redefinition planning(GoalPlanning value) {
            return new Redefinition(goal, description, parentId, criteria, origin, value);
        }

        /** The planning as {@code change} makes it of the goal's current one (or of the one already proposed). */
        Redefinition planning(UnaryOperator<GoalPlanning> change) {
            return planning(change.apply(planning != null ? planning : goal.getPlanning()));
        }

        /** The goal as it would read after the change. */
        GoalView proposed() {
            return GoalView.revised(goal, description != null ? description : goal.getDescription(),
                    parentId != null ? parentId : goal.getParentId(),
                    criteria != null ? criteria : goal.getAcceptanceCriteria(),
                    origin != null ? origin : goal.getOrigin(),
                    planning != null ? planning : goal.getPlanning());
        }

        private void apply() {
            if (description != null) goal.setDescription(description);
            if (parentId != null) goal.setParentId(parentId);
            if (criteria != null) goal.setAcceptanceCriteria(criteria);
            if (origin != null) goal.setOrigin(origin);
            if (planning != null) goal.setPlanning(planning);
        }
    }

    /**
     * Creates {@code goal}, built but not yet in the tree, with its origin and planning: the journal admits its
     * definition, then it joins.
     */
    void create(GoalEntity goal, SubgoalOrigin origin, GoalPlanning planning) {
        goal.setOrigin(origin);
        goal.setPlanning(planning);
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

    /** Sets a goal's working state; a null value removes the entry. Not part of the definition: no journal. */
    void putWorkingState(GoalEntity goal, Map<String, ?> entries) {
        putAll(goal.getMetadata(), entries);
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
