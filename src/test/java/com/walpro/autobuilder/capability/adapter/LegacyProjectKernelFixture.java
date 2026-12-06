package com.walpro.autobuilder.capability.adapter;

import com.walpro.autobuilder.core.build.BuildToolProbeProperties;
import com.walpro.autobuilder.core.build.FileRoleClassifier;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;

final class LegacyProjectKernelFixture {
    private LegacyProjectKernelFixture() {}

    static LegacyProjectKernel legacyKernel(FileService files) {
        return legacyKernel(files, new FileRoleClassifier(new BuildToolProbeProperties()),
                LegacyKernelIdentity.identityOf(files));
    }

    static LegacyProjectKernel legacyKernel(FileService files, FileRoleClassifier roles, RunIdentityService identity) {
        return new LegacyProjectKernel(files, roles, identity, new ProjectKernelStorage(files.getRootDir()));
    }
}
