package com.walpro.autobuilder.kernel.command;

/**
 * Describes a requested change to authoritative state. The runtime supplies the
 * authenticated actor separately and dispatches the request to a command handler.
 */
public interface KernelCommand {

    CommandMetadata metadata();
}