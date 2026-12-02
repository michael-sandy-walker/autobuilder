package com.walpro.autobuilder.kernel.event.mutation;

import com.walpro.autobuilder.kernel.domain.mutation.MutationProposal;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record MutationProposed(
        MutationProposal proposal
) implements DomainEvent {}