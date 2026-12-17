package com.walpro.autobuilder.testsupport;

import com.walpro.autobuilder.goal.GoalCommands;
import com.walpro.autobuilder.goal.GoalLifecycleCommands;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.GoalTree;
import com.walpro.autobuilder.goal.GoalTreeSync;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import org.mockito.Mockito;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;

/**
 * T4-MD step 8: the tree sync over a test's planner -- the same tree, commands, journal and graph -- so loading,
 * recovering or rewinding through it changes the planner's goals as it does in a run. One per planner; a mocked planner
 * gets a mocked one, the same for every call, so a test can verify what the code under test asked of it.
 */
public final class TreeSync {

    private static final Map<GoalPlannerService, GoalTreeSync> BY_PLANNER =
            Collections.synchronizedMap(new WeakHashMap<>());

    private TreeSync() {
    }

    public static GoalTreeSync of(GoalPlannerService planner) {
        return BY_PLANNER.computeIfAbsent(planner, p -> {
            var details = Mockito.mockingDetails(p);
            if (details.isMock() && !details.isSpy()) return Mockito.mock(GoalTreeSync.class);
            return new GoalTreeSync(
                    (GoalLifecycleCommands) ReflectionTestUtils.getField(p, "journalGoals"),
                    (GoalTree) ReflectionTestUtils.getField(p, "tree"),
                    (GoalCommands) ReflectionTestUtils.getField(p, "commands"),
                    (GoalGraphService) ReflectionTestUtils.getField(p, "goalGraphService"),
                    (GoalPlannerConfigProperties) ReflectionTestUtils.getField(p, "goalPlannerConfig"));
        });
    }
}
