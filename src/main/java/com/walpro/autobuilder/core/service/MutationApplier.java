package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.agent.evolution.model.FileMutation;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.persistence.MutationSnapshotService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Path;

import com.walpro.autobuilder.platform.FileService;
@Slf4j
@Service
@RequiredArgsConstructor
public class MutationApplier {

    private final FileService fileService;
    private final MutationSnapshotService mutationSnapshotService;

    public void applyRegularMutations(CycleContextData context) throws IOException {
        applyMutations(context);
        mutationSnapshotService.writeMutationMeta(context);
        log.info("Mutation meta written for cycle {}", context.cycleName());
    }

    /**
     * Records the candidate under {@code mutations/<cycle>/}: what the merge and the journal read. Nothing here
     * writes the published tree -- that is the merge's, staged (T4-MH).
     */
    private void applyMutations(CycleContextData context) throws IOException {
        var mutations = context.evolutionOutcome();
        if (mutations == null) {
            log.warn("No evolution outcome found — skipping mutation application.");
            return;
        }

        String mutationPrefix = "mutations/" + context.cycleName() + "/";

        for (FileMutation file : mutations.addedOrChangedFiles()) {
            try {
                writeFile(mutationPrefix + file.path(), file.content(), "mutations");
            } catch (FileAlreadyExistsException e) {
                log.warn("Skipping mutation for [{}]: path conflicts with an existing directory — LLM may have returned a directory path as a file path", file.path());
            } catch (IOException e) {
                log.warn("Skipping mutation for [{}]: {}", file.path(), e.getMessage());
            }
        }

        for (String deleted : mutations.deletedFiles()) {
            try {
                deleteFile(mutationPrefix + deleted, "mutations");
            } catch (IOException e) {
                log.warn("Skipping delete for [{}]: {}", deleted, e.getMessage());
            }
        }
    }

    public Path resolveMutationPath(String cycleName) throws IOException {
        return fileService.resolveSecurePath("mutations/" + cycleName);
    }
    
    public Path resolveOutputPath() throws IOException {
        return fileService.resolveSecurePath("output");
    }

    private void writeFile(String path, String content, String label) throws IOException {
        fileService.writeFile(path, content);
        log.info("Wrote to {}: {}", label, path);
    }

    private void deleteFile(String path, String label) throws IOException {
        fileService.deleteFile(path);
        log.info("Deleted from {}: {}", label, path);
    }
}
