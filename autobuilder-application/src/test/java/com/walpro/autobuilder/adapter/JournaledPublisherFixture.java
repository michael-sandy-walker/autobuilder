package com.walpro.autobuilder.adapter;

import com.walpro.autobuilder.run.goal.GoalView;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.build.TestBuildToolRegistry;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** A project with its journal opened on the files it has now, and the publisher over it -- for callers outside this package. */
public final class JournaledPublisherFixture {
    private final ProjectKernel kernel;
    public final KernelArtifactPublisher publisher;

    public JournaledPublisherFixture(FileService files, GoalView root) throws IOException {
        var roles = TestBuildToolRegistry.classifier();
        kernel = new ProjectKernel(files, roles, new RunIdentityService(files, new ObjectMapper()),
                new ProjectKernelStorage(files.getRootDir()));
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        publisher = new KernelArtifactPublisher(kernel, files, roles, new JournalContributors(kernel));
    }

    /**
     * A publisher whose journal is not opened yet: the first caller that needs it opens it on the files then present
     * (as {@code ProjectInputService} does), so a test may lay out files after its setup.
     */
    public static KernelArtifactPublisher unopened(FileService files) {
        var roles = TestBuildToolRegistry.classifier();
        var kernel = new ProjectKernel(files, roles, new RunIdentityService(files, new ObjectMapper()),
                new ProjectKernelStorage(files.getRootDir()));
        return new KernelArtifactPublisher(kernel, files, roles, new JournalContributors(kernel));
    }

    /** A publisher over a journal opened on the files {@code files} has now, under a plain root goal. */
    public static KernelArtifactPublisher openOn(FileService files) throws IOException {
        return new JournaledPublisherFixture(files,
                new GoalEntity("root", "Objective", "system", com.walpro.autobuilder.run.goal.GoalType.GOAL, null)).publisher;
    }

    /** Each publication's status, in the order the journal holds them. */
    public List<IntegrationStatus> integrations() throws IOException {
        return kernel.view().state().integrations().values().stream().map(i -> i.status()).toList();
    }

    /** The published content of each artifact, by name, as digests. */
    public Map<String, String> published() throws IOException {
        var view = kernel.view();
        var out = new java.util.TreeMap<String, String>();
        var revisions = view.publishedRevisions();
        view.state().artifacts().forEach((id, artifact) -> out.put(artifact.name(), revisions.get(id).content().digest().value()));
        return out;
    }
}
