package com.walpro.autobuilder.kernel.domain.execution;

public enum ExecutionStatus {

    REQUESTED,
    RUNNING,
    SUCCEEDED,
    FAILED,
    CANCELLED,
    TIMED_OUT
}