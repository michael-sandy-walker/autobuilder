package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Item;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Match;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Relation;
import com.walpro.autobuilder.capability.api.GoalEquivalenceCapability.Request;
import com.walpro.autobuilder.kernel.domain.capability.CapabilityResult;
import com.walpro.autobuilder.port.CapabilityRunner;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

import com.walpro.autobuilder.run.goal.GoalEntity;
/**
 * T4-AJ: the shared semantic goal-equivalence reviewer. Answers one question — "do these two
 * goal descriptions name the same piece of work / belong together?" — in one place, so every
 * consumer applies the same equivalence notion (see feedback_one_invariant_one_home; the
 * measured failure of MongeElkan @ 0.88 on 2026-06-04 is why this is LLM-assessed: 6 of 7 real
 * duplicates scored below threshold while a genuinely distinct pair scored above it).
 *
 * <p>Cost-bounding: callers never get pairwise N×N LLM calls — all candidates go to the LLM in
 * <b>one</b> call that picks a match (or NONE). The candidate list is ordered
 * by the cheap string metric ({@link GoalSimilarityService#similarity}) but deliberately not
 * truncated to a fixed size: the metric is measured-unreliable at ranking same-work-vs-similar-words
 * (2026-06-04), so a head-cut could drop the true match while keeping lexical noise. Callers bound
 * cost structurally — per-pass LLM call budgets and relevance floors — not by hiding candidates.
 *
 * <p>Consumer Part A — orphan adoption: {@link #findAdoptiveParent} is consulted by
 * {@code GoalPlannerService}'s give-up cascade before re-parenting a merge-bearing child to its
 * nearest ACTIVE ancestor; a semantically compatible ACTIVE goal anywhere in the tree wins over
 * the purely structural choice.
 *
 * <p>Consumer Part B — tree consolidation: {@link #findEquivalent} is consulted by
 * {@code GoalConsolidationService} to find a goal naming the <i>same piece of work</i> as the
 * subject. Stricter question than adoption: a sub-task or prerequisite belongs together with its
 * parent but is not the same work and must not be folded.
 *
 * <p>Fallback invariant: when the comparison gives no usable answer this
 * returns {@link Optional#empty()} — correctness never depends on the reviewer.
 */
@Slf4j
@Service
public class GoalAdoptionService {

    private final GoalEquivalenceCapability equivalence;
    private final CapabilityRunner runner;
    private final GoalSimilarityService goalSimilarityService;

    public GoalAdoptionService(GoalEquivalenceCapability equivalence, CapabilityRunner runner,
                               GoalSimilarityService goalSimilarityService) {
        if (!equivalence.descriptor().contracts().contains(GoalEquivalenceCapability.CONTRACT)) {
            throw new IllegalArgumentException("Goal comparison " + equivalence.descriptor().reference()
                    + " does not answer the goal equivalence contract " + GoalEquivalenceCapability.CONTRACT);
        }
        this.equivalence = equivalence;
        this.runner = runner;
        this.goalSimilarityService = goalSimilarityService;
    }

    /**
     * Picks the ACTIVE candidate the orphan's work logically belongs with, or empty when none
     * qualifies. One LLM call against the similarity-ordered candidate list.
     */
    public Optional<GoalEntity> findAdoptiveParent(CapabilityRunner.Scope scope, GoalEntity orphan,
                                                   List<GoalEntity> activeCandidates) {
        return review(scope, orphan, activeCandidates, Relation.BELONGS_TO);
    }

    /**
     * T4-AJ Part B: picks the candidate naming the <i>same piece of work</i> as the subject —
     * completing one would make the other redundant — or empty when none qualifies. Sub-tasks
     * and prerequisites are explicitly not matches.
     *
     * <p>Symmetry-confirmed (2026-06-11 21:46 field finding): the list-form answer is not stable
     * under swapping which goal is the subject — the same model matched GET-list ↔ POST-return at
     * 0.9 in one direction after answering NONE at 1.0 in the other. Equivalence is symmetric, so
     * a proposed match is confirmed by one focused pair review with the roles swapped; disagreement
     * means no fold. Two LLM calls per <i>proposed</i> match (callers' per-pass budgets bound it).
     */
    public Optional<GoalEntity> findEquivalent(CapabilityRunner.Scope scope, GoalEntity subject, List<GoalEntity> candidates) {
        return findEquivalent(scope, subject, candidates, new java.util.HashSet<>());
    }

