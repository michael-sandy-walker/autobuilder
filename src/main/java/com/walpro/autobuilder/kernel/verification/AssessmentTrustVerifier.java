package com.walpro.autobuilder.kernel.verification;

import com.walpro.autobuilder.kernel.domain.goal.*;
import com.walpro.autobuilder.kernel.domain.evidence.EvidenceId;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.util.Set;

public interface AssessmentTrustVerifier {

    boolean isApplicableAndTrusted(
            CriterionAssessment assessment,
            CompletionCriterion criterion,
            Set<EvidenceId> submittedEvidence,
            KernelSnapshot snapshot
    );
}