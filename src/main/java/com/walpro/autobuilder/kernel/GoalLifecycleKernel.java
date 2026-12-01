package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.ClaimRefutation;
import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalCompletionPolicy.Transition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** Executes goal lifecycle commands against immutable state and explicit observations. */
public final class GoalLifecycleKernel {
    private GoalLifecycleKernel() {}

    /** A null bank represents absent evidence. */
    public record Goal(GoalPromotionPolicy.Goal position, boolean subgoal,
                       List<String> criteria, Map<Integer, Boolean> bank, int mergeCount, int suppressedEvictions) {
        public Goal(GoalPromotionPolicy.Goal position, boolean subgoal, List<String> criteria,
                    Map<Integer, Boolean> bank) {
            this(position, subgoal, criteria, bank, 0, 0);
        }

        Goal withPosition(GoalPromotionPolicy.Goal updated) {
            return new Goal(updated, subgoal, criteria, bank, mergeCount, suppressedEvictions);
        }

        public Goal {
            criteria = Collections.unmodifiableList(new ArrayList<>(criteria));
            if (bank != null) bank = Collections.unmodifiableMap(new LinkedHashMap<>(bank));
        }
    }

    /** Goals are ordered by the application's work order. */
    public record World(String rootId, String activeGoalId, List<Goal> goals, Set<String> heldLeaves)
            implements GoalPromotionPolicy.Tree {
        public World {
            goals = List.copyOf(goals);
            heldLeaves = Set.copyOf(heldLeaves);
        }

        public Goal node(String id) {
            return goals.stream().filter(goal -> Objects.equals(goal.position().id(), id))
                    .findFirst().orElse(null);
        }

        @Override public GoalPromotionPolicy.Goal goal(String id) {
            Goal node = node(id);
            return node == null ? null : node.position();
        }

        @Override public List<GoalPromotionPolicy.Goal> children(String id) {
            return goals.stream().filter(Goal::subgoal).map(Goal::position)
                    .filter(goal -> Objects.equals(goal.parentId(), id)).toList();
        }

        World withBank(String goalId, Map<Integer, Boolean> updated) {
            var changed = goals.stream().map(goal -> goal.position().id().equals(goalId)
                    ? new Goal(goal.position(), goal.subgoal(), goal.criteria(), updated,
                            goal.mergeCount(), goal.suppressedEvictions()) : goal).toList();
            return new World(rootId, activeGoalId, changed, heldLeaves);
        }

        World withPointer(String next) {
            return new World(rootId, next, goals, heldLeaves);
        }

        World plannedOnce(String goalId) {
            var updated = goals.stream().map(goal -> {
                var position = goal.position();
                return position.id().equals(goalId) ? goal.withPosition(new GoalPromotionPolicy.Goal(
                        goalId, position.parentId(), position.status(), true)) : goal;
            }).toList();
            return new World(rootId, activeGoalId, updated, heldLeaves);
        }

        World withStatus(String goalId, GoalStatus status) {
            var updated = goals.stream().map(goal -> {
                var position = goal.position();
                return position.id().equals(goalId) ? goal.withPosition(new GoalPromotionPolicy.Goal(
                        goalId, position.parentId(), status, position.plannedOnce())) : goal;
            }).toList();
            return new World(rootId, activeGoalId, updated, heldLeaves);
        }
        World withParent(String goalId, String parentId) {
            var updated = goals.stream().map(goal -> {
                var position = goal.position();
                return position.id().equals(goalId) ? goal.withPosition(new GoalPromotionPolicy.Goal(
                        goalId, parentId, position.status(), position.plannedOnce())) : goal;
            }).toList();
            return new World(rootId, activeGoalId, updated, heldLeaves);
        }

    }

    public sealed interface Command permits CompleteGoal, ClaimChecked, CompletionApplied, RootChecked, PlanningFinished, GoalRetirementFlow.Command, GoalExhaustionFlow.Command {}

