package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.mutation.*;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record MutationAccepted(
        MutationId mutationId,
        MutationAcceptance acceptance
) implements DomainEvent {}