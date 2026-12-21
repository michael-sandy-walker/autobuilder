package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.run.goal.GoalEntity;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * T4-CU: a refused closure, recorded -- the counted behaviour event naming the gate (through the goal commands' behaviour log), and the same refusal again
 * reported to the stuck layer (T4-DY slice B). Writes to the behaviour log and the stuck layer; changes no goal.
 */
@Component
public class ClosureRefusals {

    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(ClosureRefusals.class);

    private final GoalTree tree;
    private final GoalCommands commands;

    public ClosureRefusals(GoalTree tree, GoalCommands commands) {
        this.tree = tree;
        this.commands = commands;
    }

    /** T4-DY slice B: repeated closure refusals are reported to the stuck layer; optional in narrow tests. */
    @lombok.Setter
    @Autowired(required = false)
    private com.walpro.autobuilder.build.StuckReporter stuckLayer;

    /**
     * T4-CU: one home for "a closure gate refused, and this is what it refused on".
     *
     * <p>Eleven gates block root or subgoal closure and every one of them reported it with a
     * {@code log.warn} alone — no event, no graph record. So the question "which gate refused this
     * closure, and on what" could only be answered by a regex over an archived log, which is why
     * the refusal rate went 25 runs without being measured at all. The counted event is the
     * actuator's prerequisite: it names the gate, so a run says which gate is doing the blocking
     * rather than leaving a reader to grep for eleven different sentences.
     *
     * <p>{@code criteria} is empty for a gate that does not judge criteria, and for a criteria
     * refutation nothing could attribute — see {@link ClaimRefutation}.
     */
    public void recordClosureRefusal(String gate, String goalId, String reason, List<String> criteria) {
        // T4-DY slice B: the same refusal again is a stuck observation -- keyed by what was refused
        // and why, in words the evolution prompt can carry (no goal id, no gate name).
        if (stuckLayer != null && reason != null) {
            GoalEntity refused = tree.goals.get(goalId);
            String what = refused != null && refused.getDescription() != null
                    ? refused.getDescription().strip().replaceAll("\\s+", " ") : "the goal";
            if (what.length() > 160) what = what.substring(0, 160) + "...";
            String why = reason.strip().replaceAll("\\s+", " ");
            if (why.length() > 400) why = why.substring(0, 400) + "...";
            stuckLayer.report(com.walpro.autobuilder.run.StuckObservation.Source.CLOSURE_REFUSAL,
                    "closing '" + what + "' was refused: " + why, criteria == null ? List.of() : criteria);
        }
        if (commands.behaviourLogger == null) return;
        commands.behaviourLogger.closureRefused(
                tree.cycleContext != null ? tree.cycleContext.cycleName() : null,
                gate, goalId, reason, criteria == null ? List.of() : criteria);
    }

    public void refuseClosureUnrepairable(String gate, String detail) {
        log.warn("T4-DK: root closure REFUSED by {} — {}; the repair work item deduplicates against "
                + "an already GIVEN_UP item, so the requirement is unmet and unfixable this cycle. "
                + "Not completing; the exhaustion ladder owns the terminal.", gate, detail);
    }
}
