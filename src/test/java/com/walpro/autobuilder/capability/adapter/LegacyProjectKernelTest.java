package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.kernel.domain.goal.Goal;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.domain.goal.GoalSpecification;
import com.walpro.autobuilder.kernel.domain.goal.GoalStatus;
import com.walpro.autobuilder.kernel.event.EventEnvelope;
import com.walpro.autobuilder.kernel.event.EventId;
import com.walpro.autobuilder.kernel.event.goal.GoalCreated;
import com.walpro.autobuilder.kernel.event.goal.ProjectBootstrapped;
import com.walpro.autobuilder.kernel.persistence.FileEventJournal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LegacyProjectKernelTest {
    @TempDir Path project;

    @Test
    void reopensTheOriginalProjectAndReplaysLaterEvents() throws Exception {
        var path = project.resolve(LegacyProjectKernel.JOURNAL_PATH);
        var firstRun = newKernel().open("legacy-root", "Keep a balanced ledger");
        var projectId = LegacyKernelIdentity.projectId(project.toRealPath());
        var rootId = new GoalId(LegacyKernelIdentity.scopedId(projectId, "goal", "legacy-root"));
        assertThat(firstRun.revision()).isEqualTo(1);
        assertThat(firstRun.findGoal(rootId).orElseThrow().specification().objective())
                .isEqualTo("Keep a balanced ledger");

        var journal = new FileEventJournal(path);
        var bootstrap = journal.readAfter(0, 1).getFirst();
        assertThat(bootstrap.payload()).isInstanceOfSatisfying(ProjectBootstrapped.class, event -> {
            assertThat(event.projectId()).isEqualTo(projectId);
            assertThat(event.legacyRootGoalId()).isEqualTo("legacy-root");
        });

        var next = new Goal(new GoalId(UUID.randomUUID()), Optional.of(rootId),
                new GoalSpecification("Subgoal", "Record an entry", Set.of(), List.of()),
                List.of(), List.of(), GoalStatus.ACTIVE);
        var command = UUID.randomUUID();
        journal.appendAtomically(command, 1, List.of(new EventEnvelope(EventId.random(), command, projectId,
                Optional.empty(), 2, 1, "GoalCreated", bootstrap.actor(), Instant.now(), new GoalCreated(next))));

        var reopened = newKernel().open("new-legacy-root", "A later specification");
        assertThat(reopened.revision()).isEqualTo(2);
        assertThat(reopened.goals()).containsExactlyInAnyOrderEntriesOf(
                java.util.Map.of(rootId, firstRun.findGoal(rootId).orElseThrow(), next.id(), next));
        assertThat(new FileEventJournal(path).readAfter(0, 10)).hasSize(2);
    }

    @Test
    void concurrentOpenersCommitOneBootstrap() throws Exception {
        var start = new CountDownLatch(1);
        try (var workers = Executors.newFixedThreadPool(2)) {
            var a = workers.submit(() -> {
                start.await();
                return newKernel().open("root", "Objective");
            });
            var b = workers.submit(() -> {
                start.await();
                return newKernel().open("root", "Objective");
            });
            start.countDown();
            assertThat(a.get()).isEqualTo(b.get());
        }
        assertThat(new FileEventJournal(project.resolve(LegacyProjectKernel.JOURNAL_PATH)).readAfter(0, 10)).hasSize(1);
    }

    @Test
    void rejectsAJournalCopiedFromADifferentProject() throws Exception {
        newKernel().open("root", "Objective");
        var other = Files.createTempDirectory(project, "other-");
        var copiedJournal = other.resolve(LegacyProjectKernel.JOURNAL_PATH);
        Files.createDirectories(copiedJournal.getParent());
        Files.copy(project.resolve(LegacyProjectKernel.JOURNAL_PATH), copiedJournal);
        var otherKernel = new LegacyProjectKernel(new FileService(other.toString(), new ObjectMapper()));
        assertThatThrownBy(() -> otherKernel.open("root", "Objective"))
                .isInstanceOf(java.io.IOException.class).hasMessageContaining("does not belong");
    }

    private LegacyProjectKernel newKernel() {
        return new LegacyProjectKernel(new FileService(project.toString(), new ObjectMapper()));
    }
}
