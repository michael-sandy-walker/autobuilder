package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.IntegrationVerification;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record IntegrationVerified(
        IntegrationVerification verification
) implements DomainEvent {}