    public record CompleteGoal(String goalId, String resolution, boolean promote, boolean bankCriteria) implements Command {}
    public record ClaimChecked(String goalId, Optional<ClaimRefutation> refutation, World world) implements Command {}
    public record CompletionApplied(World world) implements Command {}
    public record RootChecked(World world) implements Command {}
    public record PlanningFinished(World world, int injected) implements Command {}

    public sealed interface Phase permits Ready, VerifyClaim, ObserveCompletion, CheckRoot, Plan, CheckRootAfterPromotion, Finished, GoalRetirementFlow.Phase, GoalExhaustionFlow.Phase {}

    public record Ready() implements Phase {}
    public record VerifyClaim(CompleteGoal command, GoalCompletionPolicy.VerificationRequired verification) implements Phase {}
    public record ObserveCompletion(String goalId) implements Phase {}
    public record CheckRoot(String goalId, GoalPromotionPolicy.NextWork work) implements Phase {}
    public record Plan(String goalId, GoalPromotionPolicy.NextWork work) implements Phase {}
    public record CheckRootAfterPromotion(String goalId) implements Phase {}
    public record Finished(boolean promoted) implements Phase {}

    public sealed interface Effect permits WriteBank, ApplyCompletion, RefutationRepair, ClearNoOp,
            MarkPlanned, AdvancePointer, RequestReplan, FinishPromotion, GoalRetirementFlow.Effect, GoalExhaustionFlow.Effect {}

    public record WriteBank(String goalId, GoalCriteriaPolicy.CriteriaChange change, boolean refutation) implements Effect {}
    public record ApplyCompletion(Transition transition) implements Effect {}
    public record RefutationRepair(String goalId, ClaimRefutation evidence) implements Effect {}
    public record ClearNoOp() implements Effect {}
    public record MarkPlanned(String goalId) implements Effect {}
    public record AdvancePointer(String nextGoalId) implements Effect {}
    public record RequestReplan() implements Effect {}
    public record FinishPromotion(String completedGoalId) implements Effect {}

    public record State(World world, Phase phase) {
        public static State ready(World world) {
            return new State(world, new Ready());
        }
    }

    public record Step(State state, List<Effect> effects) {
        public Step {
            effects = List.copyOf(effects);
        }
    }

    public static Step step(State state, Command command) {
        World world = state.world();
        return switch (command) {
            case GoalRetirementFlow.Command retirement -> GoalRetirementFlow.step(state, retirement);
            case GoalExhaustionFlow.Command exhaustion -> GoalExhaustionFlow.step(state, exhaustion);
            case CompleteGoal request when state.phase() instanceof Ready || state.phase() instanceof Finished -> begin(world, request);
            case ClaimChecked checked when state.phase() instanceof VerifyClaim verify
                    && Objects.equals(checked.goalId(), verify.command().goalId()) ->
                    apply(checked.world(), verify.command(), GoalCompletionPolicy.resolve(verify.verification(), checked.refutation()),
                            new ArrayList<>());
            case CompletionApplied applied when state.phase() instanceof ObserveCompletion observed ->
                    afterCompletion(applied.world(), observed.goalId());
            case RootChecked checked when state.phase() instanceof CheckRoot root -> {
                World refreshed = checked.world();
                var rootGoal = refreshed.goal(refreshed.rootId());
                yield rootGoal != null && rootGoal.status() != GoalStatus.ACTIVE
                        ? advance(refreshed, root.goalId(), root.work(), null, false)
                        : next(refreshed, new Plan(root.goalId(), root.work()), List.of());
            }
            case RootChecked checked when state.phase() instanceof CheckRootAfterPromotion promotion ->
                    next(checked.world(), new Finished(true), List.of(new FinishPromotion(promotion.goalId())));
            case PlanningFinished planned when state.phase() instanceof Plan plan ->
                    advance(planned.world(), plan.goalId(), plan.work(), plan.work().planUnderGoalId(),
                            planned.injected() == 0);
            default -> throw new IllegalStateException("Unexpected completion command: " + command.getClass().getSimpleName());
        };
    }

