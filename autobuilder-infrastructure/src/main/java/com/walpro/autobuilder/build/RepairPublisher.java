package com.walpro.autobuilder.build;

import com.walpro.autobuilder.run.build.VerifiedTree;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Publishes a repair the build verified in a staged tree. T4-MN: the staged repairs own this interface and the kernel's
 * publisher implements it, so the repairs do not depend on the adapter that writes through the fence.
 */
public interface RepairPublisher {

    void publishRepair(Path output, VerifiedTree tree) throws IOException;
}
