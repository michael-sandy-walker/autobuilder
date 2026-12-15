package com.walpro.autobuilder.core.service.merge;

import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.model.MergeTrace;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import com.walpro.autobuilder.run.merge.MergeResult;
@Slf4j
@Service
@RequiredArgsConstructor
public class CycleMergeTracker {


    public CycleContextData track(CycleContextData context, String path, MergeResult result) {
        if (!result.wasSuccessful()) return context;

        MergeTrace trace = context.mergeTrace();
        if (trace == null) return context;

        // Append contributors (dedupe to keep list stable-ish)
        if (result.contributingCycles() != null && !result.contributingCycles().isEmpty()) {
            for (String cid : result.contributingCycles()) {
                if (cid == null || cid.isBlank()) continue;
                if (!trace.mergedCycles().contains(cid)) {
                    trace.mergedCycles().add(cid);
                }
            }
        }

        if (result.merged() || result.adopted()) { // TODO: decide adoption semantics later
            trace.preMergeContent().putIfAbsent(path, result.previousContent());
        }

        trace.postMergeContent().put(path, result.currentContent());

        log.debug("Tracked merge result for {} — merged={}, adopted={}, contributors={}",
                path, result.merged(), result.adopted(), result.contributingCycles());

        return context;
    }

    public List<String> getMergedCycles(CycleContextData context) {
        if (context.mergeTrace() == null || context.mergeTrace().mergedCycles() == null) {
            return Collections.emptyList();
        }
        return new ArrayList<>(context.mergeTrace().mergedCycles()); // defensive copy
    }
}
