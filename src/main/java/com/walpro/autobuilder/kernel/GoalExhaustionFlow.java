package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.kernel.GoalLifecycleKernel.State;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.Step;
import com.walpro.autobuilder.kernel.GoalLifecycleKernel.World;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Sequences recovery evidence and decisions for an exhausted subgoal. */
public final class GoalExhaustionFlow {
    private GoalExhaustionFlow() {}

    public sealed interface Command extends GoalLifecycleKernel.Command
            permits Exhaust, BankRead, Verified, ReplacementApplied, RetryRead, DivisionRead, RecoveryApplied {}
    public record Exhaust(String goalId, boolean merged, int suppressions, int suppressionCap,
                          int exhausted, int limit) implements Command {}
    public record BankRead(boolean satisfied) implements Command {}
    public record Verified(Map<Integer, Boolean> criteria, List<String> declared) implements Command {}
    public record ReplacementApplied(World world, List<String> replacementIds) implements Command {}
    public record RetryRead(boolean extra, int retriesUsed, int budget) implements Command {}
    public record DivisionRead(boolean extra) implements Command {}
    public record RecoveryApplied(World world) implements Command {}

    public sealed interface Phase extends GoalLifecycleKernel.Phase
            permits ReadBank, Verify, Replace, ReadRetry, ReadDivision, ApplyRecovery {}
    public record ReadBank(Exhaust request) implements Phase {}
    public record Verify(Exhaust request) implements Phase {}
    public enum Replacement { RESCOPE, DIVIDE }
    public record Replace(Exhaust request, Replacement kind, List<String> unmetCriteria) implements Phase {}
    public record ReadRetry(Exhaust request, List<String> unmetCriteria) implements Phase {}
    public record ReadDivision(Exhaust request, List<String> unmetCriteria) implements Phase {}
    public record ApplyRecovery(Exhaust request, boolean retired) implements Phase {}

    public sealed interface Effect extends GoalLifecycleKernel.Effect
            permits Suppress, SuppressionLimit, Halt, Bank, Complete, RecordRetry, Replaced, GiveUp, Recover, Runaway {}
    public record Suppress(String goalId, int count, int limit) implements Effect {}
    public record SuppressionLimit(String goalId, int count, int limit) implements Effect {}
    public record Halt(String reason) implements Effect {}
    public record Bank(String goalId, Map<Integer, Boolean> criteria, boolean fulfilled) implements Effect {
        public Bank { criteria = Collections.unmodifiableMap(new LinkedHashMap<>(criteria)); }
    }
    public record Complete(String goalId, String resolution, boolean previouslyBanked) implements Effect {}
    public record RecordRetry(String goalId, int used, int budget, boolean granted) implements Effect {}
    public record Replaced(String goalId, Replacement kind, List<String> replacements, int exhaustionCount) implements Effect {
        public Replaced { replacements = List.copyOf(replacements); }
    }
    public record GiveUp(String goalId, int exhaustionCount, int limit, String resolution) implements Effect {}
    public record Recover() implements Effect {}
    public record Runaway(int exhaustionCount) implements Effect {}

    static Step step(State state, Command command) {
        World world = state.world();
        return switch (command) {
            case Exhaust request when state.phase() instanceof GoalLifecycleKernel.Ready
                    || state.phase() instanceof GoalLifecycleKernel.Finished -> begin(world, request);
            case BankRead bank when state.phase() instanceof ReadBank read ->
                    bank.satisfied() ? complete(world, read.request(), true, List.of())
                            : next(world, new Verify(read.request()), List.of());
            case Verified verified when state.phase() instanceof Verify pending ->
                    verify(world, pending.request(), verified);
            case ReplacementApplied applied when state.phase() instanceof Replace pending -> {
                if (!applied.replacementIds().isEmpty()) {
                    yield done(applied.world(), new Replaced(pending.request().goalId(), pending.kind(),
                            applied.replacementIds(), pending.request().exhausted() + 1));
                }
                yield pending.kind() == Replacement.RESCOPE
                        ? next(applied.world(), new ReadRetry(pending.request(), pending.unmetCriteria()), List.of())
                        : giveUp(applied.world(), pending.request(), List.of());
            }
            case RetryRead retry when state.phase() instanceof ReadRetry pending -> retry(world, pending, retry);
            case DivisionRead division when state.phase() instanceof ReadDivision pending ->
                    division.extra() ? giveUp(world, pending.request(), List.of())
                            : next(world, new Replace(pending.request(), Replacement.DIVIDE, pending.unmetCriteria()), List.of());
            case RecoveryApplied applied when state.phase() instanceof ApplyRecovery recovery ->
                    recovery.retired()
                            ? done(applied.world(), recovery.request().exhausted() + 1 >= recovery.request().limit()
                                    ? new Runaway(recovery.request().exhausted() + 1) : new Recover())
                            : next(applied.world(), new GoalLifecycleKernel.Finished(false), List.of());
            default -> throw new IllegalStateException("Unexpected exhaustion command: " + command.getClass().getSimpleName());
        };
    }

