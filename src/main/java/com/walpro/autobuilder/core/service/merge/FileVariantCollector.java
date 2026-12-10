package com.walpro.autobuilder.core.service.merge;

import com.walpro.autobuilder.capability.adapter.LegacyJournalContributors;
import com.walpro.autobuilder.core.build.CompileProbeWorkspace;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.service.FileService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.util.Map;

/**
 * What the merge may take: the candidates the project journal accepted and has not yet integrated, each with the
 * writes and deletions it proposed (T4-MH). The journal is the only selection -- the per-cycle {@code meta.json}
 * verdict the merge used to scan is no longer read. Without a journal there is nothing to merge.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class FileVariantCollector {

    private final FileService fileService;

    @Autowired(required = false)
    private LegacyJournalContributors journalContributors;

    public Map<String, LegacyJournalContributors.Pending> journalCandidates(CycleContextData context) {
        if (journalContributors == null) return Map.of();
        try {
            var output = fileService.resolveSecurePath(context.outputPath());
            var root = fileService.getRootDir();
            CompileProbeWorkspace.validatePath(root.toString(), root.relativize(output).toString());
            return journalContributors.pending(output);
        } catch (IOException | RuntimeException e) {
            log.warn("Unable to read journal candidates: {}", e.toString());
            return Map.of();
        }
    }

    public boolean hasAnyVariant(CycleContextData context) {
        return !journalCandidates(context).isEmpty();
    }

    /** T4-MK: whether the journal holds an accepted candidate made for {@code plannerGoalId} that no merge integrated. */
    public boolean hasPendingFor(CycleContextData context, String plannerGoalId) {
        return plannerGoalId != null
                && journalCandidates(context).values().stream().anyMatch(p -> plannerGoalId.equals(p.plannerGoalId()));
    }
}
