package com.walpro.autobuilder.controller;

/**
 * A known violation for {@code ArchitectureRulesTest}: controller code naming a kernel handler by its fully qualified
 * name, with no import -- invisible to an import-based check, visible in the bytecode.
 */
public final class KernelInternalReachedByFullName {

    private KernelInternalReachedByFullName() {
    }

    static Class<?> reach() {
        return com.walpro.autobuilder.kernel.handler.CommandHandler.class;
    }
}
