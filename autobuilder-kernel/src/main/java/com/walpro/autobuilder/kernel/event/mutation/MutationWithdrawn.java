package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.mutation.MutationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record MutationWithdrawn(
        MutationId mutationId,
        String reason
) implements DomainEvent {}