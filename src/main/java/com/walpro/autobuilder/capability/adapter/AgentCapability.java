package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.capability.api.Capability;
import com.walpro.autobuilder.capability.api.ExecutionContext;
import com.walpro.autobuilder.core.engine.ExecutionAgent;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityContract;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityDescriptor;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityId;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityType;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion;
import com.walpro.autobuilder.kernel.domain.contract.ContractId;
import com.walpro.autobuilder.kernel.domain.contract.ContractReference;
import com.walpro.autobuilder.kernel.domain.contract.ContractVersion;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Adapts the pre-existing agent invocation to the initial in-process cycle contract. */
public record AgentCapability(ExecutionAgent agent) implements Capability<CycleContextData, CycleContextData> {
    public static final CapabilityContract CYCLE = new CapabilityContract(contract("input"), contract("result"));

    @Override
    public CapabilityDescriptor descriptor() {
        return new CapabilityDescriptor(new CapabilityReference(new CapabilityId("autobuilder", "legacy-" + agent.role()),
                new CapabilityVersion("1")), agent.name(), Set.of(role(agent.role())), Set.of(), Set.of(CYCLE), Set.of());
    }

    @Override
    public CapabilityResult<CycleContextData> execute(CycleContextData input, ExecutionContext context) {
        return new CapabilityResult.Success<>(agent.execute(input), List.of(), Map.of());
    }

    public static CapabilityType role(String role) {
        return new CapabilityType("autobuilder", role, 1);
    }

    private static ContractReference contract(String direction) {
        return new ContractReference(new ContractId(UUID.nameUUIDFromBytes(
                ("autobuilder-cycle:" + direction).getBytes(StandardCharsets.UTF_8))), new ContractVersion("1"));
    }
}
