package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.capability.adapter.LegacyCandidateObserver;
import com.walpro.autobuilder.capability.adapter.LegacyMergeObserver;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildErrorClassifierAgent;
import com.walpro.autobuilder.core.build.BuildExecutor;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.TestBuildToolRegistry;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
import com.walpro.autobuilder.core.build.inject.TestDependencyEnsurer;
import com.walpro.autobuilder.core.merge.MergeRollbackService;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.graph.merge.MergeActionRegistrar;
import org.springframework.test.util.ReflectionTestUtils;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * A merge agent as production runs it: every merge staged in a copy of the tree, built there, recorded by the merge
 * observer and only then published. Real files, the real probe workspace and the real observer; the synthesis, the
 * build, the goals and the graph are the test's.
 */
final class StagedMergeFixture {

    private StagedMergeFixture() {}

    static MergeAgent agent(FileService files, MutationSnapshotService snapshots, MergeProcessor processor,
                            BuildExecutor build, GoalPlannerService goals, MergeActionRegistrar registrar) {
        var classifier = TestBuildToolRegistry.classifier();
        var errors = mock(BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call ->
                com.walpro.autobuilder.core.build.BuildErrorClassifier.classify(call.getArgument(0)));
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation,
                new TestDependencyEnsurer(files));
        var agent = new MergeAgent(files, new FileVariantCollector(files, snapshots, classifier), processor,
                new CycleMergeTracker(files, snapshots), registrar, goals, build,
                new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, snapshots, probe, errors,
                fragmentation, classifier);
        ReflectionTestUtils.setField(agent, "kernelMergeObserver",
                new LegacyMergeObserver(files, new LegacyCandidateObserver(files)));
        return agent;
    }
}
