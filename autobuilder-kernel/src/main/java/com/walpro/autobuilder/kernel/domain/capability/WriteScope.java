package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;

import java.util.Set;

/** The project artifacts one capability attempt may propose changes to. */
public sealed interface WriteScope {

    /** Exactly these artifacts; a provider installed with configured paths gets these. */
    record Artifacts(Set<ArtifactId> ids) implements WriteScope {
        public Artifacts {
            ids = Set.copyOf(ids);
        }
    }

    /** Any artifact of the project, existing or new; Autobuilder's own evolution gets this. */
    record WholeProject() implements WriteScope {}

    /** No artifact: a capability that only answers, as a planner or an evaluator does. */
    record Nothing() implements WriteScope {}
}
