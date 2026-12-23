package com.walpro.autobuilder.controller;

import com.walpro.autobuilder.core.propose.ProposeStep;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Autobuilder's proposals about its own code. */
@RestController
@RequestMapping("/autobuilder")
@RequiredArgsConstructor
public class ProposalController {

    private final ProposeStep proposals;

    /**
     * T4-FC: drafts what Autobuilder's own code should change from this project's run, checks each draft and records
     * it in {@code meta/decisions.ndjson} -- in the background. For a outcome put into
     * {@code meta/yardstick-result.txt} after the run ended.
     */
    @PostMapping("/propose")
    public ResponseEntity<String> propose() {
        return proposals.start(proposals.project())
                ? ResponseEntity.accepted().body("Proposing from the last run; the drafts land in meta/decisions.ndjson.")
                : ResponseEntity.status(409).body("A proposal is already running.");
    }

    /** T4-EZ: follows the reviews appended to Autobuilder's decisions since the last proposal (no new proposal). */
    @PostMapping("/propose/reviews")
    public ResponseEntity<String> followReviews() {
        return ResponseEntity.ok("Followed " + proposals.followReviews(proposals.project()) + " review(s).");
    }
}
