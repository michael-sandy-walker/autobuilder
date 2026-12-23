package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.coldread.UnderstandingService;
import com.walpro.autobuilder.core.services.ServiceProposal;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/** The operator's answer about the services this project needs running. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class ServicesController {

    private final UnderstandingService understanding;

    /**
     * T4-EN: the operator's answer about the services the project needs -- {@code yes} with the services as they left
     * them, {@code no}, or {@code withdraw} (forget the answer; nothing is started any more).
     */
    public record ServicesAnswer(String answer, List<ServiceProposal> services) {
    }

    /** T4-EN: what was said about this project's services, if anything. */
    @GetMapping("/services")
    public ResponseEntity<?> services() {
        return ResponseEntity.ok(Collections.singletonMap("recorded", understanding.recordedServices().orElse(null)));
    }

    /**
     * T4-EN: records the answer. A yes while reverse engineering waits on it starts the job again at once -- the services
     * are then created fresh before each program start; a no leaves it to the operator to run it again without them.
     */
    @PostMapping("/services")
    public ResponseEntity<?> answerServices(@RequestBody ServicesAnswer a) {
        String answer = a.answer() == null ? "" : a.answer();
        switch (answer) {
            case "withdraw" -> {
                understanding.withdrawServices();
                return ResponseEntity.ok(Map.of("recorded", "nothing"));
            }
            case "no" -> {
                understanding.declineServices(a.services());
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
                understanding.acceptServices(a.services());
                return ResponseEntity.ok(Map.of("recorded", "yes"));
            }
            default -> {
                return ResponseEntity.badRequest().body(Map.of("ok", false, "message", "the answer is yes, no or withdraw"));
            }
        }
    }
}
