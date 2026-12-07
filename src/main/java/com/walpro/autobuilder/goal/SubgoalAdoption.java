package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.observability.behaviour.BehaviourLogger;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Takes up the subgoals the planner and the analysis propose: drops the ones the plan already holds or keeps failing
 * at, adds the rest in the proposed order, and publishes the wave's criteria to the journal before returning (each
 * goal itself is admitted when it is created). The two proposers keep their own rules ({@link #adopt} and
 * {@link #adoptFromAnalysis}); the goals are written by one step.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubgoalAdoption {

    // T1-CI/T1-DE: shared via GoalSimilarityService to keep coverage-review dedup in sync.
    private static final int GIVEN_UP_RETRY_LIMIT = GoalSimilarityService.GIVEN_UP_RETRY_LIMIT;

    /** T1-EI: distinct cycles of matching proposals before a given-up goal is reactivated. */
    private static final int REHABILITATION_VOTE_THRESHOLD = 2;

    /** T1-EI: reactivations without an intervening merge after which a given-up goal stays given up. */
    private static final int REHABILITATION_FAIL_CAP = 2;

    /** The analysis' lines keep the analysis agent's logger name, as before the move, so run analysis finds them. */
    private static final org.slf4j.Logger analysisLog =
            org.slf4j.LoggerFactory.getLogger("com.walpro.autobuilder.agent.analysis.AnalysisAgent");

    private final GoalPlannerService goals;
    private final GoalSimilarityService similarity;
    private final GoalKindClassifier kindClassifier;

    @Setter
    @Autowired(required = false)
    private BehaviourLogger behaviourLogger;

    /**
     * Subgoals proposed under one parent, in the planner's order.
     *
     * @param parentGoalId     the parent, or null for the root
     * @param descriptions     the proposed descriptions as the model wrote them
     * @param criteria         acceptance criteria per description; a proposal without any is not adopted
     * @param undefinedSymbols per description, the identifiers it cites that the output tree does not define
     * @param rationale        how the subgoals fit together, kept on the parent when two or more are adopted
     */
    public record Proposal(String parentGoalId, List<String> descriptions, Map<String, List<String>> criteria,
                           Map<String, Set<String>> undefinedSymbols, String rationale) {}

    /**
     * @param parentGoalId      the parent the subgoals were adopted under
     * @param considered        proposals left after sanitizing; zero means the planner proposed nothing usable
     * @param adoptedIds        the new goals, in the proposed order
     * @param skipped           descriptions not adopted
     * @param reactivatedGoalIds given-up goals brought back by votes from matching proposals
     * @param proposalMatches   for a skipped proposal, the given-up goal it matched
     */
    public record Adoption(String parentGoalId, int considered, List<String> adoptedIds, List<String> skipped,
                           List<String> reactivatedGoalIds, Map<String, String> proposalMatches) {
        public int adopted() {
            return adoptedIds.size();
        }
    }

    /**
     * Adopts a proposal. With {@code voteForGivenUpMatches}, a skipped proposal that matches a given-up goal votes to
     * reactivate it (T1-EI). {@code retiredThisResponse} names goals the same planner response retired, which do not
     * block their replacements (T2-EU).
     */
    public Adoption adopt(Proposal proposal, List<String> retiredThisResponse, boolean voteForGivenUpMatches,
                          String cycleName) {
        String parentId = proposal.parentGoalId() != null ? proposal.parentGoalId()
                : goals.getRootGoal() != null ? goals.getRootGoal().getId() : null;
        List<String> sanitized = goals.sanitizeProposedSubGoals(proposal.descriptions());
        if (sanitized.isEmpty()) return new Adoption(parentId, 0, List.of(), List.of(), List.of(), Map.of());

        // T1-DG: stamp this wave with its own planning run so the first-wave ratio at root closure stays undiluted.
        goals.beginPlanningRun();

        List<String> known = knownDescriptions(retiredThisResponse);
        List<String> adopted = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        List<String> reactivated = new ArrayList<>();
        Map<String, String> matches = new LinkedHashMap<>();
        for (String description : sanitized) {
            boolean duplicate = similarity.isDuplicate(description, known);
            long givenUp = duplicate ? 0 : similarity.countGivenUpMatches(description);
            if (duplicate || givenUp >= GIVEN_UP_RETRY_LIMIT) {
                if (duplicate) {
                    log.warn("Skipped similar subgoal: '{}'", description);
                } else {
                    log.warn("Skipped unachievable subgoal ({}/{} prior given-up attempts): '{}'",
                            givenUp, GIVEN_UP_RETRY_LIMIT, description);
                }
                if (voteForGivenUpMatches) {
                    String matched = voteForGivenUpMatch(description, cycleName, reactivated);
                    if (matched != null) matches.put(description, matched);
                }
                skipped.add(description);
                continue;
            }
            // T2-BU Fix B: a subgoal without criteria silences the criteria-progress suppression (T2-BL).
            List<String> criteria = proposal.criteria() != null ? proposal.criteria().get(description) : null;
            if (criteria == null || criteria.isEmpty()) {
                log.warn("Planner: skipping subgoal — no acceptance criteria: '{}'", description);
                skipped.add(description);
                continue;
            }

            String id = add(parentId, description, adopted.isEmpty(), "planner", null, criteria,
                    proposal.undefinedSymbols());
            log.info("Planner adopted subgoal [{}] under [{}] with {} criteria: {}", id, parentId, criteria.size(), description);
            adopted.add(id);
        }

        // T3-BH: the rationale shows sibling coordination to the agents working each subgoal.
        if (adopted.size() >= 2 && proposal.rationale() != null && parentId != null) {
            goals.setPlanRationale(parentId, proposal.rationale());
        }
        if (!adopted.isEmpty()) admit();
        return new Adoption(parentId, sanitized.size(), List.copyOf(adopted), List.copyOf(skipped),
                List.copyOf(reactivated), Map.copyOf(matches));
    }

    /**
     * Subgoals the analysis proposes under the current subgoal, as the grounded descriptions, in its order.
     *
     * @param parentGoalId     the current subgoal; nothing is adopted without one
     * @param descriptions     the proposed descriptions
     * @param criteria         acceptance criteria per description; a proposal without any is still adopted
     * @param undefinedSymbols per description, the identifiers it cites that the output tree does not define
     * @param cycleName        the cycle, for the given-up votes
     */
    public record AnalysisProposal(String parentGoalId, List<String> descriptions, Map<String, List<String>> criteria,
                                   Map<String, Set<String>> undefinedSymbols, String cycleName) {}

    /**
     * Adopts what the analysis proposes, under its own rules: a budget per parent (its unmet criteria, at least one)
     * and per session (T2-BW); only executable proposals; a proposal equivalent to any goal is dropped, and one
     * matching a given-up goal casts a vote for it without reactivating it (T2-DO, T1-EI). The first adopted goal is
     * made current only when the parent has no active child.
     *
     * @return the new goals, in the proposed order
     */
    public List<String> adoptFromAnalysis(AnalysisProposal proposal) {
        String parentId = proposal.parentGoalId();
        if (parentId == null || parentId.isBlank() || proposal.descriptions() == null) return List.of();

        int alreadyInjected = goals.getGoalMetadataInt(parentId, "analysisInjectionCount");
        int parentBudget = Math.max(1, goals.countUnmetCriteria(parentId));
        if (parentBudget - alreadyInjected <= 0) {
            analysisLog.info("AnalysisAgent: per-subgoal injection budget exhausted for {} ({}/{}) — skipping",
                    parentId, alreadyInjected, parentBudget);
            return List.of();
        }
        int sessionRemaining = goals.getGlobalAnalysisInjectionBudget();
        if (sessionRemaining <= 0) {
            analysisLog.info("AnalysisAgent: global injection budget exhausted — skipping");
            return List.of();
        }
        int budget = Math.min(parentBudget - alreadyInjected, sessionRemaining);

        // T2-DO: every goal, given-up ones included, so a proposal repeating a given-up sibling is caught.
        List<GoalEntity> all = goals.getAllGoals();
        boolean parentHasActiveChild = all.stream()
                .anyMatch(g -> parentId.equals(g.getParentId()) && g.getStatus() == GoalStatus.ACTIVE);

        List<String> adopted = new ArrayList<>();
        for (String raw : proposal.descriptions()) {
            if (adopted.size() >= budget) break;
            if (raw == null || raw.isBlank()) continue;
            String description = raw.trim();

            GoalKindClassifier.GoalKind kind = kindClassifier.classify(description);
            if (kind != GoalKindClassifier.GoalKind.EXECUTABLE) continue;

            GoalEntity match = similarity.findEquivalent(description, all);
            if (match != null) {
                if (match.getStatus() == GoalStatus.GIVEN_UP) {
                    int votes = goals.registerRehabilitationVote(match.getId(), proposal.cycleName());
                    analysisLog.info("T2-DO/T1-EI: analysis-side dedup vote +1 for GIVEN_UP goalId={} (total={}, candidate='{}')",
                            match.getId(), votes, description);
                    if (behaviourLogger != null) {
                        behaviourLogger.subgoalDedupVote(proposal.cycleName(), "analysis", match.getId(), "GIVEN_UP",
                                description);
                    }
                } else {
                    analysisLog.warn("AnalysisAgent skipped similar subgoal (match status={}): '{}'", match.getStatus(), description);
                }
                continue;
            }

            List<String> criteria = proposal.criteria() != null ? proposal.criteria().get(description) : null;
            String id = add(parentId, description, !parentHasActiveChild && adopted.isEmpty(), "analysis", kind,
                    criteria, proposal.undefinedSymbols());
            if (criteria != null && !criteria.isEmpty()) {
                analysisLog.info("AnalysisAgent stored {} acceptance criteria for subgoal [{}]", criteria.size(), id);
            } else {
                analysisLog.warn("AnalysisAgent injected subgoal [{}] with no acceptance criteria: '{}'", id, description);
            }
            goals.incrementGoalMetadataInt(parentId, "analysisInjectionCount");
            goals.incrementTotalAnalysisInjections();
            adopted.add(id);
        }
        if (!adopted.isEmpty()) admit();
        return List.copyOf(adopted);
    }

    /** Adds one subgoal with its criteria and the identifiers it cites that do not exist yet (T2-DC). */
    private String add(String parentId, String description, boolean current, String role,
                       GoalKindClassifier.GoalKind kind, List<String> criteria, Map<String, Set<String>> undefinedSymbols) {
        String id = "goal-" + UUID.randomUUID();
        goals.addSubGoal(id, description, current, parentId, role, kind);
        if (criteria != null && !criteria.isEmpty()) goals.setAcceptanceCriteria(id, criteria);
        Set<String> undefined = undefinedSymbols != null ? undefinedSymbols.get(description) : null;
        if (undefined != null && !undefined.isEmpty()) goals.setUndefinedSymbols(id, undefined);
        return id;
    }

    private void admit() {
        try {
            goals.publishGoalDefinitions();
        } catch (IOException e) {
            throw new UncheckedIOException("The journal refused the adopted subgoals' criteria", e);
        }
    }

    /**
     * T1-BT, T2-EU, T4-CQ: what a proposal must not repeat. Live and completed goals block; so do given-up goals that
     * merged work. A goal retired in this same response does not block its replacement, and the root never blocks a
     * subgoal (the similarity metric scores a subgoal whose words all occur in the specification near 1.0).
     */
    private List<String> knownDescriptions(List<String> retiredThisResponse) {
        Set<String> retired = new HashSet<>();
        if (retiredThisResponse != null) {
            for (String d : retiredThisResponse) {
                if (d != null && !d.isBlank()) retired.add(d.strip());
            }
        }
        for (GoalEntity g : goals.getAllGoals()) {
            String d = g.getDescription();
            if (d != null && !d.isBlank() && (g.getStatus() == GoalStatus.ACTIVE || g.getStatus() == GoalStatus.COMPLETED)) {
                retired.remove(d.strip());
            }
        }
        GoalEntity root = goals.getRootGoal();
        String rootText = root == null || root.getDescription() == null ? null : root.getDescription().strip();
        List<String> known = similarity.snapshotKnownDescriptions().stream()
                .filter(d -> d == null || !retired.contains(d.strip()))
                .filter(d -> d == null || rootText == null || !d.strip().equals(rootText))
                .collect(Collectors.toCollection(ArrayList::new));
        goals.getAllGoals().stream()
                .filter(g -> g.getStatus() == GoalStatus.GIVEN_UP && g.getMergeCount() > 0)
                .map(GoalEntity::getDescription)
                .filter(d -> d != null && !d.isBlank())
                .forEach(known::add);
        return known;
    }

    /**
     * T1-EI: a skipped proposal votes on the closest matching given-up goal. After the vote threshold the goal is
     * reactivated; after the fail cap it stays given up, so the planner cannot loop on it.
     *
     * @return the matched goal's id, or null when nothing matched
     */
    private String voteForGivenUpMatch(String candidate, String cycleName, List<String> reactivated) {
        if (candidate == null || candidate.isBlank()) return null;
        List<GoalEntity> givenUp = goals.getAllGoals().stream().filter(g -> g.getStatus() == GoalStatus.GIVEN_UP).toList();
        if (givenUp.isEmpty()) return null;
        GoalEntity match = similarity.findGivenUpMatch(candidate, givenUp);
        if (match == null) return null;

        if (goals.getGoalMetadataInt(match, "rehabilitationCount") >= REHABILITATION_FAIL_CAP) {
            log.warn("T1-EI: rehabilitation fail-cap reached for goalId={} — IRREDUCIBLE_GAP", match.getId());
            goals.clearRehabilitationVotes(match.getId());
            return match.getId();
        }
        int votes = goals.registerRehabilitationVote(match.getId(), cycleName);
        log.info("T1-EI: rehabilitation vote +1 for goalId={} (total={}, candidate='{}')", match.getId(), votes, candidate);
        if (votes < REHABILITATION_VOTE_THRESHOLD) return match.getId();

        log.info("T1-EI: vote threshold reached for goalId={} — reactivating", match.getId());
        boolean flipped = !goals.reactivateGoal(match.getId()).isEmpty();
        goals.clearRehabilitationVotes(match.getId());
        if (flipped) {
            goals.incrementGoalMetadataInt(match.getId(), "rehabilitationCount");
            reactivated.add(match.getId());
        }
        return match.getId();
    }
}
