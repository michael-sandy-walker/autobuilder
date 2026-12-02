package com.walpro.autobuilder.kernel.domain.authority;

import java.time.Instant;

public record AuthorityGrant(
        GrantId id,
        ActorId actor,
        ActorId grantedBy,
        Permission permission,
        ResourceScope scope,
        Instant validFrom,
        Instant expiresAt
) {

    public boolean isValidAt(Instant time) {
        return !time.isBefore(validFrom)
                && time.isBefore(expiresAt);
    }
}