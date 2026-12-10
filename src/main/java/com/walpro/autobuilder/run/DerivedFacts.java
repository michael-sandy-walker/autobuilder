package com.walpro.autobuilder.run;

import com.walpro.autobuilder.run.build.BuildResult;
import com.walpro.autobuilder.run.build.TestOnlyCompileFailure;
import com.walpro.autobuilder.run.build.TestRequirement;

/**
 * T4-BZ-2: read-time predicates over {@link CycleContextData} — the
 * derived-view family of the T4-BZ family map. Each predicate replaces a formerly stored+decayed
 * signal; the fact is computed where it is read and can never go stale.
 */
public final class DerivedFacts {

    private DerivedFacts() {}

    // T4-BZ-5: the migration bridge is gone — every fact derives from its carrier alone.

    /** T1-DU: the codebase is effectively broken — carried COMPILE_ERROR or a rollback observation. */
    public static boolean buildBroken(CycleContextData ctx) {
        if (ctx == null) return false;
        return (ctx.buildOutcome() != null && ctx.buildOutcome().result() == BuildResult.COMPILE_ERROR)
                || ctx.lastRollback() != null;
    }

    /** T4-BN-3: spec requires tests AND the resolved compile failure is confined to test sources. */
    public static boolean testRepairFocus(CycleContextData ctx) {
        if (ctx == null) return false;
        return TestRequirement.statedIn(ctx.currentGoalDescription())
                && TestOnlyCompileFailure.isTestOnly(ctx);
    }

    /** T2-DD: the consecutive same-failure streak reached the first repeat. */
    public static boolean buildFixLocusStuck(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.sameFailureStreak() >= 2 && ctx.sameFailureStreakKey() != null;
    }

    /** T4-BZ-2: evolution wrote files that no merge has landed yet. */
    public static boolean evolutionOccurred(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.unmergedEvolutionWork();
    }

    /** T4-BZ-2: this cycle's evolution produced a different fingerprint than the previous attempt. */
    public static boolean evolutionFingerprintChanged(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.evolutionFingerprintChangedThisCycle();
    }

    /** Scope guard result: diff matches a DIFFERENT subgoal better than the current one. */
    public static boolean scopeOutOfScope(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.scopeGuardResult() == ScopeGuardResult.OUT_OF_SCOPE;
    }

    /** Scope guard result: diff matches neither the current subgoal nor any better candidate. */
    public static boolean subgoalScopeMismatch(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.scopeGuardResult() == ScopeGuardResult.MISMATCH;
    }


    /**
     * T4-BZ-5: the system-pause toggle — a recorded pause reason (or a stored SYSTEM_PAUSED
     * twin from a recorded state / REST injection, honored until the store is deleted).
     */
    public static boolean systemPaused(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.pausedReason() != null;
    }

    /**
     * The loop's terminal fact: a halt-deciding mechanism recorded a goal-exhausted reason on the
     * context — either a detector (convergence stall, runaway guards, ...) or the coordinator
     * observing the root goal COMPLETED/GIVEN_UP at cycle start. One home: the reason field.
     */
    public static boolean goalExhausted(CycleContextData ctx) {
        if (ctx == null) return false;
        return ctx.goalExhaustedReason() != null;
    }
}
