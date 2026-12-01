package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.IntSupplier;
import java.util.function.Supplier;

/** Turns cycle and post-cycle evidence into requests to advance a goal. */
public final class GoalProgressPolicy {
    private GoalProgressPolicy() {}

    public enum CycleBlock { ROLLED_BACK, SUBGOAL_MISMATCH, OUT_OF_SCOPE, NONE }

    public static CycleBlock cycleBlock(boolean rolledBack, boolean mismatch, boolean outOfScope) {
        if (rolledBack) return CycleBlock.ROLLED_BACK;
        if (mismatch) return CycleBlock.SUBGOAL_MISMATCH;
        return outOfScope ? CycleBlock.OUT_OF_SCOPE : CycleBlock.NONE;
    }

    public static boolean canCompleteFromBank(
            String goalId, BooleanSupplier allBanked, IntSupplier priorMerges, BooleanSupplier noActiveDescendants) {
        return goalId != null && allBanked.getAsBoolean()
                && priorMerges.getAsInt() > 0 && noActiveDescendants.getAsBoolean();
    }

    public sealed interface CycleCompletion permits NoCompletion, AwaitMerge, Fulfill {}

    public record NoCompletion() implements CycleCompletion {}

    public record AwaitMerge() implements CycleCompletion {}

    public record Fulfill(String goalId, String resolution, boolean graduate, List<Integer> graduationCriteria)
            implements CycleCompletion {}

    public static CycleCompletion assessCycleCompletion(
            String goalId, boolean fulfilled, double confidence, String rationale,
            boolean acceptedMutation, boolean merged, BooleanSupplier noOp, IntSupplier priorMerges,
            boolean graduate, List<Integer> graduationCriteria) {
        if (!fulfilled) return new NoCompletion();
        if (acceptedMutation && !merged && !noOp.getAsBoolean() && priorMerges.getAsInt() == 0) {
            return new AwaitMerge();
        }
        String resolution = String.format(Locale.ROOT, "fulfilled (score=%.2f): %s", confidence, rationale);
        return new Fulfill(goalId, resolution, graduate, graduationCriteria);
    }

    public record VerifiedCompletion(String goalId, String resolution) {}

    public static Optional<VerifiedCompletion> beforeConvergencePause(
            String goalId, boolean alreadyBanked, Supplier<Map<Integer, Boolean>> verify) {
        if (alreadyBanked) {
            return Optional.of(new VerifiedCompletion(goalId,
                    "T2-EH: criteria already banked — promoted before convergence-stall pause"));
        }
        if (!GoalCriteriaPolicy.verifiesAll(verify.get())) return Optional.empty();
        return Optional.of(new VerifiedCompletion(goalId,
                "T2-EH: acceptance criteria verified against current code before pause"));
    }

    public static boolean canInspectObservedLeaf(GoalStatus status, int criterionCount) {
        return status == GoalStatus.ACTIVE && criterionCount > 0;
    }

    public static Optional<String> observedLeafRefusal(Optional<String> criterionRefusal,
                                                        BooleanSupplier descriptionSurfaceBuilt) {
        if (criterionRefusal.isPresent()) return criterionRefusal;
        return descriptionSurfaceBuilt.getAsBoolean() ? Optional.empty()
                : Optional.of("the surface its description names is not built yet");
    }

    public static boolean fingerprintEvidenceCanComplete(Double currentScore, Double previousScore) {
        return currentScore != null && currentScore >= 0.75
                && (previousScore == null || currentScore >= previousScore - 0.05);
    }

    public static boolean noDiffMatchesActiveGoal(Object signalGoalId, String activeGoalId) {
        return signalGoalId == null || signalGoalId.toString().equals(activeGoalId);
    }

    /** Existing artifact evidence can veto a no-diff claim before calling a verifier. */
    public static String noDiffRefusal(boolean buildFailed, Map<Integer, Boolean> criteria) {
        if (buildFailed) return "build-failed";
        if (criteria != null && criteria.containsValue(Boolean.FALSE)) return "criteria-unmet";
        return null;
    }

    public enum NoDiffVerdict { ALLOW, VERIFIED_UNMET, VERIFICATION_ABSTAINED }

    public static NoDiffVerdict noDiffVerdict(Map<Integer, Boolean> verified, BooleanSupplier adoptedAndUnchanged) {
        if (verified.containsValue(Boolean.FALSE)) return NoDiffVerdict.VERIFIED_UNMET;
        if (verified.isEmpty() && adoptedAndUnchanged.getAsBoolean()) return NoDiffVerdict.VERIFICATION_ABSTAINED;
        return NoDiffVerdict.ALLOW;
    }
}
