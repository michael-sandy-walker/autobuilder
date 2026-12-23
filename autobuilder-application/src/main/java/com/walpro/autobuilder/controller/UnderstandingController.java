package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.coldread.UnderstandingService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

/** What a project the loop did not build is and can do. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class UnderstandingController {

    private final UnderstandingService understanding;

    /** A tree to reverse-engineer; the work (copies, variants, the account) goes under {@code work}, else beside the project. */
    public record ReverseEngineering(String dir, String work) {
    }

    /**
     * What is in the tree this loop is pointed at, read as if it had never seen it.
     *
     * <p>Answers the question a person asks before pointing the loop at someone else's code: what
     * does it think this project even is? Deterministic and read-only, so it can be run against a
     * tree without changing anything in it.
     */
    @GetMapping(value = "/cold-read", produces = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<String> coldRead(
            @RequestParam(name = "runTests", required = false, defaultValue = "false") boolean runTests) {
        return ResponseEntity.ok(understanding.coldRead(runTests));
    }

    /**
     * T4-EK slice (a): what a tree the loop did not build can be shown to do -- capabilities, and claims kept only when
     * the running tree bears them out and the tree without their capability does not. Reads a copy; slow (one build and
     * start per capability).
     */
    @PostMapping("/reverse-engineering")
    public ResponseEntity<?> reverseEngineer(@RequestBody ReverseEngineering r) {
        if (r.dir() == null) return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "reverse engineering needs a dir"));
        try {
            return ResponseEntity.ok(understanding.reverseEngineer(Path.of(r.dir()),
                    r.work() == null ? null : Path.of(r.work())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** T4-EK: reverse engineering of this run's own project, as a job; 409 while one runs. Follow it with GET. */
    @PostMapping("/reverse-engineering/job")
    public ResponseEntity<?> startReverseEngineering() {
        if (!understanding.startReverseEngineering()) return ResponseEntity.status(409).body(Map.of("ok", false, "message", "reverse engineering is already running"));
        return ResponseEntity.accepted().body(understanding.reverseEngineeringState());
    }

    @GetMapping("/reverse-engineering/job")
    public ResponseEntity<?> reverseEngineeringState() {
        return ResponseEntity.ok(understanding.reverseEngineeringState());
    }

    /**
     * T4-EK slice (b): the seed the operator confirmed (text, as edited) made into this project's purpose and goal tree;
     * the waiting run is released and closes the root through its own closure edge.
     */
    @PostMapping(value = "/reverse-engineering/confirm", consumes = MediaType.TEXT_PLAIN_VALUE)
    public ResponseEntity<?> confirmReverseEngineering(@RequestBody String seed) {
        try {
            // A confirmation takes minutes (every kept check is run once more; lines of the operator's own are checked
            // against the code first), so the answer is "accepted" and the job says where it is.
            var made = understanding.confirm(seed == null ? "" : seed);
            if (made == null) return ResponseEntity.accepted().body(Map.of("checking", true));
            return ResponseEntity.ok(made);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }
}
