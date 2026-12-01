package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;
import com.walpro.autobuilder.goal.SubsumptionReason;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Step;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Retires a branch in work order, pausing for adoption evidence and applied writes. */
public final class GoalRetirementFlow {
    private GoalRetirementFlow() {}

    public enum Advance { NEVER, IF_CURRENT, ALWAYS }
    public enum ReopenKind { REACTIVATE, CONTRADICTED, SUITE_MOVED, TWIN, GATE_OBSERVATION, ROOT_WORK }

    public sealed interface Command extends GoalLifecycleKernel.Command
            permits Retire, Written, AdoptionReviewed, Reopen, ReopenObserved, Subsume, SubsumptionWritten,
                    CheckPrune, PruneVerified, ReviewRemoval, RemovalInspected, CheckPrunedPointer, RemainingWork {}
    public record Retire(String goalId, String resolution, Advance advance) implements Command {}
    public record Written(World world) implements Command {}
    public record AdoptionReviewed(World world, String childId, String semanticParentId) implements Command {}
    public record Reopen(String goalId) implements Command {}
    public record ReopenObserved(String goalId, ReopenKind kind, int priorReopens, String observation) implements Command {}
    public record Subsume(String goalId, String resolution, SubsumptionReason reason) implements Command {}
    public record SubsumptionWritten(World world) implements Command {}
    public record CheckPrune(String goalId, boolean canVerify) implements Command {}
    public record PruneVerified(Map<Integer, Boolean> criteria) implements Command {}
    public record ReviewRemoval(String goalId, String cycleGoalId, String evolutionFingerprint,
                                String evaluatedFingerprint, boolean raisedByGate) implements Command {}
    public record RemovalInspected(boolean fulfilled, boolean operatorInput) implements Command {}
    public record CheckPrunedPointer(GoalStatus status) implements Command {}
    public record RemainingWork(List<String> orderedGoalIds) implements Command {}

    public sealed interface Phase extends GoalLifecycleKernel.Phase
            permits AfterWrite, ReviewAdoption, AdvanceAfterSubsumption, VerifyPrune, InspectRemoval, ReadRemainingWork {}
    public record AdvanceAfterSubsumption(String goalId) implements Phase {}
    public record VerifyPrune(String goalId, List<String> criteria) implements Phase {
        public VerifyPrune { criteria = List.copyOf(criteria); }
    }
    public record InspectRemoval(String goalId) implements Phase {}
    public record ReadRemainingWork() implements Phase {}
    public record AfterWrite(Retire request, String retiredId, String resolution, List<Member> remaining) implements Phase {
        public AfterWrite { remaining = List.copyOf(remaining); }
    }
    public record ReviewAdoption(Retire request, Member child, List<Member> remaining) implements Phase {
        public ReviewAdoption { remaining = List.copyOf(remaining); }
    }

    public sealed interface Effect extends GoalLifecycleKernel.Effect
            permits WriteGivenUp, SaveRetired, AdoptChild, SelectNext, ReopenGoal, WriteSubsumed,
                    FulfillBeforePrune, RemovalDecision {}
    public record WriteGivenUp(String goalId, String resolution, String cascadeParentId) implements Effect {}
    public record SaveRetired(String goalId, GoalStatus finalStatus, boolean measureSuite) implements Effect {}
    public record AdoptChild(String goalId, String formerParentId, String parentId, String resolution,
                             boolean semantic) implements Effect {}
    public record SelectNext(String goalId, String nextGoalId) implements Effect {}
    public record ReopenGoal(String goalId, ReopenKind kind, boolean clearCompleted, boolean clearResolution,
                             boolean clearBank, Integer closureReopens, boolean resetStagnation,
                             String observation) implements Effect {}
    public record WriteSubsumed(String goalId, String resolution, SubsumptionReason reason) implements Effect {}
    public record FulfillBeforePrune(String goalId, String resolution) implements Effect {}
    public enum RemovalOutcome { UNEVALUATED, GATE_OBSERVATION, FULFILLED, OPERATOR_INPUT, SUPERSEDE }
    public record RemovalDecision(String goalId, RemovalOutcome outcome) implements Effect {}

    public record Member(String goalId, String parentId, String parentResolution, boolean adopt) {}