    /**
     * Memo-aware variant: {@code unconfirmedPairs} holds unordered id-pair keys whose proposed
     * match was already refused under role swap. Candidates forming such a pair with the subject
     * are excluded up front, and a fresh refusal is recorded into the set. Without this, the same
     * unstable pair was re-proposed and re-refused every consolidation pass (observed 2026-06-11
     * 21:55-21:59: one pair re-reviewed 5x across both orderings), exhausting the caller's call
     * budget before new pairs were ever reviewed.
     */
    public Optional<GoalEntity> findEquivalent(CapabilityRunner.Scope scope, GoalEntity subject, List<GoalEntity> candidates,
                                               java.util.Set<String> unconfirmedPairs) {
        List<GoalEntity> notYetRefused = candidates == null ? List.of() : candidates.stream()
                .filter(c -> c != null && !unconfirmedPairs.contains(pairKey(subject, c)))
                .toList();
        Optional<GoalEntity> proposed = review(scope, subject, notYetRefused, Relation.SAME_WORK);
        if (proposed.isEmpty()) return proposed;

        Optional<GoalEntity> reverse = review(scope, proposed.get(), List.of(subject), Relation.SAME_WORK);
        if (reverse.isEmpty()) {
            log.info("T4-AJ: match {} <-> {} not confirmed under role swap — no fold",
                    subject.getId(), proposed.get().getId());
            unconfirmedPairs.add(pairKey(subject, proposed.get()));
            return Optional.empty();
        }
        return proposed;
    }

    /** Unordered pair key — same key regardless of which goal plays the subject. */
    static String pairKey(GoalEntity a, GoalEntity b) {
        return a.getId().compareTo(b.getId()) < 0
                ? a.getId() + "|" + b.getId()
                : b.getId() + "|" + a.getId();
    }

    /**
     * T4-EG: whether two goals, one from each of two projects that are for {@code purpose}, are the same work. Asked only
     * for a pair structure could not settle. Recorded nowhere: an input has its own record, and the operator's review.
     */
    public boolean sameWork(String purpose, Item ours, Item theirs) {
        if (runner.withheld(equivalence).isPresent()) return false;
        var request = new Request(theirs, List.of(ours), Relation.SAME_WORK, purpose, "project-input");
        return matched(CapabilityRunner.unrecorded(), new CapabilityRunner.Scope("project-input", List.of()), request).isPresent();
    }

    private Optional<GoalEntity> review(CapabilityRunner.Scope scope, GoalEntity subject, List<GoalEntity> candidates,
                                        Relation relation) {
        if (subject == null || subject.getDescription() == null
                || candidates == null || candidates.isEmpty()) {
            return Optional.empty();
        }

        List<GoalEntity> rankedCandidates = candidates.stream()
                .filter(c -> c != null && c.getDescription() != null && !c.getId().equals(subject.getId()))
                .sorted(Comparator.comparingDouble(
                        (GoalEntity c) -> goalSimilarityService.similarity(subject.getDescription(), c.getDescription()))
                        .reversed())
                .toList();
        if (rankedCandidates.isEmpty()) return Optional.empty();
        var request = new Request(itemOf(subject), rankedCandidates.stream().map(GoalAdoptionService::itemOf).toList(),
                relation, null, scope.cycle());
        return matched(runner, scope, request)
                .flatMap(id -> rankedCandidates.stream().filter(c -> c.getId().equals(id)).findFirst());
    }

    /** The id of the match; anything but one -- none, no usable answer, no answer -- is no match. */
    private Optional<String> matched(CapabilityRunner asked, CapabilityRunner.Scope scope, Request request) {
        return switch (asked.run(equivalence, request, scope, answer -> !(answer instanceof GoalEquivalenceCapability.Unusable))) {
            case CapabilityResult.Success<GoalEquivalenceCapability.Answer> success ->
                    success.output() instanceof Match match ? Optional.of(match.id()) : Optional.empty();
            case CapabilityResult.Failure<GoalEquivalenceCapability.Answer> failure -> {
                log.warn("T4-AJ: the goals were not compared: {}", failure.explanation());
                yield Optional.empty();
            }
        };
    }

    private static Item itemOf(GoalEntity goal) {
        List<String> criteria = goal.getMetadata() == null || goal.getAcceptanceCriteria() == null ? List.of()
                : goal.getAcceptanceCriteria().stream().filter(java.util.Objects::nonNull).toList();
        return new Item(goal.getId(), goal.getDescription(), criteria);
    }
}
