package com.walpro.autobuilder.agent.evolution;

import com.walpro.autobuilder.run.evolution.EvolutionOutcome;
import com.walpro.autobuilder.capability.api.CandidateCapability;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.graph.evolution.EvolutionActionRegistrar;
import com.walpro.autobuilder.graph.evolution.EvolutionGraphFacade;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

import com.walpro.autobuilder.roles.evolution.EvolutionBriefing;
/**
 * The evolution model for tests of {@link CandidateCoordinator}: the outcome it answers for a normal and for a divergent
 * request, and how often each was asked. The brief is a mock, so no prompt is rendered.
 */
public final class EvolutionScript {
    public final EvolutionBriefing briefing = mock(EvolutionBriefing.class);
    public final BuiltInEvolution builtIn = mock(BuiltInEvolution.class);
    public final EvolutionActionRegistrar registrar = mock(EvolutionActionRegistrar.class);
    public final EvolutionGraphFacade graph = mock(EvolutionGraphFacade.class);
    /** Whether each request so far was divergent, in order. */
    public final List<Boolean> asked = new ArrayList<>();
    private EvolutionOutcome normal;
    private EvolutionOutcome divergent;

    public EvolutionScript() {
        lenient().when(briefing.brief(any(), anyBoolean())).thenAnswer(inv -> {
            CycleContextData c = inv.getArgument(0);
            return new CandidateCapability.Request("", List.of(), Map.of(), Set.of(), inv.getArgument(1), List.of(),
                    c.cycleName(), c.outputPath(), false);
        });
        lenient().when(builtIn.execute(any(), any())).thenAnswer(inv -> {
            CandidateCapability.Request request = inv.getArgument(0);
            asked.add(request.divergent());
            return new CapabilityResult.Success<>(answer(request.divergent() ? divergent : normal), List.of(), Map.of());
        });
    }

    /** The outcome a normal request is answered with. */
    public EvolutionScript answers(EvolutionOutcome outcome) {
        normal = outcome;
        return this;
    }

    /** The outcome a divergent request is answered with. */
    public EvolutionScript answersDivergent(EvolutionOutcome outcome) {
        divergent = outcome;
        return this;
    }

    public long times(boolean divergentRequest) {
        return asked.stream().filter(d -> d == divergentRequest).count();
    }

    private static CandidateCapability.Answer answer(EvolutionOutcome outcome) {
        if (outcome == null) return new CandidateCapability.Changes(List.of(), List.of(), null, null);
        if (outcome.noOp()) return new CandidateCapability.NothingToChange(outcome.summary(), outcome.rawResponse());
        if (outcome.discarded()) return new CandidateCapability.Unusable(
                outcome.summary().substring(EvolutionOutcome.INVALID_PREFIX.length()), outcome.rawResponse());
        return new CandidateCapability.Changes(outcome.addedOrChangedFiles().stream()
                .map(f -> new CandidateCapability.Write(f.path(), f.content())).toList(),
                outcome.deletedFiles(), outcome.summary(), outcome.rawResponse());
    }
}
