package com.walpro.autobuilder.graph.evolution;

import com.walpro.autobuilder.graph.core.GraphActions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.graph.agent.AgentGraphService;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

@Component
@RequiredArgsConstructor
public class EvolutionActionRegistrar {

    /** A fresh mutation: the answer proposed files. */
    public static final String MUTATION_APPLIED = "MUTATION_APPLIED";
    /** A mutation answered to a divergence (recombination) request. */
    public static final String RECOMBINATION = "RECOMBINATION";
    /**
     * T1-HI: the answer was #NoDiff -- the model said nothing needs to change and proposed no files.
     * Recorded as an evolution (the call happened, and its summary is the model's reason), with its
     * own status so a reader counting changes does not count it. It takes precedence over
     * {@link #RECOMBINATION}: a divergence request answered with #NoDiff changed nothing either.
     */
    public static final String NO_DIFF = "NO_DIFF";

    private final AgentGraphService agentGraphService;
    private final ObjectMapper objectMapper;

    public void registerEvolution(String agentId, CycleContextData context, EvolutionOutcome outcome) {
        String actionId = GraphActions.register(agentGraphService, "evolution", statusOf(outcome),
                agentId, context);

        Map<String, Object> payload = GraphActions.basePayload(context);
        payload.put("summary", outcome != null ? outcome.summary() : null);

        String jsonPayload = GraphActions.json(objectMapper, payload, "evolution_payload");

        GraphActions.link(agentGraphService, actionId, "evolution_payload", jsonPayload, null);
    }

    static String statusOf(EvolutionOutcome outcome) {
        if (outcome == null) return MUTATION_APPLIED;
        if (outcome.noOp()) return NO_DIFF;
        return outcome.recombined() ? RECOMBINATION : MUTATION_APPLIED;
    }
}
