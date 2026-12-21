package com.walpro.autobuilder.core.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * T4-MC step 1: the run's configuration, bound once at startup and read-only. The run's classes read their settings
 * here instead of each holding its own {@code @Value} fields beside the run state ({@code ArchitectureRulesTest} holds
 * that for the {@code core.service} package). The default of each setting is the one in its annotation.
 *
 * @param schedulerEnabled          whether the scheduled tick runs a cycle; a requested cycle runs either way (tests:
 *                                  off)
 * @param bootstrapEnabled          whether the bootstrap cycle runs at startup (tests: off)
 * @param preserveIntervalCycles    T3-BY: preserve the best verified snapshot every this many merged cycles; 0 keeps
 *                                  only the preserve at a pause
 * @param maxSubgoalExhaustions     T1-AK: how many subgoals in a row may be exhausted without a merge before the run
 *                                  ends GOAL_EXHAUSTED
 * @param minExhaustedChildren      the fewest GIVEN_UP children before a parent counts as exhausted (the floor under
 *                                  the majority rule)
 * @param zeroWorkLimit             T1-EB: cycles in a row without work while the build is broken before the deadlock
 *                                  halt
 * @param plannerEmptyOutputLimit   T1-EI: cycles in a row whose planner proposals were all blocked as duplicates before
 *                                  the halt
 * @param commandWaitSeconds        T4-ML: how long an operator command made during a cycle waits for it to end before
 *                                  it is refused; under the home screen's two-minute relay, so the refusal reaches the
 *                                  person
 */
@Component
public record RunSettings(
        @Value("${autobuilder.scheduler.enabled:true}") boolean schedulerEnabled,
        @Value("${autobuilder.bootstrap.enabled:true}") boolean bootstrapEnabled,
        @Value("${autobuilder.preserve.interval-cycles:10}") int preserveIntervalCycles,
        @Value("${autobuilder.goal.max-consecutive-subgoal-exhaustions:5}") int maxSubgoalExhaustions,
        @Value("${autobuilder.goal.min-exhausted-children-floor:5}") int minExhaustedChildren,
        @Value("${autobuilder.deadlock.zero-work-limit:5}") int zeroWorkLimit,
        @Value("${autobuilder.deadlock.planner-empty-output-limit:5}") int plannerEmptyOutputLimit,
        @Value("${autobuilder.run.command-wait-seconds:90}") long commandWaitSeconds) {
}
