package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;

final class ProjectKernelFixture {
    private ProjectKernelFixture() {}

    static ProjectKernel legacyKernel(FileService files) {
        return legacyKernel(files, new FileRoleClassifier(new BuildToolProbeProperties()),
                KernelIdentity.identityOf(files));
    }

    static ProjectKernel legacyKernel(FileService files, FileRoleClassifier roles, RunIdentityService identity) {
        return new ProjectKernel(files, roles, identity, new ProjectKernelStorage(files.getRootDir()));
    }
}
