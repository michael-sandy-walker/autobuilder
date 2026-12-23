package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.client.LlmUsageTracker;
import com.walpro.autobuilder.core.service.RunReadout;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** What the run and its project look like now. Reads only. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class StatusController {

    private final RunReadout readout;

    /**
     * Returns the last known Autobuilder state (bootstrap or cycle).
     */
    @GetMapping("/status")
    public ResponseEntity<AutobuilderStatusResponse> status() {
        return ResponseEntity.ok(AutobuilderStatusResponse.of(readout.status()));
    }

    /**
     * T4-DP slice 4: everything the chooser needs, as JSON — what is startable, what this run is
     * pointed at, and whether it is holding.
     */
    @GetMapping("/start-state")
    public ResponseEntity<Map<String, Object>> startState() {
        return ResponseEntity.ok(readout.startState());
    }

    /**
     * The targets available to start, with what each one carries and the modes it supports.
     *
     * <p>The question that comes before choosing a start mode: what is there to start? A target
     * carrying a specification can be begun fresh, one carrying a lineage can be continued, and
     * someone else's code can only be adopted.
     */
    @GetMapping(value = "/targets", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> targets() {
        return ResponseEntity.ok(readout.targets());
    }

    /**
     * T5-R: session LLM token usage — cumulative totals plus a per-role breakdown. Tokens, not
     * dollars: the target runs a local model (project_local_first_constraint), so tokens are the
     * honest cost unit. {@code callsWithUsage} vs {@code calls} shows how many responses actually
     * carried a usage block (a provider that omits it lowers the ratio).
     */
    @GetMapping("/usage")
    public ResponseEntity<LlmUsageTracker.Snapshot> usage() {
        return ResponseEntity.ok(readout.usage());
    }

    /** T4-ED: the running loop at a glance -- counts, what it works on, its latest events, the refusal that recurs most. */
    @GetMapping("/live")
    public ResponseEntity<?> live() {
        return ResponseEntity.ok(readout.live());
    }

    /** T4-ED: notable events before {@code before} (newest first), read back from the run's behaviour log. */
    @GetMapping("/live/events")
    public ResponseEntity<?> liveEvents(@RequestParam String before, @RequestParam(defaultValue = "50") int limit) {
        Instant at;
        try {
            at = Instant.parse(before);
        } catch (DateTimeParseException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "before is an instant, e.g. 2026-11-03T20:00:00Z"));
        }
        return ResponseEntity.ok(readout.eventsBefore(at, Math.max(1, Math.min(limit, 200))));
    }
}
