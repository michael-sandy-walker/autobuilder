package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.merge.ProjectMatchService;
import com.walpro.autobuilder.core.merge.ProjectMerge;
import com.walpro.autobuilder.core.merge.session.MergeSession;
import com.walpro.autobuilder.core.merge.session.MergeSessionService;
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

/** Two projects compared and merged by hand: matching them, and the sessions a merge is worked out in. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class IntegrationController {

    private final MergeSessionService sessions;
    private final ProjectMatchService matching;

    /** One parent of a merge: its label, the run that grew it, and its target directory as that run left it. */
    public record MergeParent(String label, String runId, String dir) {
    }

    /** Two projects to match, and where the match list is written. */
    public record MatchRequest(MergeParent first, MergeParent second, String out) {
    }

    /** A new merge session over two projects, the stage-3 match list optional (its pairs become proposed links). */
    public record SessionRequest(String id, MergeParent first, MergeParent second, String matches) {
    }

    /** T4-EC slice 3: a prompt operation on a selection of a session. */
    public record RefineRequest(List<String> selection, String prompt) {
    }

    /** T4-EC slice 4: the bridge -- a confirmed session and an integration goal become a child to run the loop on. */
    public record IntegrateRequest(MergeParent into, MergeParent brought, String goal,
                                   List<String> obligations, String child) {
    }

    /**
     * T4-EC stage 3: what in two projects denotes the same thing -- structure first, a model for the pairs structure leaves
     * open, each with a proposed decision (unify, adapt one, keep both) and who gave it. Writes MATCHES.json and
     * MATCHES.tsv under {@code out}; changes neither project.
     */
    @PostMapping("/match-projects")
    public ResponseEntity<?> matchProjects(@RequestBody MatchRequest request) {
        try {
            return ResponseEntity.ok(matching.match(parent(request.first()), parent(request.second()),
                    request.out() == null ? null : Path.of(request.out())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/merge-sessions")
    public ResponseEntity<?> createMergeSession(@RequestBody SessionRequest request) {
        try {
            return ResponseEntity.ok(sessions.create(request.id(), parent(request.first()), parent(request.second()),
                    request.matches() == null ? null : Path.of(request.matches())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @GetMapping("/merge-sessions/{id}")
    public ResponseEntity<?> mergeSession(@PathVariable String id) {
        try {
            return ResponseEntity.ok(sessions.graph(id));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * One act on a session: {@code {"op": "addEdge|removeEdge|setMeta|addSuper|removeSuper|addNode", "by": "operator",
     * "args": {...}}}. Refused with the reason when it does not fit the session as it stands.
     */
    @PostMapping("/merge-sessions/{id}/edits")
    public ResponseEntity<?> editMergeSession(@PathVariable String id,
                                              @RequestBody MergeSession.Edit edit) {
        try {
            return ResponseEntity.ok(sessions.apply(id, edit));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /** The model proposes one super node over the selection, recorded at once by "model", marked proposed. */
    @PostMapping("/merge-sessions/{id}/refine")
    public ResponseEntity<?> refineMergeSession(@PathVariable String id, @RequestBody RefineRequest request) {
        try {
            return ResponseEntity.ok(sessions.refine(id, request.selection(), request.prompt()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IllegalStateException e) {
            return ResponseEntity.status(503).body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    @PostMapping("/merge-sessions/{id}/integrate")
    public ResponseEntity<?> integrateMergeSession(@PathVariable String id, @RequestBody IntegrateRequest request) {
        try {
            return ResponseEntity.ok(sessions.integrate(id, parent(request.into()), parent(request.brought()),
                    request.goal(), request.obligations(), Path.of(request.child())));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        } catch (IOException e) {
            return ResponseEntity.internalServerError().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    private static ProjectMerge.Parent parent(MergeParent p) {
        if (p == null || p.label() == null || p.runId() == null || p.dir() == null) {
            throw new IllegalArgumentException("each parent needs a label, a runId and a dir");
        }
        return new ProjectMerge.Parent(p.label(), p.runId(), Path.of(p.dir()));
    }
}
