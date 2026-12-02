package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.ContractReference;

public record CapabilityContract(
        ContractReference input,
        ContractReference output
) {}