package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.IntegrationFailure;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record IntegrationFailed(
        IntegrationFailure failure
) implements DomainEvent {}