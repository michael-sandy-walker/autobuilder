package com.walpro.autobuilder.graph.evolution;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.agent.evolution.model.EvolutionOutcome;
import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.graph.agent.AgentGraphService;
import com.walpro.autobuilder.graph.core.ActionEntity;
import com.walpro.autobuilder.protocol.evolution.EvolutionResponseParser;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** T1-HI: an evolution that answered #NoDiff is recorded as what it was, not as an applied mutation. */
class EvolutionActionRegistrarTest {

    private final AgentGraphService graph = mock(AgentGraphService.class);
    private final EvolutionActionRegistrar registrar = new EvolutionActionRegistrar(graph, new ObjectMapper());

    private String recordedStatus(EvolutionOutcome outcome) {
        CycleContextData ctx = mock(CycleContextData.class);
        when(ctx.currentGoalId()).thenReturn("goal-root");
        when(ctx.currentSubGoalId()).thenReturn("goal-sub");
        when(ctx.cycleName()).thenReturn("cycle-1");
        when(ctx.lastAttemptId()).thenReturn("cycle-1");
        registrar.registerEvolution("StaticEvolutionAgent", ctx, outcome);
        ArgumentCaptor<ActionEntity> action = ArgumentCaptor.forClass(ActionEntity.class);
        verify(graph).registerAction(action.capture());
        assertThat(action.getValue().type()).isEqualTo("evolution");
        return action.getValue().status();
    }

    @Test
    void aNoDiffAnswer_asTheParserReturnsIt_isRecordedNoDiff_notApplied() {
        EvolutionOutcome noDiff = new EvolutionResponseParser()
                .parse("#NoDiff\nThe controller already returns 409 on a duplicate email.");
        assertThat(recordedStatus(noDiff)).isEqualTo(EvolutionActionRegistrar.NO_DIFF);
    }

    @Test
    void aNoDiffAnswerToADivergenceRequest_isStillNoDiff() {
        EvolutionOutcome noDiff = new EvolutionResponseParser().parse("#NoDiff\nnothing to change").withRecombined(true);
        assertThat(recordedStatus(noDiff)).isEqualTo(EvolutionActionRegistrar.NO_DIFF);
    }

    @Test
    void answersThatProposeFiles_keepTheirStatus() {
        EvolutionOutcome fresh = new EvolutionOutcome(
                List.of(new FileMutation("src/main/java/A.java", "class A {}")), List.of(), "adds A", "raw");
        assertThat(EvolutionActionRegistrar.statusOf(fresh)).isEqualTo(EvolutionActionRegistrar.MUTATION_APPLIED);
        assertThat(EvolutionActionRegistrar.statusOf(fresh.withRecombined(true)))
                .isEqualTo(EvolutionActionRegistrar.RECOMBINATION);
    }
}
