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
    private final com.walpro.autobuilder.adapter.CapabilityCertifier certifier;

    @GetMapping
    public ResponseEntity<Map<String, Object>> list() throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("directory", capabilities.jars().directory().toString());
        body.put("jars", capabilities.jars().available());
        List<Map<String, Object>> installed = new ArrayList<>();
        for (var provider : capabilities.installedByTheApplication()) {
            var reference = provider.descriptor().reference();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("capability", name(reference));
            row.put("description", provider.descriptor().description());
            row.put("writes", capabilities.scope(reference)
                    .map(scope -> scope.wholeProject() ? (Object) "the whole project" : scope.paths()).orElse(null));
            installed.add(row);
        }
        body.put("installed", installed);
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
                if (provenance.installedClass() != null) from.put("installedClass", provenance.installedClass());
                from.put("jarDigest", provenance.jarDigest());
                from.put("sourceRevision", provenance.sourceRevision().orElse(null));
                from.put("proposedBy", provenance.proposedBy());
                from.put("proposedAt", provenance.proposedAt().toString());
                row.put("provenance", from);
            });
            registered.add(row);
        }
        body.put("registered", registered);
        Map<String, Object> certification = new LinkedHashMap<>();
        certification.put("running", certifier.running().orElse(null));
        certification.put("last", certifier.last().orElse(null));
        body.put("certification", certification);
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
                row.put("jarDigest", proposal.digest());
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

    /**
     * T4-MO slice 4: proposes the application's own provider {@code capability} ({@code namespace:name}) in this build's
     * version, as a candidate of {@code proposedBy}; governed from there like a jar's.
     */
    @PostMapping("/proposals/installed")
    public ResponseEntity<Map<String, Object>> proposeInstalled(@RequestParam String capability,
                                                                @RequestParam(defaultValue = "operator") String proposedBy) {
        try {
            var proposal = capabilities.proposeInstalled(capability, proposedBy);
            Map<String, Object> body = new LinkedHashMap<>();
            body.put("ok", proposal.refused().isEmpty());
            body.put("capability", name(proposal.reference()));
            body.put("implementationDigest", proposal.digest());
            proposal.refused().ifPresent(why -> body.put("refusedBecause", why));
            return proposal.refused().isEmpty() ? ResponseEntity.ok(body) : ResponseEntity.badRequest().body(body);
        } catch (IOException | IllegalArgumentException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    /**
     * Starts the certifier on {@code capability} ({@code namespace:name@version}), replaying at most {@code tasks}
     * recorded tasks; the listing shows it running and then its report. Certification is the certifier's own
     * decision (the user, 2026-12-14); promotion stays the operator's.
     */
    @PostMapping("/certifications")
    public ResponseEntity<Map<String, Object>> certify(@RequestParam String capability,
                                                       @RequestParam(defaultValue = "10") int tasks) {
        var reference = parse(capability);
        if (reference == null) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message",
                    "name a capability as namespace:name@version"));
        }
        if (!certifier.start(reference, Math.max(1, tasks))) {
            return ResponseEntity.status(409).body(Map.of("ok", false, "message",
                    "a certification is already running: " + certifier.running().orElse("")));
        }
        return ResponseEntity.accepted().body(Map.of("ok", true, "message",
                "certifying " + capability + "; GET /autobuilder/capabilities shows the report when it ends"));
    }

    /** The operator promotes a certified version: it becomes the one selected, any other active version steps aside. */
    @PostMapping("/promotions")
    public ResponseEntity<Map<String, Object>> promote(@RequestParam String capability, @RequestParam String reason) {
        return decided(capability, reference -> capabilities.promote(reference, reason), "promoted");
    }

    /** The operator withdraws the selected version, reversibly. */
    @PostMapping("/withdrawals")
    public ResponseEntity<Map<String, Object>> withdraw(@RequestParam String capability, @RequestParam String reason) {
        return decided(capability, reference -> capabilities.withdraw(reference, reason), "withdrawn");
    }

    /** The operator revokes a version for good. */
    @PostMapping("/revocations")
    public ResponseEntity<Map<String, Object>> revoke(@RequestParam String capability, @RequestParam String reason) {
        return decided(capability, reference -> capabilities.revoke(reference, reason), "revoked");
    }

    /** The operator rolls back to an earlier version that is withdrawn or superseded and still certified. */
    @PostMapping("/rollbacks")
    public ResponseEntity<Map<String, Object>> rollBack(@RequestParam String capability, @RequestParam String reason) {
        return decided(capability, reference -> capabilities.rollBackTo(reference, reason), "rolled back to");
    }

    private interface Decision {
        java.util.Optional<String> take(CapabilityReference reference) throws IOException;
    }

    private ResponseEntity<Map<String, Object>> decided(String capability, Decision decision, String done) {
        var reference = parse(capability);
        if (reference == null) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message",
                    "name a capability as namespace:name@version"));
        }
        try {
            var refused = decision.take(reference);
            if (refused.isPresent()) {
                return ResponseEntity.badRequest().body(Map.of("ok", false, "capability", capability,
                        "refusedBecause", refused.get()));
            }
            return ResponseEntity.ok(Map.of("ok", true, "capability", capability, "message", done + " " + capability));
        } catch (IOException e) {
            return ResponseEntity.badRequest().body(Map.of("ok", false, "message", e.getMessage()));
        }
    }

    static CapabilityReference parse(String capability) {
        if (capability == null) return null;
        int colon = capability.indexOf(':');
        int at = capability.lastIndexOf('@');
        if (colon <= 0 || at <= colon + 1 || at == capability.length() - 1) return null;
        return new CapabilityReference(new com.walpro.autobuilder.kernel.domain.capability.CapabilityId(
                capability.substring(0, colon), capability.substring(colon + 1, at)),
                new com.walpro.autobuilder.kernel.domain.capability.CapabilityVersion(capability.substring(at + 1)));
    }

    private static String name(CapabilityReference reference) {
        return reference.id().value().namespace() + ":" + reference.id().value().name() + "@" + reference.version().value();
    }
}
