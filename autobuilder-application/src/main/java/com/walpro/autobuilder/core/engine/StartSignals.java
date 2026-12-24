package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.platform.TuningParameterStore;
import com.walpro.autobuilder.run.ParticipationWindow;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;

/** The windows the adaptive strategy begins with when nothing was carried over. */
final class StartSignals {

    private StartSignals() {
    }

    // Boost tuning: enough to rank, not “permanent”
    private static final double STRONG = 0.80;
    private static final double MEDIUM = 0.50;
    private static final double WEAK = 0.20;

    // T4-BZ-4: the old decay constants survive as decay-equivalents — they state each seed
    // window's validity horizon (via the shared lifetime formula), so an unrefreshed seed
    // expires at exactly the age the old decay arithmetic killed it.
    private static final double FAST_DECAY = 0.25;
    private static final double NORMAL_DECAY = 0.15;

    // T4-J: the seed decay-equivalent is the BIRTH authority for a role's window lifetime —
    // ParticipationWindow.grant keeps the minimum decay-equivalent (the old reinforce ratchet),
    // so later re-grants with larger constants are min'd away and the seed value effectively
    // governs the role's window horizon for the whole run; hence the tuning-store hook on the
    // planner seed.

    private static final String SOURCE = "cycle-start";

    /** @param tuning null keeps the code defaults */
    static Signals seedIfEmpty(StrategyView cycle, TuningParameterStore tuning) {
        // T4-BZ-3/4: carry-over on either selection carrier suppresses re-seeding — open
        // channel requests or active participation windows. Bootstrap grants only when
        // NOTHING carried.
        if (!cycle.requests().isEmpty() || !cycle.windows().isEmpty()) {
            return cycle.signals();
        }

        boolean hasGoal =
                cycle.currentSubGoalId() != null
                        || cycle.currentGoalId() != null
                        || (cycle.currentGoalDescription() != null && !cycle.currentGoalDescription().isBlank());

        Signals signals = cycle.signals();
        if (!hasGoal) {
            // Start-from-nothing: planning must happen first
            signals = grant(signals, "planner", STRONG, tuned(tuning, "signal-decay.role-planner.seed", FAST_DECAY));
            signals = grant(signals, "evolution", WEAK, NORMAL_DECAY);
            signals = grant(signals, "evaluation", WEAK, NORMAL_DECAY);
            signals = grant(signals, "merge", WEAK, NORMAL_DECAY);
        } else {
            // Goal exists: default forward motion is evolve -> evaluate
            signals = grant(signals, "evolution", STRONG, FAST_DECAY);
            signals = grant(signals, "evaluation", MEDIUM, NORMAL_DECAY);
            signals = grant(signals, "planner", WEAK, tuned(tuning, "signal-decay.role-planner.seed", NORMAL_DECAY));
            signals = grant(signals, "merge", WEAK, NORMAL_DECAY);
        }

        return signals;
    }

    private static double tuned(TuningParameterStore tuning, String name, double codeDefault) {
        return tuning != null ? tuning.get(name, codeDefault) : codeDefault;
    }

    private static Signals grant(Signals signals, String role, double boost, double decayEquivalent) {
        return signals.grant(ParticipationWindow.of(role, boost, decayEquivalent, SOURCE));
    }
}
