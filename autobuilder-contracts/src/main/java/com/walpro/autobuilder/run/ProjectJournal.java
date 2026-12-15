package com.walpro.autobuilder.run;

import com.walpro.autobuilder.kernel.KernelSubmissionService;
import com.walpro.autobuilder.kernel.command.CommandMetadata;
import com.walpro.autobuilder.kernel.domain.authority.ActorId;
import com.walpro.autobuilder.kernel.domain.authority.AuthorityContext;
import com.walpro.autobuilder.kernel.domain.content.ContentReference;
import com.walpro.autobuilder.kernel.domain.goal.GoalId;
import com.walpro.autobuilder.kernel.state.KernelSnapshot;

import java.io.IOException;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * What the goal lifecycle use cases need from the project's journal. An adapter supplies it when fenced publication
 * is on; without it the planner's own records (GoalStack and the graph) are the store.
 */
public interface ProjectJournal {

    /** The committed state, or empty before the project's journal exists. */
    Optional<Committed> committed() throws IOException;

    /**
     * @param sources       the planner's id for each goal the journal holds
     * @param statusChanges when and why each goal's status last changed
     */
    record Committed(UUID projectId, GoalId rootGoalId, KernelSnapshot state, Map<GoalId, String> sources,
                     Map<GoalId, StatusChange> statusChanges) {}

    record StatusChange(Instant at, String reason) {}

    /** T4-KO: each goal's status as the journal had it at {@code revision}; a goal created later is absent. */
    Map<GoalId, com.walpro.autobuilder.kernel.domain.goal.GoalStatus> goalStatusesAt(long revision) throws IOException;

    /** The published tree as the committed state records it. Fails when a live file no longer matches its record. */
    PublishedTree publishedTree(Committed committed) throws IOException;

    /** @param inputDigests a digest per input file, to notice a change; @param contents each published file's text */
    record PublishedTree(Map<String, String> inputDigests, Map<String, String> contents) {}

    /** Runs work as this project's goal actor, under the journal's write lock; empty when the journal does not exist. */
    <T> Optional<T> locked(Work<T> work) throws IOException;

    @FunctionalInterface
    interface Work<T> {
        T run(Session session) throws IOException;
    }

    /** The kernel, acting as the goal actor of one project. */
    record Session(UUID projectId, ActorId actor, KernelSubmissionService kernel) {
        public CommandMetadata metadata(Instant at) {
            return new CommandMetadata(UUID.randomUUID(), projectId, null, kernel.snapshot().revision(), at);
        }

        public AuthorityContext authority(Instant at, String reason) {
            return new AuthorityContext(actor, at, reason);
        }
    }

    /** Stores text and returns the reference that criteria and evidence point at. */
    ContentReference storeText(String text) throws IOException;
}
