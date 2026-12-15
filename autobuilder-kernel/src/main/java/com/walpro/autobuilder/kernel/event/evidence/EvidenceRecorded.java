package com.walpro.autobuilder.kernel.event.evidence;

import com.walpro.autobuilder.kernel.domain.evidence.Evidence;
import com.walpro.autobuilder.kernel.event.DomainEvent;

public record EvidenceRecorded(
        Evidence evidence
) implements DomainEvent {}