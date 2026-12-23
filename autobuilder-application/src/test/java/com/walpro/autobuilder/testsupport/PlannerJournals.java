package com.walpro.autobuilder.testsupport;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.adapter.KernelProjectJournal;
import com.walpro.autobuilder.adapter.ProjectKernel;
import com.walpro.autobuilder.agent.evaluation.CriteriaVerificationService;
import com.walpro.autobuilder.build.BuildToolProbeProperties;
import com.walpro.autobuilder.build.FileRoleClassifier;
import com.walpro.autobuilder.goal.GoalLifecycleCommands;
import com.walpro.autobuilder.settings.GoalPlannerConfigProperties;
import com.walpro.autobuilder.goal.GoalFixture;
import com.walpro.autobuilder.graph.goal.GoalGraphService;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.run.ProjectJournal;
import org.mockito.Mockito;
import org.mockito.quality.Strictness;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.function.Supplier;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static org.mockito.Mockito.when;

/**
 * T4-MN: the planner always has a project journal, as in the app. A test planner gets a real one: in the project's
 * own folder when {@code files} is a real file service (with an {@code output/}, as a run's project has), in a scratch
 * folder under {@code target/} when it is a mock.
 * The journal opens the first time it is used once the planner has a root goal, as the run opens it once the root
 * has a specification. The criteria verifier confirms every criterion unless the test sets its own.
 */
public final class PlannerJournals {
    private PlannerJournals() {}

    public static GoalFixture planner(FileService files, GoalGraphService graph,
                                             GoalPlannerConfigProperties config) {
        var holder = new GoalFixture[1];
        var planner = new GoalFixture(files, graph, config, commands(files, () -> holder[0]));
        holder[0] = planner;
        planner.setCriteriaVerificationService(allClear());
        return planner;
    }

    /** As {@link #planner}, over the journal {@code wrap} makes of the test journal (a journal that refuses, say). */
    public static GoalFixture planner(FileService files, GoalGraphService graph, GoalPlannerConfigProperties config,
                                             java.util.function.UnaryOperator<ProjectJournal> wrap) {
        var holder = new GoalFixture[1];
        var journal = wrap.apply(new OpeningJournal(kernelFor(files), () -> holder[0]));
        var planner = new GoalFixture(files, graph, config, new GoalLifecycleCommands(journal));
        holder[0] = planner;
        planner.setCriteriaVerificationService(allClear());
        return planner;
    }

    /** As {@link #planner}, wrapped in a Mockito spy; the journal reads the root goal from the spy. */
    public static GoalFixture spiedPlanner(FileService files, GoalGraphService graph,
                                                  GoalPlannerConfigProperties config) {
        var holder = new GoalFixture[1];
        var real = new GoalFixture(files, graph, config, commands(files, () -> holder[0]));
        // Set before spying: the planner's own helpers keep the real instance, and the spy copies its fields.
        real.setCriteriaVerificationService(allClear());
        var planner = Mockito.spy(real);
        holder[0] = planner;
        return planner;
    }

    /** The goal commands over a journal for {@code files}' project, opened for {@code planner}'s root on first use. */
    public static GoalLifecycleCommands commands(FileService files, Supplier<GoalFixture> planner) {
        return new GoalLifecycleCommands(new OpeningJournal(kernelFor(files), planner));
    }

    public static ProjectKernel kernelFor(FileService files) {
        FileService kernelFiles = files;
        if (files != null && !Mockito.mockingDetails(files).isMock()) {
            try {
                Files.createDirectories(files.getRootDir().resolve("output"));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        } else {
            try {
                Path scratch = Path.of("target", "planner-journals");
                Files.createDirectories(scratch);
                Path project = Files.createTempDirectory(scratch, "project");
                Files.createDirectories(project.resolve("output"));
                kernelFiles = new FileService(project.toString(), new ObjectMapper());
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return new ProjectKernel(kernelFiles, new FileRoleClassifier(new BuildToolProbeProperties()),
                new RunIdentityService(kernelFiles, new ObjectMapper()),
                new ProjectKernelStorage(kernelFiles.getRootDir()));
    }

    public static CriteriaVerificationService allClear() {
        var verifier = mock(CriteriaVerificationService.class, withSettings().strictness(Strictness.LENIENT));
        when(verifier.verifyCompletion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
        return verifier;
    }

    /**
     * The journal closes a goal on the verifier's second opinion of the published tree; a test verifier that does not
     * say otherwise confirms it there.
     */
    public static void confirmsOnTheSecondLook(CriteriaVerificationService verifier) {
        Mockito.lenient().when(verifier.verifySecondOpinion(org.mockito.ArgumentMatchers.any(), any(), any(), any()))
                .thenReturn(CriteriaVerificationService.CompletionVerification.allClear());
    }

    /** The project journal, bootstrapped from the planner's root goal the first time it is read or written. */
    private static final class OpeningJournal implements ProjectJournal {
        private final ProjectKernel kernel;
        private final KernelProjectJournal journal;
        private final Supplier<GoalFixture> planner;

        OpeningJournal(ProjectKernel kernel, Supplier<GoalFixture> planner) {
            this.kernel = kernel;
            this.journal = new KernelProjectJournal(kernel);
            this.planner = planner;
        }

        private void open() throws IOException {
            if (journal.committed().isPresent()) return;
            var owner = planner.get();
            var root = owner == null ? null : owner.getRootGoal();
            if (root == null) return;
            String specification = root.getDescription() == null || root.getDescription().isBlank()
                    ? "Test project" : root.getDescription();
            kernel.open(root.getId(), specification, owner.getAllGoals());
        }

        @Override
        public Optional<Committed> committed() throws IOException {
            open();
            return journal.committed();
        }

        @Override
        public java.util.Map<com.walpro.autobuilder.kernel.domain.goal.GoalId, com.walpro.autobuilder.kernel.domain.goal.GoalStatus>
                goalStatusesAt(long revision) throws IOException {
            return journal.goalStatusesAt(revision);
        }

        @Override
        public PublishedTree publishedTree(Committed committed) throws IOException {
            return journal.publishedTree(committed);
        }

        @Override
        public <T> Optional<T> locked(Work<T> work) throws IOException {
            open();
            return journal.locked(work);
        }

        @Override
        public ContentReference storeText(String text) throws IOException {
            return journal.storeText(text);
        }
    }
}
