package com.walpro.autobuilder.core.service;

import com.walpro.autobuilder.adapter.ProjectKernel;
import com.walpro.autobuilder.client.LlmUsageTracker;
import com.walpro.autobuilder.core.init.StartModeService;
import com.walpro.autobuilder.core.init.TargetCatalog;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.platform.RunIdentityService;
import com.walpro.autobuilder.platform.behaviour.BehaviourHistory;
import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
import com.walpro.autobuilder.run.CycleContextData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * What the run and its project look like now, for anyone who asks.
 *
 * <p>Owns nothing. Reads the run's context ({@link RunCoordinator}), how the run began ({@link ProjectLifecycle}), the
 * journal's committed revision, the targets on disk, the model usage and the run's events. Commands nothing.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RunReadout {

    private final RunCoordinator run;
    private final ProjectLifecycle lifecycle;
    private final ProjectKernel projectKernel;
    private final StartModeService startModeService;
    private final TargetCatalog targetCatalog;
    private final RunIdentityService runIdentityService;
    private final FileService files;
    private final LlmUsageTracker llmUsageTracker;
    private final BehaviourLogger behaviourLogger;
    private final BehaviourHistory behaviourHistory;

    /**
     * @param context         the last cycle's context; empty before the first cycle
     * @param journalRevision the revision the project journal has committed, which the context can trail; null when the
     *                        journal could not be read
     */
    public record Status(Optional<CycleContextData> context, Long journalRevision) {}

    public Status status() {
        Long revision = null;
        try {
            revision = projectKernel.committedRevision();
        } catch (IOException | RuntimeException e) {
            log.debug("status: the project journal could not be read: {}", e.toString());
        }
        return new Status(run.getContext(), revision);
    }

    /** What is startable, what this run is pointed at, and whether it is holding. */
    public Map<String, Object> startState() {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("held", lifecycle.held());
        body.put("awaitingGoal", lifecycle.awaitingGoal());
        var d = startModeService.decide();
        body.put("mode", d.mode().name());
        body.put("situation", d.situation().name());
        body.put("allowed", d.allowed());
        body.put("explanation", d.explanation());
        Path base = files.getRootDir().toAbsolutePath().normalize();
        body.put("target", base.getFileName() == null ? base.toString() : base.getFileName().toString());
        body.put("targetPath", base.toString());
        // T5-BV: the open project's lineage, so the graph explorer can mark it among the others.
        body.put("lineageId", runIdentityService.lineageId());
        List<Map<String, Object>> rows = new ArrayList<>();
        for (var t : targetCatalog.targets()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", t.name());
            row.put("situation", t.situation().name());
            row.put("sourceFiles", t.sourceFiles());
            row.put("hasSeed", t.hasSeed());
            row.put("seedSummary", t.seedSummary());
            row.put("hasYardstick", t.hasYardstick());
            row.put("priorRunState", t.priorRunState());
            row.put("modes", t.supportedModes().stream().map(Enum::name).toList());
            row.put("current", t.name().equals(body.get("target")));
            rows.add(row);
        }
        body.put("targets", rows);
        return body;
    }

    /** The targets available to start, and the mode this run was started in, as text. */
    public String targets() {
        StringBuilder body = new StringBuilder(targetCatalog.render());
        var decision = startModeService.decide();
        body.append("\nTHIS RUN\n  mode          ").append(decision.mode())
            .append("\n  tree          ").append(decision.situation())
            .append("\n  ").append(decision.allowed() ? "allowed       " : "REFUSED       ")
            .append(decision.explanation()).append('\n');
        return body.toString();
    }

    public LlmUsageTracker.Snapshot usage() {
        return llmUsageTracker.snapshot();
    }

    /** The running loop at a glance: counts, what it works on, its latest events, the refusal that recurs most. */
    public Map<String, Object> live() {
        return behaviourLogger.live();
    }

    /** Notable events before {@code before}, newest first, read back from the run's behaviour log. */
    public List<Map<String, Object>> eventsBefore(Instant before, int limit) {
        return behaviourHistory.before(before, limit);
    }
}
