package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Step;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Retires a branch in work order, pausing for adoption evidence and applied writes. */
public final class GoalRetirementFlow {
    private GoalRetirementFlow() {}

    public enum Advance { NEVER, IF_CURRENT, ALWAYS }

    public sealed interface Command extends GoalLifecycleKernel.Command permits Retire, Written, AdoptionReviewed {}
    public record Retire(String goalId, String resolution, Advance advance) implements Command {}
    public record Written(World world) implements Command {}
    public record AdoptionReviewed(World world, String childId, String semanticParentId) implements Command {}

    public sealed interface Phase extends GoalLifecycleKernel.Phase permits AfterWrite, ReviewAdoption {}
    public record AfterWrite(Retire request, String retiredId, String resolution, List<Member> remaining) implements Phase {
        public AfterWrite { remaining = List.copyOf(remaining); }
    }
    public record ReviewAdoption(Retire request, Member child, List<Member> remaining) implements Phase {
        public ReviewAdoption { remaining = List.copyOf(remaining); }
    }

    public sealed interface Effect extends GoalLifecycleKernel.Effect permits WriteGivenUp, SaveRetired, AdoptChild, SelectNext {}
    public record WriteGivenUp(String goalId, String resolution, String cascadeParentId) implements Effect {}
    public record SaveRetired(String goalId, GoalStatus finalStatus, boolean measureSuite) implements Effect {}
    public record AdoptChild(String goalId, String formerParentId, String parentId, String resolution,
                             boolean semantic) implements Effect {}
    public record SelectNext(String goalId, String nextGoalId) implements Effect {}

    public record Member(String goalId, String parentId, String parentResolution, boolean adopt) {}

    static Step step(State state, Command command) {
        return switch (command) {
            case Retire request when state.phase() instanceof GoalLifecycleKernel.Ready
                    || state.phase() instanceof GoalLifecycleKernel.Finished ->
                    retire(state.world(), request, request.goalId(), request.resolution(), null, List.of());
            case Written written when state.phase() instanceof AfterWrite pending ->
                    next(written.world(), pending.request(), childrenThenRemaining(written.world(), pending));
            case AdoptionReviewed reviewed when state.phase() instanceof ReviewAdoption pending
                    && Objects.equals(reviewed.childId(), pending.child().goalId()) -> {
                Member child = pending.child();
                World world = reviewed.world();
                String target = GoalRetirementPolicy.adoptiveParent(world, child.parentId(), reviewed.semanticParentId());
                yield new Step(new State(world.withParent(child.goalId(), target),
                        new AfterWrite(pending.request(), null, null, pending.remaining())),
                        List.of(new AdoptChild(child.goalId(), child.parentId(), target,
                                child.parentResolution(), reviewed.semanticParentId() != null)));
            }
            default -> throw new IllegalStateException("Unexpected retirement command: " + command.getClass().getSimpleName());
        };
    }

    private static Step retire(World world, Retire request, String goalId, String resolution,
                               String parentId, List<Member> remaining) {
        var node = world.node(goalId);
        if (node == null) return next(world, request, remaining);
        var status = GoalRetirementPolicy.statusAfterGiveUp(node.subgoal(),
                node.bank() != null && GoalCriteriaPolicy.allBanked(node.criteria().size(), node.bank()));
        return new Step(new State(world.withStatus(goalId, status),
                new AfterWrite(request, goalId, resolution, remaining)),
                List.of(new WriteGivenUp(goalId, resolution, parentId),
                        new SaveRetired(goalId, status, node.subgoal() && status == GoalStatus.GIVEN_UP)));
    }

    private static List<Member> childrenThenRemaining(World world, AfterWrite pending) {
        if (pending.retiredId() == null) return pending.remaining();
        String parentResolution = pending.resolution();
        List<GoalRetirementPolicy.Child> children = world.children(pending.retiredId()).stream().map(child -> {
            var node = world.node(child.id());
            return new GoalRetirementPolicy.Child(child.id(), child.status(), node.mergeCount(), node.suppressedEvictions());
        }).toList();
        List<Member> queued = new ArrayList<>();
        for (var child : GoalRetirementPolicy.cascade(children)) {
            queued.add(new Member(child.goalId(), pending.retiredId(), parentResolution,
                    child instanceof GoalRetirementPolicy.Adopt));
        }
        queued.addAll(pending.remaining());
        return queued;
    }

    private static Step next(World world, Retire request, List<Member> remaining) {
        if (!remaining.isEmpty()) {
            Member child = remaining.getFirst();
            List<Member> later = remaining.subList(1, remaining.size());
            if (child.adopt()) return new Step(new State(world, new ReviewAdoption(request, child, later)), List.of());
            String cause = child.parentResolution() == null ? "given up" : child.parentResolution();
            return retire(world, request, child.goalId(), "cascade from parent: " + cause, child.parentId(), later);
        }
        boolean advance = request.advance() == Advance.ALWAYS
                || (request.advance() == Advance.IF_CURRENT && Objects.equals(request.goalId(), world.activeGoalId()));
        if (!advance) return new Step(new State(world, new GoalLifecycleKernel.Finished(false)), List.of());
        String next = GoalPromotionPolicy.selectAfterRetirement(world, request.goalId());
        return new Step(new State(world.withPointer(next), new GoalLifecycleKernel.Finished(false)),
                List.of(new SelectNext(request.goalId(), next)));
    }
}
