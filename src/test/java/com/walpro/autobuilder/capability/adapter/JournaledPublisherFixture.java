package com.walpro.autobuilder.capability.adapter;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.walpro.autobuilder.core.build.TestBuildToolRegistry;
import com.walpro.autobuilder.core.init.RunIdentityService;
import com.walpro.autobuilder.core.service.FileService;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.kernel.domain.integration.IntegrationStatus;
import com.walpro.autobuilder.persistence.ProjectKernelStorage;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/** A project with its journal opened on the files it has now, and the publisher over it -- for callers outside this package. */
public final class JournaledPublisherFixture {
    private final LegacyProjectKernel kernel;
    public final KernelArtifactPublisher publisher;

    public JournaledPublisherFixture(FileService files, GoalEntity root) throws IOException {
        var roles = TestBuildToolRegistry.classifier();
        kernel = new LegacyProjectKernel(files, roles, new RunIdentityService(files, new ObjectMapper()),
                new ProjectKernelStorage(files.getRootDir()));
        kernel.open(root.getId(), root.getDescription(), List.of(root));
        publisher = new KernelArtifactPublisher(kernel, files, roles, new LegacyJournalContributors(kernel));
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
