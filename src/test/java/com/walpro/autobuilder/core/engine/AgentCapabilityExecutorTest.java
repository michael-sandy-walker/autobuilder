package com.walpro.autobuilder.core.engine;

import com.walpro.autobuilder.capability.adapter.AgentCapability;
import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.walpro.autobuilder.run.ExecutionAgent;
class AgentCapabilityExecutorTest {
    @Test
    void acceptsAnInterchangeableImplementationOfTheSelectedRole() {
        var input = CycleContextData.builder().cycleName("cycle").currentSubGoalId("goal").build();
        var agent = mock(ExecutionAgent.class);
        when(agent.role()).thenReturn("planner");
        when(agent.execute(input)).thenReturn(input);
        var original = new AgentCapability(agent);
        var substitute = new Capability<CycleContextData, CycleContextData>() {
            public CapabilityDescriptor descriptor() { return original.descriptor(); }

            public CapabilityResult<CycleContextData> execute(CycleContextData request, ExecutionContext invocation) {
                assertThat(invocation.goalId()).isNotNull();
                assertThat(invocation.invocationId()).isNotNull();
                return new CapabilityResult.Success<>(request.withCurrentSubGoalDescription("alternate"), List.of(), Map.of());
            }
        };
        var executor = new AgentCapabilityExecutor();
        assertThat(executor.execute(agent, input)).isSameAs(input);
        assertThat(executor.execute("planner", substitute, input).currentSubGoalDescription()).isEqualTo("alternate");
        assertThatThrownBy(() -> executor.execute("merge", substitute, input)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void refusesAnUnsupportedCycleContractBeforeInvokingTheProvider() {
        var agent = mock(ExecutionAgent.class);
        when(agent.role()).thenReturn("planner");
        var original = new AgentCapability(agent).descriptor();
        var future = new ContractVersion("2");
        var contracts = Set.of(new CapabilityContract(
                new ContractReference(AgentCapability.CYCLE.input().id(), future),
                new ContractReference(AgentCapability.CYCLE.output().id(), future)));
        var substitute = new Capability<CycleContextData, CycleContextData>() {
            public CapabilityDescriptor descriptor() {
                return new CapabilityDescriptor(original.reference(), original.description(), original.provides(),
                        original.requires(), contracts, original.permissions());
            }

            public CapabilityResult<CycleContextData> execute(CycleContextData request, ExecutionContext invocation) {
                throw new AssertionError("An incompatible provider must not run");
            }
        };
        var input = CycleContextData.builder().cycleName("cycle").build();
        assertThatThrownBy(() -> new AgentCapabilityExecutor().execute("planner", substitute, input))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Incompatible cycle capability for role planner");
    }
}
