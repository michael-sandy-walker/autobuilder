package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.checkpoint.CacheMode;
import com.walpro.autobuilder.core.checkpoint.RestorePoints;
import com.walpro.autobuilder.core.service.RunCoordinator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/** The points the run can go back to, and going back to one. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class RecoveryController {

    private final RestorePoints points;
    private final RunCoordinator run;

    /**
     * T4-DQ: the points this run can be returned to, newest first.
     *
     * <p>Only points that can actually be restored are listed — a checkpoint whose tree snapshot
     * has been cleared, or that was incomplete when taken, is not offered, because offering it
     * would be offering a restore that silently restores less than it claims.
     */
    @GetMapping("/checkpoints")
    public ResponseEntity<Map<String, Object>> checkpoints() {
        return ResponseEntity.ok(points.readout());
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
        var available = points.available();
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
        CacheMode mode;
        try {
            mode = CacheMode.valueOf(cacheMode.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest()
                    .body(Map.of("ok", false, "message", "cacheMode must be FAITHFUL or FRESH."));
        }

        // Through the service, not straight to the RewindService: the restore is only half of a
        // rewind. The carried cycle context has to be settled too, or the next tick re-processes
        // the result of the cycle that was just backed out of and pauses the loop again.
        // T4-EL: a cycle in progress no longer refuses the request -- it is queued and performed at
        // the next cycle boundary, which the rewind_performed event then reports.
        var request = run.requestOperatorRewind(target, mode);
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
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", result.performed());
        body.put("toCycleId", result.toCycleId());
        body.put("cacheMode", cacheMode.toUpperCase(Locale.ROOT));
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
        boolean paused = run.userPaused();
        body.put("paused", paused);
        body.put("message", "Returned to " + result.toCycleId() + (paused
                ? ". The loop stays paused because you paused it; POST /autobuilder/resume to continue from there."
                : ". The loop continues from there on its next tick."));
        return ResponseEntity.ok(body);
    }
}
