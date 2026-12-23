package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.init.StartMode;
import com.walpro.autobuilder.core.service.RunCoordinator;
import com.walpro.autobuilder.core.service.RunReadout;
import com.walpro.autobuilder.goal.CoverageReviewResult;
import com.walpro.autobuilder.run.BasicSignals;
import com.walpro.autobuilder.run.ChannelRequest;
import com.walpro.autobuilder.run.ParticipationWindow;
import com.walpro.autobuilder.run.SignalReadout;
import com.walpro.autobuilder.run.SignalType;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** The run as the operator drives it: starting it, its goal, cycles on demand, pause and resume, the signals. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class RunController {

    private final RunCoordinator run;
    private final RunReadout readout;

    /**
     * T4-DP slice 4: release a held run and start it in the chosen mode.
     *
     * <p>Only a held run can be released. A start mode is chosen once, so a run that is already
     * going says so rather than half-applying a second one.
     */
    @PostMapping("/start")
    public ResponseEntity<Map<String, Object>> start(@RequestParam String mode) {
        StartMode requested;
        try {
            requested = StartMode
                    .valueOf(mode.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false,
                    "message", "mode must be one of "
                            + Arrays.toString(StartMode.values())));
        }
        try {
            var decision = run.startNow(requested);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", decision.allowed());
            body.put("mode", decision.mode().name());
            body.put("situation", decision.situation().name());
            body.put("message", decision.explanation());
            return decision.allowed() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false,
                    "message", "the start failed part-way: " + e.getMessage()));
        }
    }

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
    @PostMapping(value = "/goal", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<Map<String, Object>> setGoal(@RequestBody String goalText) {
        String text = goalText == null ? "" : goalText.strip();
        if (text.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("ok", false,
                    "message", "The goal text is empty."));
        }
        try {
            String goalId = run.setRootGoal(goalText);
            return ResponseEntity.ok(Map.of("ok", true, "goalId", goalId,
                    "message", "Root goal set and written to bootstrap/seed.txt. The loop picks it up on "
                            + "its next cycle."));
        } catch (RunCoordinator.BeingReverseEngineered e) {
            return ResponseEntity.status(409).body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * Triggers a bootstrap pass (respecting existing reset / bootstrap logic)
     * and returns the resulting status.
     */
    @PostMapping("/bootstrap")
    public ResponseEntity<AutobuilderStatusResponse> bootstrap() {
        run.bootstrapOnce();
        return ResponseEntity.ok(AutobuilderStatusResponse.of(readout.status()));
    }

    /**
     * Runs a single Autobuilder cycle on demand and returns the new status.
     */
    @PostMapping("/cycle")
    public ResponseEntity<AutobuilderStatusResponse> runSingleCycle() {
        run.requestedCycle();
        return ResponseEntity.ok(AutobuilderStatusResponse.of(readout.status()));
    }

    @PostMapping("/evolve")
    public ResponseEntity<String> evolveProjectManually() {
        return ResponseEntity.ok(run.requestedCycle()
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
        run.forceReset();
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
        CoverageReviewResult result = run.triggerCoverageReview();
        return ResponseEntity.ok(Map.of(
                "gapsFound", !result.injected().isEmpty(),
                "injectedCount", result.injected().size(),
                "droppedCount", result.dropped(),
                "injectedFeatures", result.injected()
        ));
    }

    /**
     * Injects a permanent SYSTEM_PAUSED signal so the scheduler halts after the current cycle
     * (or immediately if no cycle is running). Use {@code /resume} to clear it.
     */
    @PostMapping("/pause")
    public ResponseEntity<Map<String, Object>> pause() {
        boolean now = run.pause("user-pause");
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
        boolean now = run.clearHaltSignals();
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", now
                ? "Halt signals cleared."
                : "A cycle is running; the halt signals are cleared when it ends."));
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
        strength = Math.max(0.0, Math.min(ChannelRequest.MAX_URGENCY, strength));
        // T4-BZ-3 (Q-d): the name resolves by family — REQUEST kinds (and unknown names, which
        // read as requests: operator poke = ask) enqueue on the channel with strength as
        // urgency and the decay-implied lifetime as the validity horizon; the other families
        // still write the stored map until their migration slice.
        SignalReadout.Family family =
                SignalReadout.familyOf(type);
        boolean now;
        if (family == SignalReadout.Family.REQUEST) {
            now = run.injectRequest(ChannelRequest.of(
                    type, strength, "user-edit",
                    ChannelRequest.horizonFromDecay(strength, decayPerCycle)));
        } else if (family == SignalReadout.Family.WINDOW) {
            // T4-BZ-4 (Q-d): ROLE_* names grant/refresh the participation window; strength 0
            // is an explicit revocation (pause-and-poke keeps its full vocabulary).
            String role = BasicSignals.roleNameFor(type);
            if (strength <= 0.0) {
                now = run.removeSignal(type);
            } else {
                now = run.injectWindow(ParticipationWindow.of(
                        role, strength, decayPerCycle, "user-edit"));
            }
        } else if (family == SignalReadout.Family.TOGGLE) {
            // T4-BZ-5 (Q-d): toggles are set/cleared, not stored — SYSTEM_PAUSED records a
            // reason, the operator switches flip their booleans; strength 0 clears.
            if (BasicSignals.SYSTEM_PAUSED.equals(type)) {
                now = strength <= 0.0 ? run.removeSignal(type) : run.pause("user-edit");
            } else {
                now = run.setOperatorSwitch(type, strength > 0.0);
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
        boolean now = run.removeSignal(type);
        return ResponseEntity.ok(Map.of("ok", true, "appliedNow", now, "message", "Signal " + type.name()
                + (now ? " removed." : " removed when the running cycle ends.")));
    }
}
