package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.IntegrationId;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record IntegrationAborted(
        IntegrationId integrationId,
        String reason
) implements DomainEvent {}