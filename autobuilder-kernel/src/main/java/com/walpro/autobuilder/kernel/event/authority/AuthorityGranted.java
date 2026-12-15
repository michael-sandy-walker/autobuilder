package com.walpro.autobuilder.kernel.event.authority;

import com.walpro.autobuilder.kernel.domain.authority.AuthorityGrant;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record AuthorityGranted(
        AuthorityGrant grant
) implements DomainEvent {}