    private static Step begin(World world, CompleteGoal command) {
        Goal goal = world.node(command.goalId());
        if (goal == null) return next(world, new Finished(false), List.of());

        List<Effect> effects = new ArrayList<>();
        if (command.bankCriteria() && !goal.criteria().isEmpty()) {
            var change = new GoalCriteriaPolicy.ReplaceBank(GoalCriteriaPolicy.fulfilledCriteria(goal.criteria().size()));
            effects.add(new WriteBank(command.goalId(), change, false));
            world = world.withBank(command.goalId(), change.remaining());
        }

        long activeChildren = world.children(command.goalId()).stream()
                .filter(child -> child.status() == GoalStatus.ACTIVE).count();
        var snapshot = new GoalCompletionPolicy.Snapshot(
                new GoalCompletionPolicy.Request(command.goalId(), command.resolution()),
                new GoalCompletionPolicy.State(goal.position().status(), world.activeGoalId()),
                activeChildren, activeChildren == 0 ? null : GoalPromotionPolicy.firstActiveLeaf(world, command.goalId()));
        return switch (GoalCompletionPolicy.prepare(snapshot)) {
            case GoalCompletionPolicy.VerificationRequired verify ->
                    next(world, new VerifyClaim(command, verify), effects);
            case Transition ready -> apply(world, command, ready, effects);
        };
    }

    private static Step apply(World world, CompleteGoal command, Transition transition, List<Effect> effects) {
        effects.add(new ApplyCompletion(transition));
        return switch (transition.reason()) {
            case GoalCompletionPolicy.ActiveChildren children -> {
                if (command.promote()) effects.add(new ClearNoOp());
                yield next(world.withPointer(transition.after().activeGoalId()), new Finished(command.promote()), effects);
            }
            case GoalCompletionPolicy.Refuted refuted -> {
                if (command.promote()) {
                    Goal goal = world.node(command.goalId());
                    if (goal.bank() != null) {
                        var change = GoalCriteriaPolicy.afterRefutation(
                                goal.criteria(), goal.bank(), refuted.evidence().refutedCriteria());
                        effects.add(new WriteBank(command.goalId(), change, true));
                        world = world.withBank(command.goalId(), change instanceof GoalCriteriaPolicy.ReplaceBank kept ? kept.remaining() : null);
                    }
                    effects.add(new RefutationRepair(command.goalId(), refuted.evidence()));
                }
                yield next(world, new Finished(false), effects);
            }
            case GoalCompletionPolicy.Complete completed -> next(world.withStatus(command.goalId(), GoalStatus.COMPLETED),
                    command.promote() ? new ObserveCompletion(command.goalId()) : new Finished(false), effects);
        };
    }

    private static Step afterCompletion(World world, String goalId) {
        var work = GoalPromotionPolicy.afterCompletion(world, goalId);
        return work.planUnderGoalId() == null
                ? advance(world, goalId, work, null, false)
                : next(world, new CheckRoot(goalId, work), List.of());
    }

    private static Step advance(World world, String goalId, GoalPromotionPolicy.NextWork work,
                                String plannedUnder, boolean deduped) {
        List<Effect> effects = new ArrayList<>();
        if (plannedUnder != null) {
            effects.add(new MarkPlanned(plannedUnder));
            world = world.plannedOnce(plannedUnder);
        }
        String nextGoalId = GoalPromotionPolicy.selectNext(world, work, plannedUnder);
        effects.add(new AdvancePointer(nextGoalId));
        effects.add(new ClearNoOp());
        World advanced = world.withPointer(nextGoalId);
        if (!deduped) {
            return next(advanced, new CheckRootAfterPromotion(goalId), effects);
        }
        effects.add(new RequestReplan());
        effects.add(new FinishPromotion(goalId));
        return next(advanced, new Finished(true), effects);
    }

    private static Step next(World world, Phase phase, List<Effect> effects) {
        return new Step(new State(world, phase), effects);
    }
}
