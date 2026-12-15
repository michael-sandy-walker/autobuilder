package com.walpro.autobuilder.kernel.event.authority;

import com.walpro.autobuilder.kernel.domain.authority.GrantId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record AuthorityRevoked(
        GrantId grantId,
        String reason
) implements DomainEvent {}