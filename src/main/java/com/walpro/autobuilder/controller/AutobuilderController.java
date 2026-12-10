package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.lifecycle.BasicSignals;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.lifecycle.Signal;
import com.walpro.autobuilder.core.lifecycle.SignalType;
import com.walpro.autobuilder.core.service.AutobuilderService;
import com.walpro.autobuilder.goal.CoverageReviewResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.Optional;

@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
@Slf4j
public class AutobuilderController {

    private final AutobuilderService autobuilderService;
    private final com.walpro.autobuilder.client.LlmUsageTracker llmUsageTracker;
    private final com.walpro.autobuilder.capability.adapter.LegacyProjectKernel projectKernel;

    /**
     * T4-DQ: optional — the loop can already back out of its own bad path, but until this there
     * was no way for a PERSON to ask. Optional so a context without checkpointing still starts.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.checkpoint.RewindService rewindService;

    /**
     * Reads a project the loop did not create and reports what is there. Optional so a context
     * without it still starts.
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.ColdReadService coldReadService;

    /** T4-CQ: runs an imported project's own tests, in a copy, so a read never writes. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.ColdReadVerification coldReadVerification;

    // The target directory: its bootstrap/, output/, meta/ and logs/ (see the functional documentation).
    @org.springframework.beans.factory.annotation.Value("${file.base-path}")
    private String fileBasePath;

    /**
     * What is in the tree this loop is pointed at, read as if it had never seen it.
     *
     * <p>Answers the question a person asks before pointing the loop at someone else's code: what
     * does it think this project even is? Deterministic and read-only, so it can be run against a
     * tree without changing anything in it.
     */
    @GetMapping(value = "/cold-read", produces = org.springframework.http.MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> coldRead(
            @RequestParam(name = "runTests", required = false, defaultValue = "false") boolean runTests) {
        if (coldReadService == null) {
            return ResponseEntity.status(503).body("Cold read is not enabled in this context.\n");
        }
        java.nio.file.Path root = java.nio.file.Path.of(fileBasePath, "output").toAbsolutePath().normalize();
        // Opt-in, because it builds: minutes of work and a reach for the network is not something
        // to do because somebody asked what a directory holds. The build runs in a COPY, so asking
        // still never writes to the project.
        com.walpro.autobuilder.core.coldread.ColdReadVerification.Result verification = null;
        if (runTests) {
            if (coldReadVerification == null) {
                verification = com.walpro.autobuilder.core.coldread.ColdReadVerification.Result
                        .notAttempted("the verification service is not available in this context");
            } else {
                verification = coldReadVerification.verify(root);
            }
        }
        return ResponseEntity.ok(com.walpro.autobuilder.core.coldread.ColdReadReport.render(
                coldReadService.read(root), verification));
    }

    /** T4-DP: what is startable, and which modes each target supports. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.init.TargetCatalog targetCatalog;

    /** T4-DP: how this run began, and whether the tree agreed to it. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.init.StartModeService startModeService;

    /**
     * The targets available to start, with what each one carries and the modes it supports.
     *
     * <p>The question that comes before choosing a start mode: what is there to start? A target
     * carrying a specification can be begun fresh, one carrying a lineage can be continued, and
     * someone else's code can only be adopted.
     */
    @GetMapping(value = "/targets", produces = org.springframework.http.MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> targets() {
        if (targetCatalog == null) {
            return ResponseEntity.status(503).body("The target catalogue is not enabled in this context.\n");
        }
        StringBuilder body = new StringBuilder(targetCatalog.render());
        if (startModeService != null) {
            var decision = startModeService.decide();
            body.append("\nTHIS RUN\n  mode          ").append(decision.mode())
                .append("\n  tree          ").append(decision.situation())
                .append("\n  ").append(decision.allowed() ? "allowed       " : "REFUSED       ")
                .append(decision.explanation()).append('\n');
        }
        return ResponseEntity.ok(body.toString());
    }

    /**
     * T4-DP slice 4: everything the chooser needs, as JSON — what is startable, what this run is
     * pointed at, and whether it is holding.
     */
    @GetMapping("/start-state")
    public ResponseEntity<Map<String, Object>> startState() {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("held", autobuilderService.held());
        body.put("awaitingGoal", autobuilderService.awaitingGoal());
        if (startModeService != null) {
            var d = startModeService.decide();
            body.put("mode", d.mode().name());
            body.put("situation", d.situation().name());
            body.put("allowed", d.allowed());
            body.put("explanation", d.explanation());
        }
        java.nio.file.Path base = java.nio.file.Path.of(fileBasePath).toAbsolutePath().normalize();
        body.put("target", base.getFileName() == null ? base.toString() : base.getFileName().toString());
        body.put("targetPath", base.toString());
        // T5-BV: the open project's lineage, so the graph explorer can mark it among the others.
        if (runIdentityService != null) body.put("lineageId", runIdentityService.lineageId());
        if (targetCatalog != null) {
            List<Map<String, Object>> rows = new java.util.ArrayList<>();
            for (var t : targetCatalog.targets()) {
                Map<String, Object> row = new java.util.LinkedHashMap<>();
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
        }
        return ResponseEntity.ok(body);
    }

    /**
     * T4-DP slice 4: release a held run and start it in the chosen mode.
     *
     * <p>Only a held run can be released. A start mode is chosen once, so a run that is already
     * going says so rather than half-applying a second one.
     */
    @PostMapping("/start")
    public ResponseEntity<Map<String, Object>> start(@RequestParam String mode) {
        com.walpro.autobuilder.core.init.StartMode requested;
        try {
            requested = com.walpro.autobuilder.core.init.StartMode
                    .valueOf(mode.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false,
                    "message", "mode must be one of "
                            + java.util.Arrays.toString(com.walpro.autobuilder.core.init.StartMode.values())));
        }
        try {
            var decision = autobuilderService.startNow(requested);
            Map<String, Object> body = new java.util.LinkedHashMap<>();
            body.put("ok", decision.allowed());
            body.put("mode", decision.mode().name());
            body.put("situation", decision.situation().name());
            body.put("message", decision.explanation());
            return decision.allowed() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false,
                    "message", "the start failed part-way: " + e.getMessage()));
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.goal.GoalPlannerService goalPlannerServiceForGoal;


    /**
     * T4-CQ: give an adopted project a goal.
     *
     * <p>An adopted codebase deliberately gets no goal at startup — inventing one is the
     * circularity the import ticket warns about, where the loop writes a specification and then
     * grades itself against it. But that left no way to supply one either, so an adopted project
     * could be read and never worked on. This is the way.
     *
     * <p>Written to {@code bootstrap/seed.txt} as well as set live, so the goal is durable, is
     * visible in the same place every other target keeps its specification, and a restart
     * reproduces this run rather than starting goalless again.
     *
     * <p>Refuses when a root goal already exists. Replacing the purpose of a run that is already
     * pursuing one is not an edit, it is a different run.
     */
    @PostMapping(value = "/goal", consumes = org.springframework.http.MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<Map<String, Object>> setGoal(@RequestBody String goalText) {
        String text = goalText == null ? "" : goalText.strip();
        if (text.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("ok", false,
                    "message", "The goal text is empty."));
        }
        // T4-EK: not while the project is being reverse-engineered -- the loop would start beside the job's builds, and
        // the seed the job writes could no longer be confirmed.
        if (reverseEngineeringJob != null && "running".equals(reverseEngineeringJob.state().phase())) {
            return ResponseEntity.status(409).body(Map.of("ok", false,
                    "message", "The project is being reverse-engineered; set its goal once that is done."));
        }
        try {
            String goalId = autobuilderService.setRootGoal(goalText);
            return ResponseEntity.ok(Map.of("ok", true, "goalId", goalId,
                    "message", "Root goal set and written to bootstrap/seed.txt. The loop picks it up on "
                            + "its next cycle."));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-DQ: where the loop's state stands, as distinct from which point is newest on disk. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.checkpoint.CheckpointService checkpointService;

    private final com.walpro.autobuilder.core.init.RunIdentityService runIdentityService;

    /**
     * T5-R: session LLM token usage — cumulative totals plus a per-role breakdown. Tokens, not
     * dollars: the target runs a local model (project_local_first_constraint), so tokens are the
     * honest cost unit. {@code callsWithUsage} vs {@code calls} shows how many responses actually
     * carried a usage block (a provider that omits it lowers the ratio).
     */
    @GetMapping("/usage")
    public ResponseEntity<com.walpro.autobuilder.client.LlmUsageTracker.Snapshot> usage() {
        return ResponseEntity.ok(llmUsageTracker.snapshot());
    }

    /**
     * Triggers a bootstrap pass (respecting existing reset / bootstrap logic)
     * and returns the resulting status.
     */
    @PostMapping("/bootstrap")
    public ResponseEntity<AutobuilderStatusResponse> bootstrap() {
        autobuilderService.bootstrapOnce();
        return status();
    }

    /**
     * Runs a single Autobuilder cycle on demand and returns the new status.
     */
    @PostMapping("/cycle")
    public ResponseEntity<AutobuilderStatusResponse> runSingleCycle() {
        autobuilderService.runRequestedCycle();
        return status();
    }

    /**
     * Returns the last known Autobuilder state (bootstrap or cycle).
     */
    @GetMapping("/status")
    public ResponseEntity<AutobuilderStatusResponse> status() {
        Optional<CycleContextData> maybeContext = autobuilderService.getContext();
        AutobuilderStatusResponse body = maybeContext
                .map(AutobuilderStatusResponse::from)
                .orElseGet(AutobuilderStatusResponse::empty);
        try {
            body.setJournalRevision(projectKernel.committedRevision());
        } catch (java.io.IOException | RuntimeException e) {
            log.debug("status: the project journal could not be read: {}", e.toString());
        }
        return ResponseEntity.ok(body);
    }
    
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.propose.ProposeStep proposeStep;

    /**
     * T4-FC: drafts what Autobuilder's own code should change from this project's run, checks each draft and records
     * it in {@code meta/decisions.ndjson} -- in the background. For a outcome put into
     * {@code meta/yardstick-result.txt} after the run ended.
     */
    @PostMapping("/propose")
    public ResponseEntity<String> propose() {
        if (proposeStep == null) return ResponseEntity.status(503).body("The propose step is not available.");
        return proposeStep.start(proposeStep.project())
                ? ResponseEntity.accepted().body("Proposing from the last run; the drafts land in meta/decisions.ndjson.")
                : ResponseEntity.status(409).body("A proposal is already running.");
    }

    /** T4-EZ: follows the reviews appended to Autobuilder's decisions since the last proposal (no new proposal). */
    @PostMapping("/propose/reviews")
    public ResponseEntity<String> followReviews() {
        if (proposeStep == null) return ResponseEntity.status(503).body("The propose step is not available.");
        return ResponseEntity.ok("Followed " + proposeStep.followReviews(proposeStep.project()) + " review(s).");
    }

    @PostMapping("/evolve")
    public ResponseEntity<String> evolveProjectManually() {
        return ResponseEntity.ok(autobuilderService.runRequestedCycle()
                ? "Evolution cycle ran."
                : "No cycle ran: the run is held, paused or waiting for a goal or an import; see /autobuilder/status.");
    }

    /**
     * Wipes the goal graph + mutation/output/snapshot folders, re-seeds the root goal from
     * {@code bootstrap/seed.txt}, and runs a fresh cycle. Same effect as restarting the JVM
     * with {@code autobuilder.service.reset-on-start=true} but without the restart.
     */
    @PostMapping("/reset")
    public ResponseEntity<Map<String, Object>> reset() {
        autobuilderService.forceReset();
        return ResponseEntity.ok(Map.of("ok", true, "message", "System reset and cycle started."));
    }

    /**
     * Runs a coverage retrospective against the root goal and injects any missing features
     * as new first-wave subgoals.  If gaps are found the system is unpaused automatically.
     * Safe to call when the system is idle, paused, or running.
     * <p>
     * T1-DE: proposals that paraphrase already-GIVEN_UP goals are filtered before injection.
     * droppedCount indicates how many LLM proposals were suppressed by the dedup filter.
     */
    @PostMapping("/coverage-review")
    public ResponseEntity<Map<String, Object>> coverageReview() {
        CoverageReviewResult result = autobuilderService.triggerCoverageReview();
        return ResponseEntity.ok(Map.of(
                "gapsFound", !result.injected().isEmpty(),
                "injectedCount", result.injected().size(),
                "droppedCount", result.dropped(),
                "injectedFeatures", result.injected()
        ));
    }

    /** T4-EC slice 4: bringing a project into this one; optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.merge.ProjectInputService projectInputService;

    /** A project to bring in: its label, the run that grew it (or none, for a third party's), its directory, what it is for. */
    /** T4-EG: every import lands pending; {@code POST /inputs/{id}/keep} makes it part of the project. */
    public record InputRequest(String label, String runId, String dir, String intent, String addedBy, boolean runs) {
    }

    /**
     * T4-EC slice 4: one project brought into the project this application is working on -- code, goal tree, criteria
     * and graph as one operation, between cycles. Further input does not start over: the work goes on from the new state.
     */
    @PostMapping("/inputs")
    public ResponseEntity<?> bringInput(@RequestBody InputRequest r) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        if (r.label() == null || r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "an input needs a label and a dir"));
        try {
            return ResponseEntity.ok(autobuilderService.bringInput(projectInputService, new com.walpro.autobuilder.core.merge.ProjectInputService.Request(
                    r.label(), r.runId(), java.nio.file.Path.of(r.dir()), r.intent(), r.addedBy() == null ? "operator" : r.addedBy(), r.runs())));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.StatedInputService statedInputService;

    /**
     * T4-ES: the project's next input in words -- what it should also do, one statement a line. Each line is first
     * checked against the code; what the project already does lands finished with its checks, the rest as open work
     * under the reopened root. Slow (the project is exercised); lands at once.
     */
    @PostMapping(value = "/inputs/words", consumes = org.springframework.http.MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<?> takeStatedInput(@RequestBody String text, @RequestParam(required = false) String by) {
        if (statedInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(autobuilderService.takeStatedInput(statedInputService, text, by));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EI: a capability import's stage in front of the import; optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.merge.CapabilityImportService capabilityImportService;

    /** A source to take capabilities from: its label, the run that grew it (or none), its directory. */
    public record CapabilitySource(String label, String runId, String dir, String addedBy) {
    }

    /** One choice: the capability, {@code leave_out} / {@code code} / {@code adapt} / {@code idea}, what it is for here. */
    public record CapabilityChoice(String capability, String mode, String description, boolean reference) {
    }

    /** T4-EI: what a source can do, found by a model probing it; nothing in the project changes. Slow. */
    @PostMapping("/capability-imports")
    public ResponseEntity<?> discoverCapabilities(@RequestBody CapabilitySource r) {
        if (capabilityImportService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        if (r.label() == null || r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "a capability import needs a label and a dir"));
        try {
            return ResponseEntity.ok(capabilityImportService.discover(r.label(), r.runId(), java.nio.file.Path.of(r.dir()),
                    r.addedBy() == null ? "operator" : r.addedBy()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/capability-imports")
    public ResponseEntity<?> openCapabilityImports() {
        if (capabilityImportService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(capabilityImportService.open());
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/capability-imports/{id}")
    public ResponseEntity<?> capabilityImport(@PathVariable String id) {
        if (capabilityImportService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(capabilityImportService.get(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EI: the operator's choices; the answer previews what they bring in and what keeps them from being met. */
    @PostMapping("/capability-imports/{id}/choices")
    public ResponseEntity<?> chooseCapabilities(@PathVariable String id, @RequestBody List<CapabilityChoice> choices) {
        if (capabilityImportService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            List<com.walpro.autobuilder.core.merge.CapabilityCut.Choice> made = choices.stream()
                    .map(c -> new com.walpro.autobuilder.core.merge.CapabilityCut.Choice(c.capability(),
                            com.walpro.autobuilder.core.merge.CapabilityCut.Mode.of(c.mode()), c.description(), c.reference()))
                    .toList();
            return ResponseEntity.ok(capabilityImportService.choose(id, made));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-EI: the chosen capabilities brought in -- the narrowed input through the ordinary import, which then waits
     * pending like any other (conflicts, keep, cancel).
     */
    @PostMapping("/capability-imports/{id}/import")
    public ResponseEntity<?> importCapabilities(@PathVariable String id) {
        if (capabilityImportService == null || projectInputService == null) {
            return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        }
        try {
            var request = capabilityImportService.request(id);
            var report = autobuilderService.bringInput(projectInputService, request);
            capabilityImportService.landed(id, report.inputId());
            return ResponseEntity.ok(report);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EK: reverse engineering, optional -- the run context has it, a slimmer one may not. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.ReverseEngineeringService reverseEngineeringService;

    /** A tree to reverse-engineer; the work (copies, variants, the account) goes under {@code work}, else beside the project. */
    public record ReverseEngineering(String dir, String work) {
    }

    /**
     * T4-EK slice (a): what a tree the loop did not build can be shown to do -- capabilities, and claims kept only when
     * the running tree bears them out and the tree without their capability does not. Reads a copy; slow (one build and
     * start per capability).
     */
    @PostMapping("/reverse-engineering")
    public ResponseEntity<?> reverseEngineer(@RequestBody ReverseEngineering r) {
        if (reverseEngineeringService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "reverse engineering is not enabled in this context"));
        if (r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "reverse engineering needs a dir"));
        java.nio.file.Path work = r.work() != null ? java.nio.file.Path.of(r.work())
                : java.nio.file.Path.of(fileBasePath, "meta", "reverse-engineering");
        try {
            return ResponseEntity.ok(reverseEngineeringService.reverseEngineer(java.nio.file.Path.of(r.dir()), work));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.coldread.ReverseEngineeringJob reverseEngineeringJob;

    /** T4-EK: reverse engineering of this run's own project, as a job; 409 while one runs. Follow it with GET. */
    @PostMapping("/reverse-engineering/job")
    public ResponseEntity<?> startReverseEngineering() {
        if (reverseEngineeringJob == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "reverse engineering is not enabled in this context"));
        if (!reverseEngineeringJob.start()) return ResponseEntity.status(409).body(Map.of("ok", false, "message", "reverse engineering is already running"));
        return ResponseEntity.accepted().body(reverseEngineeringJob.state());
    }

    /**
     * T4-EK slice (b): the seed the operator confirmed (text, as edited) made into this project's purpose and goal tree;
     * the waiting run is released and closes the root through its own closure edge.
     */
    @PostMapping(value = "/reverse-engineering/confirm", consumes = org.springframework.http.MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<?> confirmReverseEngineering(@RequestBody String seed) {
        if (reverseEngineeringJob == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "reverse engineering is not enabled in this context"));
        try {
            // A confirmation takes minutes (every kept check is run once more; lines of the operator's own are checked
            // against the code first), so the answer is "accepted" and the job says where it is. The loop is released
            // once the goal tree exists.
            var made = reverseEngineeringJob.confirm(seed == null ? "" : seed, autobuilderService::goalProvided);
            if (made == null) return ResponseEntity.accepted().body(Map.of("checking", true));
            return ResponseEntity.ok(made);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/reverse-engineering/job")
    public ResponseEntity<?> reverseEngineeringState() {
        if (reverseEngineeringJob == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "reverse engineering is not enabled in this context"));
        return ResponseEntity.ok(reverseEngineeringJob.state());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.services.ProjectServices projectServices;

    /**
     * T4-EN: the operator's answer about the services the project needs -- {@code yes} with the services as they left
     * them, {@code no}, or {@code withdraw} (forget the answer; nothing is started any more).
     */
    public record ServicesAnswer(String answer, List<com.walpro.autobuilder.core.services.ServiceProposal> services) {
    }

    /** T4-EN: what was said about this project's services, if anything. */
    @GetMapping("/services")
    public ResponseEntity<?> services() {
        if (projectServices == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "services are not enabled in this context"));
        return ResponseEntity.ok(java.util.Collections.singletonMap("recorded", projectServices.recorded().orElse(null)));
    }

    /**
     * T4-EN: records the answer. A yes while reverse engineering waits on it starts the job again at once -- the services
     * are then created fresh before each program start; a no leaves it to the operator to run it again without them.
     */
    @PostMapping("/services")
    public ResponseEntity<?> answerServices(@RequestBody ServicesAnswer a) {
        if (projectServices == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "services are not enabled in this context"));
        String answer = a.answer() == null ? "" : a.answer();
        switch (answer) {
            case "withdraw" -> {
                projectServices.withdraw();
                return ResponseEntity.ok(Map.of("recorded", "nothing"));
            }
            case "no" -> {
                projectServices.record(new com.walpro.autobuilder.core.services.ProjectServices.Decision(false,
                        a.services(), java.time.Instant.now()));
                if (reverseEngineeringJob != null) reverseEngineeringJob.servicesAnswered();
                return ResponseEntity.ok(Map.of("recorded", "no"));
            }
            case "yes" -> {
                if (a.services() == null || a.services().isEmpty()) {
                    return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "a yes needs the services to start"));
                }
                for (var s : a.services()) {
                    String invalid = s.invalid();
                    if (invalid != null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", s.name() + ": " + invalid));
                }
                projectServices.record(new com.walpro.autobuilder.core.services.ProjectServices.Decision(true,
                        a.services(), java.time.Instant.now()));
                if (reverseEngineeringJob != null && "needs-services".equals(reverseEngineeringJob.state().phase())) {
                    reverseEngineeringJob.servicesAnswered();
                    reverseEngineeringJob.start();
                }
                return ResponseEntity.ok(Map.of("recorded", "yes"));
            }
            default -> {
                return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "the answer is yes, no or withdraw"));
            }
        }
    }

    /** T4-EI: a capability import dropped before its import; the project was never touched. */
    @PostMapping("/capability-imports/{id}/cancel")
    public ResponseEntity<?> cancelCapabilityImport(@PathVariable String id) {
        if (capabilityImportService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(capabilityImportService.cancel(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-EC slice 5: how a held conflict is decided: for {@code input}, for {@code receiving}, or (T4-ED) {@code own}
     * with the operator's {@code resolution} -- and by whom.
     */
    /** T4-EY: {@code suggested} -- the decision is the model's suggestion or option taken unedited; null = not said. */
    public record ConflictDecision(String decision, String by, String resolution, Boolean suggested, String base) {
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.observability.behaviour.BehaviourLogger behaviourLoggerForLive;

    /** T4-ED: the running loop at a glance -- counts, what it works on, its latest events, the refusal that recurs most. */
    @GetMapping("/live")
    public ResponseEntity<?> live() {
        if (behaviourLoggerForLive == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "not available in this context"));
        return ResponseEntity.ok(behaviourLoggerForLive.live());
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.observability.behaviour.BehaviourHistory behaviourHistory;

    /** T4-ED: notable events before {@code before} (newest first), read back from the run's behaviour log. */
    @GetMapping("/live/events")
    public ResponseEntity<?> liveEvents(@RequestParam String before, @RequestParam(defaultValue = "50") int limit) {
        if (behaviourHistory == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "not available in this context"));
        java.time.Instant at;
        try {
            at = java.time.Instant.parse(before);
        } catch (java.time.format.DateTimeParseException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "before is an instant, e.g. 2026-11-03T20:00:00Z"));
        }
        return ResponseEntity.ok(behaviourHistory.before(at, Math.max(1, Math.min(limit, 200))));
    }

    /** T4-ED: every project brought in and not taken back out, kept or pending. */
    @GetMapping("/inputs/imports")
    public ResponseEntity<?> imports() {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        return ResponseEntity.ok(projectInputService.imports());
    }

    /** T4-ED: the imports that wait for the operator to keep them or take them back out. */
    @GetMapping("/inputs/pending")
    public ResponseEntity<?> pendingImports() {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        return ResponseEntity.ok(projectInputService.pending());
    }

    /** T4-ED: a pending import kept (cancelling one is {@code POST /inputs/{id}/cancel}). */
    @PostMapping("/inputs/{id}/keep")
    public ResponseEntity<?> keepImport(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(autobuilderService.keepInput(projectInputService, id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-ED: where the input under way stands -- its step, and how far through the slow ones; 204 when none is. */
    @GetMapping("/inputs/progress")
    public ResponseEntity<?> inputProgress() {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        return projectInputService.progress().<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** T4-ED: the ways an open conflict can be resolved, each with what it changes -- the model's advice, nothing decided. */
    @GetMapping("/inputs/conflicts/{id}/options")
    public ResponseEntity<?> conflictOptions(@PathVariable String id) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(projectInputService.options(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-EY step 2: the import's decisions checked against each other and against the project's -- before keep, a
     * warning the operator may skip. A POST: it asks the model once per pair.
     */
    @PostMapping("/inputs/{id}/contradictions")
    public ResponseEntity<?> contradictions(@PathVariable String id) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        return ResponseEntity.ok(projectInputService.contradictions(id));
    }

    /** T4-EY step 2, Edit: a decision of a pending import opened again; the ledger keeps it as history. */
    @PostMapping("/inputs/conflicts/{id}/reopen")
    public ResponseEntity<?> reopenConflict(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(autobuilderService.reopenConflict(projectInputService, id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EG: a pending import cancelled; it leaves nothing, and the ledger keeps the record. A kept one is refused. */
    @PostMapping("/inputs/{id}/cancel")
    public ResponseEntity<?> cancelInput(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(autobuilderService.cancelInput(projectInputService, id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EC slice 5: what waits for a decision. */
    @GetMapping("/inputs/conflicts")
    public ResponseEntity<?> openConflicts() {
        if (goalPlannerServiceForGoal == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        return ResponseEntity.ok(goalPlannerServiceForGoal.purpose().openConflicts());
    }

    @PostMapping("/inputs/conflicts/{id}")
    public ResponseEntity<?> decideConflict(@PathVariable String id, @RequestBody ConflictDecision d) {
        if (projectInputService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "inputs are not enabled in this context"));
        try {
            return ResponseEntity.ok(autobuilderService.decideConflict(projectInputService, id, d.decision(),
                    d.by() == null ? "operator" : d.by(), d.resolution(), d.suggested(), d.base()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** One parent of a merge: its label, the run that grew it, and its target directory as that run left it. */
    public record MergeParent(String label, String runId, String dir) {
    }

    /** T4-EC stage 3: matching two projects; optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.merge.ProjectMatchService projectMatchService;

    /** Two projects to match, and where the match list is written. */
    public record MatchRequest(MergeParent first, MergeParent second, String out) {
    }

    /**
     * T4-EC stage 3: what in two projects denotes the same thing -- structure first, a model for the pairs structure leaves
     * open, each with a proposed decision (unify, adapt one, keep both) and who gave it. Writes MATCHES.json and
     * MATCHES.tsv under {@code out}; changes neither project.
     */
    @PostMapping("/match-projects")
    public ResponseEntity<?> matchProjects(@RequestBody MatchRequest request) {
        if (projectMatchService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "matching is not enabled in this context"));
        try {
            return ResponseEntity.ok(projectMatchService.match(parent(request.first()), parent(request.second()),
                    request.out() == null ? null : java.nio.file.Path.of(request.out())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EC stage 4: merge sessions -- the graph an operator merges on; optional. */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.walpro.autobuilder.core.merge.session.MergeSessionService mergeSessionService;

    /** A new merge session over two projects, the stage-3 match list optional (its pairs become proposed links). */
    public record SessionRequest(String id, MergeParent first, MergeParent second, String matches) {
    }

    @PostMapping("/merge-sessions")
    public ResponseEntity<?> createMergeSession(@RequestBody SessionRequest request) {
        if (mergeSessionService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "merge sessions are not enabled in this context"));
        try {
            return ResponseEntity.ok(mergeSessionService.create(request.id(), parent(request.first()), parent(request.second()),
                    request.matches() == null ? null : java.nio.file.Path.of(request.matches())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/merge-sessions/{id}")
    public ResponseEntity<?> mergeSession(@PathVariable String id) {
        if (mergeSessionService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "merge sessions are not enabled in this context"));
        try {
            return ResponseEntity.ok(mergeSessionService.graph(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * One act on a session: {@code {"op": "addEdge|removeEdge|setMeta|addSuper|removeSuper|addNode", "by": "operator",
     * "args": {...}}}. Refused with the reason when it does not fit the session as it stands.
     */
    @PostMapping("/merge-sessions/{id}/edits")
    public ResponseEntity<?> editMergeSession(@PathVariable String id,
                                              @RequestBody com.walpro.autobuilder.core.merge.session.MergeSession.Edit edit) {
        if (mergeSessionService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "merge sessions are not enabled in this context"));
        try {
            return ResponseEntity.ok(mergeSessionService.apply(id, edit));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EC slice 3: a prompt operation on a selection of a session. */
    public record RefineRequest(java.util.List<String> selection, String prompt) {
    }

    /** The model proposes one super node over the selection, recorded at once by "model", marked proposed. */
    @PostMapping("/merge-sessions/{id}/refine")
    public ResponseEntity<?> refineMergeSession(@PathVariable String id, @RequestBody RefineRequest request) {
        if (mergeSessionService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "merge sessions are not enabled in this context"));
        try {
            return ResponseEntity.ok(mergeSessionService.refine(id, request.selection(), request.prompt()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(503).body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EC slice 4: the bridge -- a confirmed session and an integration goal become a child to run the loop on. */
    public record IntegrateRequest(MergeParent into, MergeParent brought, String goal,
                                   java.util.List<String> obligations, String child) {
    }

    @PostMapping("/merge-sessions/{id}/integrate")
    public ResponseEntity<?> integrateMergeSession(@PathVariable String id, @RequestBody IntegrateRequest request) {
        if (mergeSessionService == null) return ResponseEntity.status(503).body(Map.of("ok", false, "message", "merge sessions are not enabled in this context"));
        try {
            return ResponseEntity.ok(mergeSessionService.integrate(id, parent(request.into()), parent(request.brought()),
                    request.goal(), request.obligations(), java.nio.file.Path.of(request.child())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (java.io.IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    private static com.walpro.autobuilder.core.merge.ProjectMerge.Parent parent(MergeParent p) {
        if (p == null || p.label() == null || p.runId() == null || p.dir() == null) {
            throw new IllegalArgumentException("each parent needs a label, a runId and a dir");
        }
        return new com.walpro.autobuilder.core.merge.ProjectMerge.Parent(p.label(), p.runId(), java.nio.file.Path.of(p.dir()));
    }

    /**
     * Injects a permanent SYSTEM_PAUSED signal so the scheduler halts after the current cycle
     * (or immediately if no cycle is running). Use {@code /resume} to clear it.
     */
    @PostMapping("/pause")
    public ResponseEntity<Map<String, Object>> pause() {
        boolean now = autobuilderService.pause("user-pause");
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", now
                ? "Paused: the loop halts before its next cycle."
                : "A cycle is running; the loop pauses when it ends."));
    }

    /**
     * Clears SYSTEM_PAUSED + GOAL_EXHAUSTED so the scheduler resumes on the next tick.
     * Use after manually reactivating goals (or adding new ACTIVE work) when the loop has
     * halted because the previous run ran out of active subgoals. Safe to call when the
     * system is already running.
     */
    @PostMapping("/resume")
    public ResponseEntity<Map<String, Object>> resume() {
        boolean now = autobuilderService.clearHaltSignals();
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", now
                ? "Halt signals cleared."
                : "A cycle is running; the halt signals are cleared when it ends."));
    }

    /**
     * T4-DQ: the points this run can be returned to, newest first.
     *
     * <p>Only points that can actually be restored are listed — a checkpoint whose tree snapshot
     * has been cleared, or that was incomplete when taken, is not offered, because offering it
     * would be offering a restore that silently restores less than it claims.
     */
    @GetMapping("/checkpoints")
    public ResponseEntity<Map<String, Object>> checkpoints() {
        if (rewindService == null) {
            return ResponseEntity.ok(Map.of("ok", false, "message", "Checkpointing is not enabled."));
        }
        // The loop's position: after a rewind it is NOT the newest point, and this is the only
        // place that says so. Empty on a fresh JVM until its first checkpoint; the UI then treats
        // the newest point as the position, which is right in that case.
        var position = checkpointService != null
                ? checkpointService.position() : java.util.Optional.<com.walpro.autobuilder.core.checkpoint.CheckpointService.Position>empty();
        String hereCycle = position.map(com.walpro.autobuilder.core.checkpoint.CheckpointService.Position::cycleId).orElse(null);
        List<Map<String, Object>> points = new java.util.ArrayList<>();
        for (var record : rewindService.available()) {
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("cycleId", record.cycleId());
            row.put("at", String.valueOf(record.at()));
            row.put("merged", record.merged());
            row.put("currentSubGoalId", record.currentSubGoalId());
            row.put("goalTransitionSeq", record.goalTransitionSeq());
            row.put("holders", record.holders().size());
            // T4-DQ: which run and lineage the point belongs to. Checkpoints are run-scoped and
            // cleared on reset and on resume, so today this is one run — but the grouping is a
            // fact about the data rather than a guess, and it stops the UI implying otherwise.
            row.put("runId", record.runId());
            row.put("lineageId", record.lineageId());
            row.put("verified", record.fingerprint() != null);
            // Whether the point belongs to the run now in progress, so the UI can mark the ones
            // that will restore from an archived tree rather than from this run's own snapshot.
            row.put("current", java.util.Objects.equals(record.runId(), runIdentityService.runId()));
            // Whether it predates a reset. Returning to such a point adopts work from a lineage the
            // loop no longer continues, which is a bigger step than crossing a run boundary and so
            // is named separately rather than folded into "earlier run".
            row.put("sameLineage",
                    java.util.Objects.equals(record.lineageId(), runIdentityService.lineageId()));
            // The point the loop's state currently corresponds to — where "continue" continues from.
            row.put("here", record.cycleId().equals(hereCycle));
            // Restorable and continuable are different facts. A point whose root goal was already
            // settled restores perfectly and then halts on the next cycle, so it is shown with what
            // it will do rather than hidden — a person may deliberately want the finished state.
            if (checkpointService != null) {
                row.put("continuable", checkpointService.canContinueFrom(record));
                row.put("rootGoalStatus", checkpointService.rootGoalStatusAt(record)
                        .map(Enum::name).orElse(null));
                // Whether the point carries the cycle context it was taken with. Without it the
                // rewind settles from the current context, so streaks and relayed observations
                // describe the path being backed out of rather than the one being returned to.
                row.put("carriedContext", checkpointService.hasCarriedContext(record));
            }
            points.add(row);
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("ok", true);
        body.put("count", points.size());
        body.put("checkpoints", points);
        position.ifPresent(pos -> {
            Map<String, Object> at = new java.util.LinkedHashMap<>();
            at.put("cycleId", pos.cycleId());
            at.put("since", String.valueOf(pos.since()));
            at.put("rewound", pos.rewound());
            at.put("fromCycleId", pos.fromCycleId());
            body.put("position", at);
        });
        return ResponseEntity.ok(body);
    }

    /**
     * T4-DQ: return the loop to an earlier point — the operator's hand on the same capability the
     * rewind policy uses on its own.
     *
     * <p>{@code toCycle} names a checkpoint; {@code back} counts backwards from the newest instead
     * ({@code back=2} is two points before the latest). {@code cacheMode} is FAITHFUL (the
     * resolution cache comes back with the state) or FRESH (it is cleared) — running the same
     * rewind both ways is how we find out whether that cache is decision-bearing at all.
     *
     * <p><b>Serialised against the control loop.</b> A rewind replaces {@code output/} and rewrites
     * goal state, so a cycle running underneath it would be working on a tree changing beneath it.
     * It runs under the same lock a cycle takes rather than asking the operator to pause first:
     * "paused" and "not currently cycling" are different states, and with the scheduler disabled
     * the loop is the second without ever being the first.
     */
    @PostMapping("/rewind")
    public ResponseEntity<Map<String, Object>> rewind(
            @RequestParam(required = false) String toCycle,
            @RequestParam(required = false, defaultValue = "0") int back,
            @RequestParam(required = false, defaultValue = "FAITHFUL") String cacheMode) {
        if (rewindService == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "Checkpointing is not enabled."));
        }
        var available = rewindService.available();
        if (available.isEmpty()) {
            return ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "No restorable checkpoint on disk."));
        }
        String target = toCycle;
        if (target == null || target.isBlank()) {
            int index = Math.max(0, back);
            if (index >= available.size()) {
                return ResponseEntity.badRequest().body(Map.of("ok", false, "message",
                        "Only " + available.size() + " restorable point(s); cannot go back " + index + "."));
            }
            target = available.get(index).cycleId();
        }
        com.walpro.autobuilder.core.checkpoint.CacheMode mode;
        try {
            mode = com.walpro.autobuilder.core.checkpoint.CacheMode.valueOf(cacheMode.toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "cacheMode must be FAITHFUL or FRESH."));
        }

        // Through the service, not straight to the RewindService: the restore is only half of a
        // rewind. The carried cycle context has to be settled too, or the next tick re-processes
        // the result of the cycle that was just backed out of and pauses the loop again.
        // T4-EL: a cycle in progress no longer refuses the request -- it is queued and performed at
        // the next cycle boundary, which the rewind_performed event then reports.
        var request = autobuilderService.requestOperatorRewind(target, mode);
        if (request.queued()) {
            return ResponseEntity.accepted().body(Map.of("ok", true, "queued", true, "toCycleId", target,
                    "message", "A cycle is running; the rewind to " + target
                            + " is queued and happens when it ends."));
        }
        if (request.result() == null) {
            return ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "Checkpointing is not enabled."));
        }
        var result = request.result();
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("ok", result.performed());
        body.put("toCycleId", result.toCycleId());
        body.put("cacheMode", cacheMode.toUpperCase(java.util.Locale.ROOT));
        body.put("carriedContext", result.carriedContextSource());
        if (!result.performed()) {
            body.put("refusedBecause", result.refusedBecause());
            return ResponseEntity.badRequest().body(body);
        }
        body.put("holdersRestored", result.holdersRestored());
        body.put("holdersReset", result.holdersReset());
        body.put("goalStatusesRestored", result.goalStatusesRestored());
        body.put("goalsRewoundOut", result.goalsRewoundOut());
        body.put("goalTransitionsUndone", result.goalTransitionsUndone());
        // Never hidden: a rewind that restored less than it claims must say so here.
        body.put("clean", result.clean());
        body.put("failures", result.failures());
        // Which state the loop is left in, so the caller does not have to guess whether to resume.
        boolean paused = autobuilderService.userPaused();
        body.put("paused", paused);
        body.put("message", "Returned to " + result.toCycleId() + (paused
                ? ". The loop stays paused because you paused it; POST /autobuilder/resume to continue from there."
                : ". The loop continues from there on its next tick."));
        return ResponseEntity.ok(body);
    }

    /**
     * Injects or overwrites a named signal with the given strength and decayPerCycle.
     * Accepts a JSON body: {@code { "strength": 1.0, "decayPerCycle": 0.1 }}.
     * {@code decayPerCycle} is optional and defaults to 0.1.
     */
    @PutMapping("/signals/{name}")
    public ResponseEntity<Map<String, Object>> upsertSignal(
            @PathVariable String name,
            @RequestBody Map<String, Object> body) {
        SignalType type;
        try {
            type = SignalType.of(name);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "Invalid signal name: " + name));
        }
        double strength = body.containsKey("strength")
                ? ((Number) body.get("strength")).doubleValue()
                : 1.0;
        double decayPerCycle = body.containsKey("decayPerCycle")
                ? ((Number) body.get("decayPerCycle")).doubleValue()
                : 0.1;
        strength = Math.max(0.0, Math.min(com.walpro.autobuilder.core.lifecycle.ChannelRequest.MAX_URGENCY, strength));
        // T4-BZ-3 (Q-d): the name resolves by family — REQUEST kinds (and unknown names, which
        // read as requests: operator poke = ask) enqueue on the channel with strength as
        // urgency and the decay-implied lifetime as the validity horizon; the other families
        // still write the stored map until their migration slice.
        com.walpro.autobuilder.core.lifecycle.SignalReadout.Family family =
                com.walpro.autobuilder.core.lifecycle.SignalReadout.familyOf(type);
        boolean now;
        if (family == com.walpro.autobuilder.core.lifecycle.SignalReadout.Family.REQUEST) {
            now = autobuilderService.injectRequest(com.walpro.autobuilder.core.lifecycle.ChannelRequest.of(
                    type, strength, "user-edit",
                    com.walpro.autobuilder.core.lifecycle.ChannelRequest.horizonFromDecay(strength, decayPerCycle)));
        } else if (family == com.walpro.autobuilder.core.lifecycle.SignalReadout.Family.WINDOW) {
            // T4-BZ-4 (Q-d): ROLE_* names grant/refresh the participation window; strength 0
            // is an explicit revocation (pause-and-poke keeps its full vocabulary).
            String role = com.walpro.autobuilder.core.lifecycle.BasicSignals.roleNameFor(type);
            if (strength <= 0.0) {
                now = autobuilderService.removeSignal(type);
            } else {
                now = autobuilderService.injectWindow(com.walpro.autobuilder.core.lifecycle.ParticipationWindow.of(
                        role, strength, decayPerCycle, "user-edit"));
            }
        } else if (family == com.walpro.autobuilder.core.lifecycle.SignalReadout.Family.TOGGLE) {
            // T4-BZ-5 (Q-d): toggles are set/cleared, not stored — SYSTEM_PAUSED records a
            // reason, the operator switches flip their booleans; strength 0 clears.
            if (com.walpro.autobuilder.core.lifecycle.BasicSignals.SYSTEM_PAUSED.equals(type)) {
                now = strength <= 0.0 ? autobuilderService.removeSignal(type) : autobuilderService.pause("user-edit");
            } else {
                now = autobuilderService.setOperatorSwitch(type, strength > 0.0);
            }
        } else {
            // T4-BZ-5 (Q-d): a computed fact cannot be injected — the operator pokes the
            // underlying state instead (build outcome, scope-guard result, goal tree, ...).
            return ResponseEntity.badRequest().body(Map.of("ok", false,
                    "message", "Signal " + type.name() + " is a DERIVED fact — computed from context state, not injectable."));
        }
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", "Signal " + type.name() + " set to "
                + strength + (now ? "." : " when the running cycle ends.")));
    }

    /**
     * Removes a named signal from the current cycle context.
     */
    @DeleteMapping("/signals/{name}")
    public ResponseEntity<Map<String, Object>> deleteSignal(@PathVariable String name) {
        SignalType type;
        try {
            type = SignalType.of(name);
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "Invalid signal name: " + name));
        }
        boolean now = autobuilderService.removeSignal(type);
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", "Signal " + type.name()
                + (now ? " removed." : " removed when the running cycle ends.")));
    }

    /**
     * T4-ML: a command refused because the cycle under way did not end in time -- nothing was applied, and nothing will
     * be later. The same shape as every other refusal here.
     */
    @org.springframework.web.bind.annotation.ExceptionHandler(AutobuilderService.CycleStillRunning.class)
    public ResponseEntity<Map<String, Object>> cycleStillRunning(AutobuilderService.CycleStillRunning e) {
        return ResponseEntity.status(409).body(Map.of("ok", false, "message", e.getMessage()));
    }
}
