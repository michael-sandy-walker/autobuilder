package com.walpro.autobuilder.roles.merge;

import com.walpro.autobuilder.adapter.JournalCandidateFixture;
import com.walpro.autobuilder.core.blocker.BlockerSubgoalInjector;
import com.walpro.autobuilder.build.BuildErrorClassifierAgent;
import com.walpro.autobuilder.build.BuildExecutor;
import com.walpro.autobuilder.build.CompileProbeService;
import com.walpro.autobuilder.build.PackageFragmentationCheck;
import com.walpro.autobuilder.build.TestBuildToolRegistry;
import com.walpro.autobuilder.build.inject.CompileFixInjector;
import com.walpro.autobuilder.build.MergeRollbackService;
import com.walpro.autobuilder.build.MutationSnapshotService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.core.service.merge.CycleMergeTracker;
import com.walpro.autobuilder.core.service.merge.FileVariantCollector;
import com.walpro.autobuilder.core.service.merge.MergeProcessor;
import com.walpro.autobuilder.goal.GoalFixture;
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

    static IntegrationCoordinator agent(FileService files, MutationSnapshotService snapshots, MergeProcessor processor,
                            BuildExecutor build, GoalFixture goals, MergeActionRegistrar registrar,
                            JournalCandidateFixture journal) {
        var classifier = TestBuildToolRegistry.classifier();
        var errors = mock(BuildErrorClassifierAgent.class);
        when(errors.classify(anyString())).thenAnswer(call ->
                com.walpro.autobuilder.build.BuildErrorClassifier.classify(call.getArgument(0)));
        var rollback = new MergeRollbackService();
        var fragmentation = new PackageFragmentationCheck(files);
        var probe = new CompileProbeService(files, rollback, com.walpro.autobuilder.build.TreeCompiler.unrecorded(build), mock(CompileFixInjector.class), fragmentation);
        var agent = new IntegrationCoordinator(files, journal.collector(files), processor,
                new CycleMergeTracker(), registrar, com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Purpose.of(goals), com.walpro.autobuilder.build.TreeCompiler.unrecorded(build),
                new BlockerSubgoalInjector(com.walpro.autobuilder.testsupport.Tree.of(goals), com.walpro.autobuilder.testsupport.Commands.of(goals), com.walpro.autobuilder.testsupport.Progression.of(goals), errors, files, classifier), rollback, probe, errors,
                fragmentation, classifier);
        journal.wire(agent);
        return agent;
    }
}
