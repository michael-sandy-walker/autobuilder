package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.artifact.ArtifactId;
import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.PermissionRequirement;
import com.walpro.autobuilder.kernel.domain.authority.ResourceReference;
import com.walpro.autobuilder.kernel.domain.authority.ResourceScope;

/** The one permission a candidate provider asks for: to propose changes to project artifacts in its granted scope. */
public final class CandidateWrite {
    public static final Permission PROPOSE = new Permission("kernel", "propose-capability-mutation");
    public static final PermissionRequirement ARTIFACT_WRITE = new PermissionRequirement(PROPOSE, "project-artifact");

    /** The grant resource for every artifact of the project at once: a {@link WriteScope.WholeProject} attempt. */
    public static final ResourceReference WHOLE_PROJECT = new ResourceReference(ARTIFACT_WRITE.resourceType(), "whole-project");

    private CandidateWrite() {}

    public static ResourceReference artifact(ArtifactId id) {
        return new ResourceReference(ARTIFACT_WRITE.resourceType(), id.value().toString());
    }

    /** Whether a grant over {@code scope} lets its holder propose a change to {@code id}. */
    public static boolean permits(ResourceScope scope, ArtifactId id) {
        return scope.contains(artifact(id)) || scope.contains(WHOLE_PROJECT);
    }
}
