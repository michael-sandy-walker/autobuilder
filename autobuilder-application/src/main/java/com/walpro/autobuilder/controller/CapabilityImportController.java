package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.merge.CapabilityCut;
import com.walpro.autobuilder.core.merge.CapabilityImportService;
import com.walpro.autobuilder.core.service.InputService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Taking chosen capabilities from another project's code. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class CapabilityImportController {

    private final CapabilityImportService imports;
    private final InputService inputs;

    /** A source to take capabilities from: its label, the run that grew it (or none), its directory. */
    public record CapabilitySource(String label, String runId, String dir, String addedBy) {
    }

    /** One choice: the capability, {@code leave_out} / {@code code} / {@code adapt} / {@code idea}, what it is for here. */
    public record CapabilityChoice(String capability, String mode, String description, boolean reference) {
    }

    /** T4-EI: what a source can do, found by a model probing it; nothing in the project changes. Slow. */
    @PostMapping("/capability-imports")
    public ResponseEntity<?> discoverCapabilities(@RequestBody CapabilitySource r) {
        if (r.label() == null || r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "a capability import needs a label and a dir"));
        try {
            return ResponseEntity.ok(imports.discover(r.label(), r.runId(), Path.of(r.dir()),
                    r.addedBy() == null ? "operator" : r.addedBy()));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/capability-imports")
    public ResponseEntity<?> openCapabilityImports() {
        try {
            return ResponseEntity.ok(imports.open());
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/capability-imports/{id}")
    public ResponseEntity<?> capabilityImport(@PathVariable String id) {
        try {
            return ResponseEntity.ok(imports.get(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EI: the operator's choices; the answer previews what they bring in and what keeps them from being met. */
    @PostMapping("/capability-imports/{id}/choices")
    public ResponseEntity<?> chooseCapabilities(@PathVariable String id, @RequestBody List<CapabilityChoice> choices) {
        try {
            List<CapabilityCut.Choice> made = choices.stream()
                    .map(c -> new CapabilityCut.Choice(c.capability(),
                            CapabilityCut.Mode.of(c.mode()), c.description(), c.reference()))
                    .toList();
            return ResponseEntity.ok(imports.choose(id, made));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-EI: the chosen capabilities brought in -- the narrowed input through the ordinary import, which then waits
     * pending like any other (conflicts, keep, cancel).
     */
    @PostMapping("/capability-imports/{id}/import")
    public ResponseEntity<?> importCapabilities(@PathVariable String id) {
        try {
            return ResponseEntity.ok(inputs.bringCapabilities(id));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EI: a capability import dropped before its import; the project was never touched. */
    @PostMapping("/capability-imports/{id}/cancel")
    public ResponseEntity<?> cancelCapabilityImport(@PathVariable String id) {
        try {
            return ResponseEntity.ok(imports.cancel(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }
}