    static Step step(State state, Command command) {
        return switch (command) {
            case Retire request when ready(state) ->
                    retire(state.world(), request, request.goalId(), request.resolution(), null, List.of());
            case Reopen reopen when ready(state) -> reopen(state.world(), reopen.goalId());
            case ReopenObserved reopen when ready(state) -> reopenObserved(state.world(), reopen);
            case Subsume subsume when ready(state) -> subsume(state.world(), subsume);
            case SubsumptionWritten written when state.phase() instanceof AdvanceAfterSubsumption pending ->
                    selectNext(written.world(), pending.goalId());
            case CheckPrune prune when ready(state) -> checkPrune(state.world(), prune);
            case ReviewRemoval removal when ready(state) -> reviewRemoval(state.world(), removal);
            case RemovalInspected inspected when state.phase() instanceof InspectRemoval removal ->
                    removalDecision(state.world(), removal.goalId(), inspected.fulfilled() ? RemovalOutcome.FULFILLED
                            : inspected.operatorInput() ? RemovalOutcome.OPERATOR_INPUT : RemovalOutcome.SUPERSEDE);
            case CheckPrunedPointer check when ready(state) ->
                    GoalPromotionPolicy.shouldReplaceAfterPruning(check.status())
                            ? new Step(new State(state.world(), new ReadRemainingWork()), List.of())
                            : finish(state.world(), List.of());
            case RemainingWork work when state.phase() instanceof ReadRemainingWork ->
                    GoalPromotionPolicy.firstAfterPruning(work.orderedGoalIds())
                            .map(id -> finish(state.world().withPointer(id),
                                    List.of(new SelectNext(state.world().activeGoalId(), id))))
                            .orElseGet(() -> finish(state.world(), List.of()));
            case PruneVerified verified when state.phase() instanceof VerifyPrune pending ->
                    verified.criteria().size() == pending.criteria().size()
                            && verified.criteria().values().stream().allMatch(Boolean::booleanValue)
                            ? finish(state.world(), List.of(new FulfillBeforePrune(pending.goalId(),
                                    "acceptance criteria verified against current code -- fulfilled instead of superseded by replanning")))
                            : finish(state.world(), List.of());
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

    private static boolean ready(State state) {
        return state.phase() instanceof GoalLifecycleKernel.Ready || state.phase() instanceof GoalLifecycleKernel.Finished;
    }

    private static Step reopen(World world, String goalId) {
        List<GoalLifecycleKernel.Effect> effects = new ArrayList<>();
        for (String id : GoalRetirementPolicy.reactivationOrder(world, goalId)) {
            world = world.withStatus(id, GoalStatus.ACTIVE);
            effects.add(new ReopenGoal(id, ReopenKind.REACTIVATE, true, true, false, null, false, null));
        }
        return finish(world, effects);
    }

    private static Step reopenObserved(World world, ReopenObserved command) {
        var goal = world.goal(command.goalId());
        if (goal == null) return finish(world, List.of());
        var status = goal.status();
        boolean eligible = switch (command.kind()) {
            case CONTRADICTED -> status == GoalStatus.COMPLETED && command.priorReopens() < 1;
            case SUITE_MOVED -> status == GoalStatus.GIVEN_UP && command.priorReopens() < 1;
            case TWIN -> status == GoalStatus.COMPLETED || status == GoalStatus.SUBSUMED;
            case GATE_OBSERVATION -> status == GoalStatus.GIVEN_UP;
            case ROOT_WORK -> RootClosurePolicy.reopenRootForNewCoverage(status);
            case REACTIVATE -> throw new IllegalArgumentException("Use Reopen for explicit reactivation");
        };
        if (!eligible) return finish(world, List.of());

        var kind = command.kind();
        boolean clearBank = kind == ReopenKind.TWIN || kind == ReopenKind.GATE_OBSERVATION;
        Integer closureReopens = switch (kind) {
            case CONTRADICTED -> 1;
            case TWIN, GATE_OBSERVATION -> command.priorReopens() + 1;
            default -> null;
        };
        var updated = world.withStatus(command.goalId(), GoalStatus.ACTIVE);
        if (clearBank) updated = updated.withBank(command.goalId(), null);
        return finish(updated, List.of(new ReopenGoal(command.goalId(), kind, kind != ReopenKind.SUITE_MOVED,
                false, clearBank, closureReopens, kind == ReopenKind.SUITE_MOVED || kind == ReopenKind.GATE_OBSERVATION,
                kind == ReopenKind.GATE_OBSERVATION ? command.observation() : null)));
    }

    private static Step subsume(World world, Subsume command) {
        if (world.node(command.goalId()) == null) return finish(world, List.of());
        var transition = GoalRetirementPolicy.subsume(command.goalId(), world.activeGoalId());
        var updated = world.withStatus(transition.goalId(), transition.status());
        var effects = List.<GoalLifecycleKernel.Effect>of(
                new WriteSubsumed(transition.goalId(), command.resolution(), command.reason()));
        return transition.selectNext()
                ? new Step(new State(updated, new AdvanceAfterSubsumption(transition.goalId())), effects)
                : finish(updated, effects);
    }

    private static Step checkPrune(World world, CheckPrune prune) {
        var goal = world.node(prune.goalId());
        if (goal == null || goal.position().status() != GoalStatus.ACTIVE
                || GoalPromotionPolicy.hasActiveDescendants(world, prune.goalId())) {
            return finish(world, List.of());
        }
        if (goal.bank() != null && GoalCriteriaPolicy.allBanked(goal.criteria().size(), goal.bank())) {
            return finish(world, List.of(new FulfillBeforePrune(prune.goalId(),
                    "criteria already banked -- fulfilled instead of superseded by replanning")));
        }
        var criteria = goal.criteria().stream().filter(Objects::nonNull).toList();
        return prune.canVerify() && !criteria.isEmpty()
                ? new Step(new State(world, new VerifyPrune(prune.goalId(), criteria)), List.of())
                : finish(world, List.of());
    }

    private static Step reviewRemoval(World world, ReviewRemoval removal) {
        if (Objects.equals(removal.goalId(), removal.cycleGoalId()) && removal.evolutionFingerprint() != null
                && !Objects.equals(removal.evolutionFingerprint(), removal.evaluatedFingerprint())) {
            return removalDecision(world, removal.goalId(), RemovalOutcome.UNEVALUATED);
        }
        if (removal.raisedByGate()) return removalDecision(world, removal.goalId(), RemovalOutcome.GATE_OBSERVATION);
        return new Step(new State(world, new InspectRemoval(removal.goalId())), List.of());
    }

    private static Step removalDecision(World world, String goalId, RemovalOutcome outcome) {
        return finish(world, List.of(new RemovalDecision(goalId, outcome)));
    }

    private static Step finish(World world, List<GoalLifecycleKernel.Effect> effects) {
        return new Step(new State(world, new GoalLifecycleKernel.Finished(false)), effects);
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
        return advance ? selectNext(world, request.goalId()) : finish(world, List.of());
    }

    private static Step selectNext(World world, String goalId) {
        String next = GoalPromotionPolicy.selectAfterRetirement(world, goalId);
        return finish(world.withPointer(next), List.of(new SelectNext(goalId, next)));
    }
}
