package com.walpro.autobuilder.kernel.event.integration;

import com.walpro.autobuilder.kernel.domain.integration.VerifiedExecutionReceipt;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record IntegrationReceiptVerified(
        VerifiedExecutionReceipt receipt
) implements DomainEvent {}