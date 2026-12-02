package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.DomainReference;

public record ContractReference(
        ContractId id,
        ContractVersion version
) implements DomainReference<ContractId, ContractVersion> {}