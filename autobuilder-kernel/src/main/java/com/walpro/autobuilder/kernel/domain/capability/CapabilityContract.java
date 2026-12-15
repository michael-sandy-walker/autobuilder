package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.contract.ContractReference;

public record CapabilityContract(
        ContractReference input,
        ContractReference output
) {}