package com.walpro.autobuilder.kernel;

import com.walpro.autobuilder.goal.GoalStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntPredicate;

/** Decides root closure eligibility and evaluates the subgoal ledger. */
public final class RootClosurePolicy {
    private RootClosurePolicy() {}

    public enum Gate {
        COVERAGE, PACKAGE, BOOT, RUNNABLE_REPAIR, WIRING, TESTS, CRITERIA, INPUT_INTENT
    }

    private static final List<Gate> GATE_ORDER = List.of(
            Gate.COVERAGE, Gate.PACKAGE, Gate.BOOT, Gate.RUNNABLE_REPAIR,
            Gate.WIRING, Gate.TESTS, Gate.CRITERIA, Gate.INPUT_INTENT);

    public sealed interface GateStep permits RequestGate, Stop, CompleteRoot {}

    public record RequestGate(Gate gate, String completionReason) implements GateStep {}

    public record Stop(Gate gate, GateResult result) implements GateStep {}

    public record CompleteRoot(String reason) implements GateStep {
        public String resolution() {
            return "root goal satisfied: " + reason;
        }
    }

    public sealed interface GateResult permits Pass, CriteriaPassed, Blocked, Deferred, Repaired {}

    public record Pass() implements GateResult {}

    public record CriteriaPassed(String reason) implements GateResult {}

    public record Blocked(String reason, List<String> repairGoalIds) implements GateResult {
        public Blocked {
            repairGoalIds = List.copyOf(repairGoalIds);
        }
    }

    public record Deferred(String reason) implements GateResult {}

    public record Repaired(String reason) implements GateResult {}

    public static RequestGate firstGate() {
        return new RequestGate(GATE_ORDER.getFirst(), null);
    }

    public static GateStep afterGate(RequestGate request, GateResult result) {
        if (!(result instanceof Pass || result instanceof CriteriaPassed)) {
            return new Stop(request.gate(), result);
        }
        String reason = result instanceof CriteriaPassed verified ? verified.reason() : request.completionReason();

        int next = GATE_ORDER.indexOf(request.gate()) + 1;
        return next == GATE_ORDER.size()
                ? new CompleteRoot(Objects.requireNonNull(reason))
                : new RequestGate(GATE_ORDER.get(next), reason);
    }

    public enum GapAction {
        CREATE, KEEP_QUEUED, DROP_EXHAUSTED, DROP_RELEASED, REOPEN
    }

    public static GapAction coverageGap(GoalStatus matchingStatus, boolean letGo) {
        if (matchingStatus == null) return GapAction.CREATE;
        return switch (matchingStatus) {
            case ACTIVE -> GapAction.KEEP_QUEUED;
            case GIVEN_UP -> GapAction.DROP_EXHAUSTED;
            case COMPLETED, SUBSUMED -> letGo ? GapAction.DROP_RELEASED : GapAction.REOPEN;
        };
    }

    public static boolean reopenRootForNewCoverage(GoalStatus status) {
        return status == GoalStatus.COMPLETED || status == GoalStatus.GIVEN_UP;
    }

    public static boolean canEvaluate(GoalStatus rootStatus, List<GoalStatus> subgoals) {
        return rootStatus == GoalStatus.ACTIVE && !subgoals.isEmpty()
                && subgoals.stream().noneMatch(status -> status == GoalStatus.ACTIVE);
    }

    public sealed interface LedgerOutcome permits RunGates, RecoverBlockers {}

    public record RunGates(List<String> passingCriteria, String completionRationale) implements LedgerOutcome {}

    public record RecoverBlockers(String rootId, List<String> blockers) implements LedgerOutcome {}

    public sealed interface RecoveryOutcome permits Reopened, GiveUpRoot {}

    public record Reopened(int count) implements RecoveryOutcome {}

    public record GiveUpRoot(String rootId, List<String> blockers, String rationale) implements RecoveryOutcome {
        public String resolution() {
            return "root goal exhausted: " + rationale;
        }
    }

    public static LedgerOutcome afterLedger(String rootId, List<String> blockers,
                                            List<String> passingCriteria, int passing, int subsumed) {
        if (!blockers.isEmpty()) return new RecoverBlockers(rootId, List.copyOf(blockers));
        String rationale = "closure ledger clear: " + passing + " subgoal(s) accounted for"
                + (subsumed > 0 ? " (" + subsumed + " subsumed)" : "");
        return new RunGates(List.copyOf(passingCriteria), rationale);
    }

    public static RecoveryOutcome afterRecovery(RecoverBlockers recovery, int reopened) {
        if (reopened > 0) return new Reopened(reopened);
        return new GiveUpRoot(recovery.rootId(), recovery.blockers(),
                recovery.blockers().size() + " subgoal(s) blocking closure");
    }

    public static boolean reopenContradictedCompletion(GoalStatus status, LedgerCheck check, int priorReopens) {
        return status == GoalStatus.COMPLETED && !check.passes() && priorReopens < 1;
    }

    public static boolean reopenStaleGiveUp(GoalStatus status, LedgerCheck check,
                                             int priorReopens, boolean suiteImproved) {
        return status == GoalStatus.GIVEN_UP && suiteImproved && !check.passes() && priorReopens < 1;
    }

    public static boolean blocksRoot(LedgerCheck check, boolean extra) {
        return !check.passes() && !extra;
    }

    public record LedgerCheck(boolean passes, String reason) {}

    /** Authored criteria remain advisory when they have no passing observation. */
    public static LedgerCheck check(GoalStatus status, int criterionCount, Map<Integer, Boolean> bank,
                                    IntPredicate authored) {
        if (status == GoalStatus.SUBSUMED) return new LedgerCheck(true, "subsumed");
        if (status == GoalStatus.ACTIVE) return new LedgerCheck(false, "still ACTIVE");
        if (criterionCount == 0) {
            return status == GoalStatus.COMPLETED
                    ? new LedgerCheck(true, "completed; description was the requirement")
                    : new LedgerCheck(false, "no acceptanceCriteria declared");
        }

        List<Integer> unmet = new ArrayList<>();
        int authoredUnmet = 0;
        for (int position = 1; position <= criterionCount; position++) {
            if (Boolean.TRUE.equals(bank.get(position))) continue;
            if (authored.test(position)) {
                authoredUnmet++;
            } else {
                unmet.add(position);
            }
        }
        if (!unmet.isEmpty()) return new LedgerCheck(false, status + " with unmet criteria " + unmet);
        if (authoredUnmet > 0) {
            return new LedgerCheck(true, "spec-bound criteria banked (" + authoredUnmet
                    + " unmet AUTHORED criterion(s) advisory, not blocking)");
        }
        String reason = status == GoalStatus.COMPLETED ? "all criteria banked" : "criteria banked despite " + status;
        return new LedgerCheck(true, reason);
    }
}