    private static Step begin(World world, Exhaust request) {
        if (request.merged() && GoalExhaustionPolicy.suppressAfterMerge(request.suppressions(), request.suppressionCap())) {
            return done(world, new Suppress(request.goalId(), request.suppressions() + 1, request.suppressionCap()));
        }
        List<Effect> effects = new ArrayList<>();
        if (request.merged()) {
            effects.add(new SuppressionLimit(request.goalId(), request.suppressions(), request.suppressionCap()));
        }
        if (request.goalId() == null) {
            effects.add(new Halt("null-subgoal-halt"));
            return next(world, new GoalLifecycleKernel.Finished(false), effects);
        }
        return next(world, new ReadBank(request), effects);
    }

    private static Step verify(World world, Exhaust request, Verified verified) {
        var result = GoalExhaustionPolicy.afterVerification(verified.criteria(), request.exhausted(), request.limit());
        List<Effect> effects = new ArrayList<>();
        if (result.bankResults()) {
            effects.add(new Bank(request.goalId(), verified.criteria(), result.fulfilled()));
            world = world.withBank(request.goalId(), verified.criteria());
        }
        if (result.fulfilled()) return complete(world, request, false, effects);

        List<String> unmet = unmetCriteria(verified);
        return result.rescopeResidue()
                ? next(world, new Replace(request, Replacement.RESCOPE, unmet), effects)
                : next(world, new ReadRetry(request, unmet), effects);
    }

    private static List<String> unmetCriteria(Verified verified) {
        if (verified.declared() == null || verified.declared().isEmpty()) return List.of();
        return verified.criteria().entrySet().stream()
                .filter(entry -> !entry.getValue() && entry.getKey() >= 1 && entry.getKey() <= verified.declared().size())
                .map(entry -> verified.declared().get(entry.getKey() - 1)).toList();
    }

    private static Step retry(World world, ReadRetry pending, RetryRead retry) {
        Exhaust request = pending.request();
        List<Effect> effects = new ArrayList<>();
        if (!retry.extra()) {
            int used = retry.retriesUsed() + 1;
            boolean granted = GoalExhaustionPolicy.retryGranted(used, retry.budget());
            effects.add(new RecordRetry(request.goalId(), used, retry.budget(), granted));
            if (granted) return next(world, new GoalLifecycleKernel.Finished(false), effects);
        }
        return GoalExhaustionPolicy.mayReplace(request.exhausted(), request.limit())
                ? next(world, new ReadDivision(request, pending.unmetCriteria()), effects)
                : giveUp(world, request, effects);
    }

    private static Step complete(World world, Exhaust request, boolean banked, List<Effect> prior) {
        List<Effect> effects = new ArrayList<>(prior);
        effects.add(new Complete(request.goalId(), banked
                ? "exhausted but all criteria cumulatively satisfied"
                : "exhausted but output verification confirmed all acceptance criteria", banked));
        return next(world, new ApplyRecovery(request, false), effects);
    }

    private static Step giveUp(World world, Exhaust request, List<Effect> prior) {
        int count = request.exhausted() + 1;
        List<Effect> effects = new ArrayList<>(prior);
        effects.add(new GiveUp(request.goalId(), count, request.limit(),
                "exhausted after " + count + " cycles without merge"));
        return next(world, new ApplyRecovery(request, true), effects);
    }

    private static Step done(World world, Effect effect) {
        return next(world, new GoalLifecycleKernel.Finished(false), List.of(effect));
    }

    private static Step next(World world, GoalLifecycleKernel.Phase phase, List<? extends Effect> effects) {
        return new Step(new State(world, phase), List.copyOf(effects));
    }
}
