package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.adapter.JournalCandidateCapabilities;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityReference;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * T4-MO: governed development of capabilities, as the operator works it. Slice 1: what is in the capabilities folder,
 * what the project journal has registered, and proposing a jar's providers as candidates.
 */
@RestController
@RequestMapping("/autobuilder/capabilities")
@RequiredArgsConstructor
public class CapabilityController {

    private final JournalCandidateCapabilities capabilities;

    @GetMapping
    public ResponseEntity<Map<String, Object>> list() throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("directory", capabilities.jars().directory().toString());
        body.put("jars", capabilities.jars().available());
        List<Map<String, Object>> registered = new ArrayList<>();
        for (var capability : capabilities.registeredCapabilities()) {
            var reference = capability.descriptor().reference();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("capability", name(reference));
            row.put("description", capability.descriptor().description());
            row.put("status", capability.status().name());
            row.put("implementationDigest", capability.implementationDigest().value());
            row.put("certified", capability.certification().isPresent());
            capabilities.provenance(reference).ifPresent(provenance -> {
                Map<String, Object> from = new LinkedHashMap<>();
                from.put("jar", provenance.jar());
                from.put("jarDigest", provenance.jarDigest());
                from.put("sourceRevision", provenance.sourceRevision().orElse(null));
                from.put("proposedBy", provenance.proposedBy());
                from.put("proposedAt", provenance.proposedAt().toString());
                row.put("provenance", from);
            });
            registered.add(row);
        }
        body.put("registered", registered);
        return ResponseEntity.ok(body);
    }

    /** Proposes the providers in the folder's jar {@code jar} as candidates of {@code proposedBy}. */
    @PostMapping("/proposals")
    public ResponseEntity<Map<String, Object>> propose(@RequestParam String jar,
                                                       @RequestParam(defaultValue = "operator") String proposedBy) {
        List<Map<String, Object>> results = new ArrayList<>();
        try {
            for (var proposal : capabilities.proposeJar(jar, proposedBy)) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("capability", name(proposal.reference()));
                row.put("jarDigest", proposal.jarDigest());
                row.put("sourceRevision", proposal.sourceRevision().orElse(null));
                row.put("registered", proposal.refused().isEmpty());
                proposal.refused().ifPresent(why -> row.put("refusedBecause", why));
                results.add(row);
            }
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
        boolean any = results.stream().anyMatch(row -> Boolean.TRUE.equals(row.get("registered")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", any);
        body.put("proposals", results);
        return any ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
    }

    private static String name(CapabilityReference reference) {
        return reference.id().value().namespace() + ":" + reference.id().value().name() + "@" + reference.version().value();
    }
}
