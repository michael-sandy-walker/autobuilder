package com.walpro.autobuilder.core.lifecycle;

/**
 * A cycle ended ({@link CycleExecutor}); the live goal view redraws from it. T4-MN: published as an event so the cycle
 * does not reach up into the interface layer that shows it (the executor called the view's publisher directly).
 *
 * @param context the context the cycle ended with
 */
public record CycleEndedEvent(CycleContextData context) {
}
