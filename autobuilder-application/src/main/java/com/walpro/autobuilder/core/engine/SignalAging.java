package com.walpro.autobuilder.core.engine;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.build.SymbolGroundingService;
import com.walpro.autobuilder.core.lifecycle.SignalLifetimeTracker;
import com.walpro.autobuilder.platform.CheckpointableState;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.Signals;
import com.walpro.autobuilder.run.StrategyView;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

/**
 * What the adaptive strategy's signals go through at the end of a cycle: open requests and participation windows age by
 * one, and a run that keeps promoting the same subgoal without working on it is sent to the planner.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@StateHolder(value = StateBucket.CAPTURE,
        note = "the livelock detector's per-subgoal streak decides when a replan is forced")
public class SignalAging implements CheckpointableState {

    /** T1-ET: this many cycles in a row without work on one subgoal is a livelock. */
    private static final int LIVELOCK_THRESHOLD = 3;

    private final SignalLifetimeTracker lifetimes;
    private final SymbolGroundingService symbols;
    private final BehaviourLogger behaviourLogger;

    /** The subgoal the last cycles promoted without working on it, and how many there were. */
    private String idleSubGoalId;
    private int idleCycles;

    /** The streak as a checkpoint keeps it. */
    public record Snapshot(String livelockTrackingSubGoalId, int livelockConsecutiveCount) {}

    @Override
    public String stateKey() {
        return "livelockDetector";
    }

    @Override
    public Object captureState() {
        return new Snapshot(idleSubGoalId, idleCycles);
    }

    @Override
    public void restoreState(JsonNode state, ObjectMapper mapper) {
        idleSubGoalId = null;
        idleCycles = 0;
        if (state == null || state.isNull()) return;
        Snapshot snapshot = mapper.convertValue(state, Snapshot.class);
        idleSubGoalId = snapshot.livelockTrackingSubGoalId();
        idleCycles = snapshot.livelockConsecutiveCount();
    }

    /**
     * Ages the open requests and the participation windows by one cycle; what passes its horizon, or is resolved
     * already, ends. The lifetime tracker sees both before and after, so it can tell an ending by age from one an agent
     * caused, and each ending goes to the behaviour log.
     */
    Signals age(StrategyView context) {
        var requests = context.requests().tick(resolvedEarly());
        var windows = context.windows().tick();
        var aged = new Signals(requests.channel(), windows.windows());
        var ended = new ArrayList<>(lifetimes.observeRequests(context.requests().open(), aged.requests().open()));
        ended.addAll(lifetimes.observeWindows(context.windows().active(), aged.windows().active()));
        for (var end : ended) {
            behaviourLogger.signalLifetimeObserved(context.cycleName(), end.signalType().name(), end.emitCycle(),
                    end.endCycle(), end.endReason(), end.emittedBySource());
        }
        return aged;
    }

    /**
     * T4-BZ-3: a request about a missing symbol is resolved once the symbol is declared under {@code output/}. The
     * declarations are scanned at most once per cycle, and only when such a request is open.
     */
    private Predicate<ChannelRequest> resolvedEarly() {
        var declared = new AtomicReference<Set<String>>();
        return request -> {
            if (!BasicSignals.MISSING_SYMBOL.equals(request.kind())) return false;
            String source = request.source() != null ? request.source() : "";
            int colon = source.lastIndexOf(':');
            if (colon < 0) return false;
            String symbol = source.substring(colon + 1).trim();
            if (symbol.isEmpty()) return false;
            if (declared.get() == null) declared.set(symbols.definedSymbolsInOutput());
            return declared.get().contains(symbol);
        };
    }

    /**
     * T1-ET: counts the cycles in a row that promoted the same subgoal with no change produced and none merged. At the
     * threshold it asks for a replan, so the next cycle's planner runs first, and starts counting again.
     */
    Signals replanWhenIdle(StrategyView context) {
        String subGoalId = context.currentSubGoalId();
        var evolved = context.evolutionOutcome();
        boolean noChange = evolved == null || evolved.addedOrChangedFiles() == null || evolved.addedOrChangedFiles().isEmpty();
        if (subGoalId == null || !noChange || !context.subgoalPromoted() || context.merged()) {
            count(null, 0);
            return context.signals();
        }
        count(subGoalId, subGoalId.equals(idleSubGoalId) ? idleCycles + 1 : 1);
        if (idleCycles < LIVELOCK_THRESHOLD) return context.signals();

        log.warn("T1-ET: livelock-signature (subGoalId={},n={})", subGoalId, idleCycles);
        behaviourLogger.guardViolated(context.cycleName(), "T1-ET",
                "livelock-signature: mut=null && promoted=true && merged=false on subGoalId="
                        + subGoalId + " for " + idleCycles + " consecutive cycles");
        count(null, 0);
        return context.signals().issue(ChannelRequest.of(BasicSignals.REPLAN_REQUESTED, 1.0, "T1-ET-livelock-signature",
                ChannelRequest.horizonFromDecay(1.0, 0.5)));
    }

    private void count(String subGoalId, int cycles) {
        idleSubGoalId = subGoalId;
        idleCycles = cycles;
    }
}
