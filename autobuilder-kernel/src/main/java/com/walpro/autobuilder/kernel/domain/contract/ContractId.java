package com.walpro.autobuilder.kernel.domain.contract;

import com.walpro.autobuilder.kernel.domain.DomainId;

import java.util.Objects;
import java.util.UUID;

public record ContractId(UUID value) implements DomainId<UUID> {

    public ContractId {
        Objects.requireNonNull(value);
    }

    public static ContractId of(String value) {
        return new ContractId(UUID.fromString(value));
    }

    public static ContractId random() {
        return new ContractId(UUID.randomUUID());
    }
}