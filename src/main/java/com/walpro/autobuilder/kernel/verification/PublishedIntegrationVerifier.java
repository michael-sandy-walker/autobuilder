package com.walpro.autobuilder.kernel.verification;

import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.integration.Integration;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationVerification;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.List;

/** Assesses trust and coverage of the post-publication evidence, including deletions. */
public interface PublishedIntegrationVerifier {
    List<Violation> verify(IntegrationVerification verification, Integration integration, KernelSnapshot snapshot);
}
