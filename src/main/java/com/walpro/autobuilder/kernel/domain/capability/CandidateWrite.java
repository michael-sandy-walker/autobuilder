package com.walpro.autobuilder.kernel.domain.capability;

import com.walpro.autobuilder.kernel.domain.authority.Permission;
import com.walpro.autobuilder.kernel.domain.authority.PermissionRequirement;

/** The one permission a candidate provider asks for: to propose changes to project artifacts in its granted scope. */
public final class CandidateWrite {
    public static final Permission PROPOSE = new Permission("kernel", "propose-capability-mutation");
    public static final PermissionRequirement ARTIFACT_WRITE = new PermissionRequirement(PROPOSE, "project-artifact");

    private CandidateWrite() {}
}
