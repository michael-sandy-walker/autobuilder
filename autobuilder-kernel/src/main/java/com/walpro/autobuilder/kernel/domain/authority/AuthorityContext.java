package com.walpro.autobuilder.kernel.domain.authority;

import java.time.Instant;

public record AuthorityContext(
        ActorId actor,
        Instant decisionTime,
        String authenticationReference
) {}