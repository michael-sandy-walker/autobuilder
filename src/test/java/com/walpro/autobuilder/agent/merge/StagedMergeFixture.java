package com.walpro.autobuilder.agent.merge;

import com.walpro.autobuilder.capability.adapter.JournalCandidateFixture;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.core.build.BuildErrorClassifierAgent;
import com.walpro.autobuilder.core.build.BuildExecutor;
import com.walpro.autobuilder.core.build.CompileProbeService;
import com.walpro.autobuilder.core.build.PackageFragmentationCheck;
import com.walpro.autobuilder.core.build.TestBuildToolRegistry;
import com.walpro.autobuilder.core.build.inject.CompileFixInjector;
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
 * A merge agent as production runs it: the candidates selected from the project journal, every merge staged in a copy
 * of the tree, built there, recorded by the merge observer and only then published. Real files, the real journal, probe
 * workspace and observer; the synthesis, the build, the goals and the graph are the test's.
 */
final class StagedMergeFixture {

    private StagedMergeFixture() {}

    static MergeAgent agent(FileService files, MutationSnapshotService snapshots, MergeProcessor processor,
                            BuildExecutor build, GoalPlannerService goals, MergeActionRegistrar registrar,
                            JournalCandidateFixture journal) {
        var classifier = TestBuildToolRegistry.classifier();
        var errors = mock(BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call ->
                com.walpro.autobuilder.core.build.BuildErrorClassifier.classify(call.getArgument(0)));
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, build, mock(CompileFixInjector.class), fragmentation);
        var agent = new MergeAgent(files, journal.selecting(new FileVariantCollector(files)), processor,
                new CycleMergeTracker(files, snapshots), registrar, goals, build,
                new BlockerSubgoalInjector(goals, errors, files, classifier), rollback, probe, errors,
                fragmentation, classifier);
        ReflectionTestUtils.setField(agent, "kernelMergeObserver", journal.mergeObserver());
        return agent;
    }
}
