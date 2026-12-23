package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.merge.ProjectInputService;
import com.walpro.autobuilder.core.service.InputService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** The project's inputs after its first: projects brought in, inputs stated in words, their conflicts. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class InputController {

    private final InputService inputs;

    /**
     * A project to bring in: its label, the run that grew it (or none, for a third party's), its directory, what it is
     * for. T4-EG: every import lands pending; {@code POST /inputs/{id}/keep} makes it part of the project.
     */
    public record InputRequest(String label, String runId, String dir, String intent, String addedBy, boolean runs) {
    }

    /**
     * T4-EC slice 5: how a held conflict is decided: for {@code input}, for {@code receiving}, or (T4-ED) {@code own}
     * with the operator's {@code resolution} -- and by whom. T4-EY: {@code suggested} -- the decision is the model's
     * suggestion or option taken unedited; null = not said.
     */
    public record ConflictDecision(String decision, String by, String resolution, Boolean suggested, String base) {
    }

    /**
     * T4-EC slice 4: one project brought into the project this application is working on -- code, goal tree, criteria
     * and graph as one operation, between cycles. Further input does not start over: the work goes on from the new state.
     */
    @PostMapping("/inputs")
    public ResponseEntity<?> bringInput(@RequestBody InputRequest r) {
        if (r.label() == null || r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "an input needs a label and a dir"));
        try {
            return ResponseEntity.ok(inputs.bringInput(new ProjectInputService.Request(
                    r.label(), r.runId(), Path.of(r.dir()), r.intent(), r.addedBy() == null ? "operator" : r.addedBy(), r.runs())));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-ES: the project's next input in words -- what it should also do, one statement a line. Each line is first
     * checked against the code; what the project already does lands finished with its checks, the rest as open work
     * under the reopened root. Slow (the project is exercised); lands at once.
     */
    @PostMapping(value = "/inputs/words", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<?> takeStatedInput(@RequestBody String text, @RequestParam(required = false) String by) {
        try {
            return ResponseEntity.ok(inputs.takeStatedInput(text, by));
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-ED: every project brought in and not taken back out, kept or pending. */
    @GetMapping("/inputs/imports")
    public ResponseEntity<?> imports() {
        return ResponseEntity.ok(inputs.imports());
    }

    /** T4-ED: the imports that wait for the operator to keep them or take them back out. */
    @GetMapping("/inputs/pending")
    public ResponseEntity<?> pendingImports() {
        return ResponseEntity.ok(inputs.pending());
    }

    /** T4-ED: where the input under way stands -- its step, and how far through the slow ones; 204 when none is. */
    @GetMapping("/inputs/progress")
    public ResponseEntity<?> inputProgress() {
        return inputs.progress().<ResponseEntity<?>>map(ResponseEntity::ok).orElseGet(() -> ResponseEntity.noContent().build());
    }

    /** T4-ED: a pending import kept (cancelling one is {@code POST /inputs/{id}/cancel}). */
    @PostMapping("/inputs/{id}/keep")
    public ResponseEntity<?> keepImport(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        try {
            return ResponseEntity.ok(inputs.keepInput(id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EG: a pending import cancelled; it leaves nothing, and the ledger keeps the record. A kept one is refused. */
    @PostMapping("/inputs/{id}/cancel")
    public ResponseEntity<?> cancelInput(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        try {
            return ResponseEntity.ok(inputs.cancelInput(id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * T4-EY step 2: the import's decisions checked against each other and against the project's -- before keep, a
     * warning the operator may skip. A POST: it asks the model once per pair.
     */
    @PostMapping("/inputs/{id}/contradictions")
    public ResponseEntity<?> contradictions(@PathVariable String id) {
        return ResponseEntity.ok(inputs.contradictions(id));
    }

    /** T4-EC slice 5: what waits for a decision. */
    @GetMapping("/inputs/conflicts")
    public ResponseEntity<?> openConflicts() {
        return ResponseEntity.ok(inputs.openConflicts());
    }

    /** T4-ED: the ways an open conflict can be resolved, each with what it changes -- the model's advice, nothing decided. */
    @GetMapping("/inputs/conflicts/{id}/options")
    public ResponseEntity<?> conflictOptions(@PathVariable String id) {
        try {
            return ResponseEntity.ok(inputs.options(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/inputs/conflicts/{id}")
    public ResponseEntity<?> decideConflict(@PathVariable String id, @RequestBody ConflictDecision d) {
        try {
            return ResponseEntity.ok(inputs.decideConflict(id, d.decision(),
                    d.by() == null ? "operator" : d.by(), d.resolution(), d.suggested(), d.base()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EY step 2, Edit: a decision of a pending import opened again; the ledger keeps it as history. */
    @PostMapping("/inputs/conflicts/{id}/reopen")
    public ResponseEntity<?> reopenConflict(@PathVariable String id, @RequestParam(defaultValue = "operator") String by) {
        try {
            return ResponseEntity.ok(inputs.reopenConflict(id, by));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }
}
