package com.walpro.autobuilder.agent.evaluation;

import com.walpro.autobuilder.build.EntryPointScan;
import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability;
import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability.Finding;
import com.walpro.autobuilder.capability.api.CriteriaGroundingCapability.Verdict;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.platform.StateBucket;
import com.walpro.autobuilder.platform.StateHolder;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Spec-grounding check for acceptance criteria (run 19, 2026-07-07). The loop repeatedly killed
 * near-working runs on requirements it AUTHORED itself: run 17 died on self-authored test files a
 * no-test spec never asked for; run 18 on consolidation-folded contradictory criteria; run 19 on
 * "bookId and memberId are strings" — a criterion minted from a transient compile diagnostic that
 * contradicts both the spec and the working code, which the evaluator then adopted as its
 * steering target. All three are one failure: transient observations fossilized into persistent
 * requirements with no check against the specification.
 *
 * <p>This service answers, per criterion, whether the root specification states or directly
 * implies it. Consumers stamp the result as the criterion's binding (SPEC vs AUTHORED); authored
 * criteria remain visible to the work loop as guidance but cannot block root closure, burn retry
 * budget, or join the completion-verification set (see GoalPlannerService).
 *
 * <p>Abstain-safe: an empty result (the call failed, no usable answer, the capability withdrawn in the project
 * journal) means "no answer" and callers must leave the criteria at the SPEC default — grounding never fails open into
 * advisory. The loop then holds itself to more than it was asked, never to less, so nothing pauses for it.
 */
@Slf4j
@Service
@StateHolder(value = StateBucket.DERIVED_DO_NOT_RESTORE,
        note = "memo of a structural check against the current tree — a restored tree must re-derive "
                + "it")
public class CriteriaGroundingService {

    private final CriteriaGroundingCapability grounder;
    private final CapabilityRunner runner;

    /** In-memory result cache keyed by (specification digest, criterion text). */
    private final Map<String, Boolean> cache = new ConcurrentHashMap<>();

    public CriteriaGroundingService(CriteriaGroundingCapability grounder, CapabilityRunner runner) {
        if (!grounder.descriptor().contracts().contains(CriteriaGroundingCapability.CONTRACT)) {
            throw new IllegalArgumentException("Criteria grounder " + grounder.descriptor().reference()
                    + " does not answer the criteria grounding contract " + CriteriaGroundingCapability.CONTRACT);
        }
        this.grounder = grounder;
        this.runner = runner;
    }

    /**
     * Classifies each criterion against the specification. Returns a map of 1-based criterion
     * index to grounded (true = stated/implied by the spec). An empty map means NO ANSWER —
     * the caller must not treat it as "all authored" (abstain keeps the SPEC default); so does an
     * index that is missing: a criterion the answer left out is asked about once more, then left open.
     */
    public Map<Integer, Boolean> classifyGrounded(CapabilityRunner.Scope scope, String specification, List<String> criteria) {
        if (specification == null || specification.isBlank()
                || criteria == null || criteria.isEmpty()) {
            return Map.of();
        }
        String specDigest = digest(specification);
        Map<Integer, Boolean> out = new TreeMap<>();
        List<Integer> open = new ArrayList<>();
        for (int i = 1; i <= criteria.size(); i++) {
            String criterion = criteria.get(i - 1);
            // Autobuilder's own sentence about a missing entry point; no specification is its author.
            Boolean known = EntryPointScan.ENTRY_POINT_CRITERION.equals(criterion) ? Boolean.FALSE
                    : cache.get(specDigest + "|" + digest(criterion));
            if (known != null) out.put(i, known);
            else open.add(i);
        }
        for (int round = 0; round < 2 && !open.isEmpty(); round++) {
            List<Verdict> verdicts = ask(scope, specification, open.stream().map(i -> criteria.get(i - 1)).toList());
            if (verdicts.isEmpty()) break;
            List<Integer> leftOut = new ArrayList<>();
            for (int k = 0; k < open.size(); k++) {
                int index = open.get(k);
                Finding finding = verdicts.get(k).finding();
                if (finding == Finding.NOT_JUDGED) {
                    leftOut.add(index);
                    continue;
                }
                out.put(index, finding == Finding.STATED);
                cache.put(specDigest + "|" + digest(criteria.get(index - 1)), finding == Finding.STATED);
            }
            open = leftOut;
        }
        if (!open.isEmpty()) log.warn("criteria-grounding: {} of {} criterion(s) not judged — they keep the SPEC default", open.size(), criteria.size());
        return out;
    }

    /** One verdict per criterion, or none at all. */
    private List<Verdict> ask(CapabilityRunner.Scope scope, String specification, List<String> criteria) {
        var request = new CriteriaGroundingCapability.Request(specification, criteria, scope.cycle());
        String why;
        switch (runner.run(grounder, request, scope, answer -> answer instanceof CriteriaGroundingCapability.Judged)) {
            case CapabilityResult.Failure<CriteriaGroundingCapability.Answer> failure -> why = failure.explanation();
            case CapabilityResult.Success<CriteriaGroundingCapability.Answer> success -> {
                if (success.output() instanceof CriteriaGroundingCapability.Judged judged) {
                    if (judged.verdicts().size() == criteria.size()) return judged.verdicts();
                    why = judged.verdicts().size() + " verdicts for " + criteria.size() + " criteria";
                } else {
                    why = ((CriteriaGroundingCapability.Unusable) success.output()).reason();
                }
            }
        }
        log.warn("criteria-grounding: no answer ({})", why);
        return List.of();
    }

    private static String digest(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return String.valueOf(text.hashCode());
        }
    }
}
