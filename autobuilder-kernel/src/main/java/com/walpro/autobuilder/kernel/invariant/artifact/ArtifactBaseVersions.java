package com.walpro.autobuilder.kernel.invariant.artifact;

import com.walpro.autobuilder.kernel.decision.RejectionCode;
import com.walpro.autobuilder.kernel.decision.Violation;
import com.walpro.autobuilder.kernel.domain.artifact.ArtifactReference;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactChange;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactCreation;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactDeletion;
import com.walpro.autobuilder.kernel.domain.artifact.change.ArtifactModification;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Shared checks for candidate acceptance and integration reservation. */
public final class ArtifactBaseVersions {
    private ArtifactBaseVersions() {}

    public static List<Violation> validate(List<ArtifactChange> changes, KernelSnapshot snapshot) {
        List<Violation> violations = new ArrayList<>();
        for (ArtifactChange change : changes) {
            switch (change) {
                case ArtifactCreation creation -> {
                    if (snapshot.artifacts().containsKey(creation.artifactId())) {
                        violations.add(new Violation(
                                RejectionCode.ARTIFACT_ALREADY_EXISTS,
                                "Artifact identity is already registered",
                                Map.of("artifact", creation.artifactId().value().toString())
                        ));
                    }
                }
                case ArtifactModification modification ->
                        checkBase(modification.base(), snapshot, violations);
                case ArtifactDeletion deletion ->
                        checkBase(deletion.base(), snapshot, violations);
            }
        }
        return List.copyOf(violations);
    }

    private static void checkBase(
            ArtifactReference base,
            KernelSnapshot snapshot,
            List<Violation> violations
    ) {
        if (!snapshot.isCurrentVersion(base.id(), base.version())) {
            violations.add(new Violation(
                    RejectionCode.STALE_ARTIFACT_VERSION,
                    "Artifact base version is no longer current",
                    Map.of("artifact", base.id().value().toString(),
                           "expectedVersion", base.version().value())
            ));
        }
    }
}
