package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record IntegrationStarted(
        Integration integration
) implements DomainEvent {}