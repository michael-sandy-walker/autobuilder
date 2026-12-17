package com.walpro.autobuilder.goal;

import com.walpro.autobuilder.platform.behaviour.BehaviourLogger;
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

import com.walpro.autobuilder.run.goal.GoalEntity;
import com.walpro.autobuilder.run.goal.GoalView;
import com.walpro.autobuilder.run.goal.GoalStatus;
import com.walpro.autobuilder.run.goal.GoalKind;
/**
 * Takes up the subgoals the planner proposes: drops the ones the plan already holds or keeps failing at, adds the
 * rest in the proposed order, and publishes the wave's criteria to the journal before returning (each goal itself is
 * admitted when it is created).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class SubgoalAdoption {

    // T1-CI/T1-DE: shared via GoalSimilarityService to keep coverage-review dedup in sync.
    private static final int GIVEN_UP_RETRY_LIMIT = GoalSimilarityService.GIVEN_UP_RETRY_LIMIT;

    /** T1-EI: distinct cycles of matching proposals before a given-up goal is reactivated. */
    private static final int REPROPOSALS_BEFORE_REACTIVATION = 2;

    /** T1-EI: reactivations after which a given-up goal stays given up -- counted over the goal's life, never reset. */
    private static final int MAX_REACTIVATIONS = 2;

    private final GoalPlannerService goals;
    private final com.walpro.autobuilder.goal.GoalCommands goalCommands;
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
     * Adopts a proposal. With {@code countReproposalOfGivenUpMatches}, a skipped proposal that matches a given-up goal votes to
     * reactivate it (T1-EI). {@code retiredThisResponse} names goals the same planner response retired, which do not
     * block their replacements (T2-EU).
     */
    public Adoption adopt(Proposal proposal, List<String> retiredThisResponse, boolean countReproposalOfGivenUpMatches,
                          String cycleName) {
        String parentId = proposal.parentGoalId() != null ? proposal.parentGoalId()
                : goals.getRootGoal() != null ? goals.getRootGoal().getId() : null;
        List<String> sanitized = goalCommands.sanitizeProposedSubGoals(proposal.descriptions());
        if (sanitized.isEmpty()) return new Adoption(parentId, 0, List.of(), List.of(), List.of(), Map.of());

        // T1-DG: stamp this wave with its own planning run so the first-wave ratio at root closure stays undiluted.
        goalCommands.beginPlanningRun();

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
                if (countReproposalOfGivenUpMatches) {
                    String matched = countReproposalOfGivenUpMatch(description, cycleName, reactivated);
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
            goalCommands.setPlanRationale(parentId, proposal.rationale());
        }
        if (!adopted.isEmpty()) admit();
        return new Adoption(parentId, sanitized.size(), List.copyOf(adopted), List.copyOf(skipped),
                List.copyOf(reactivated), Map.copyOf(matches));
    }

    /** Adds one subgoal with its criteria and the identifiers it cites that do not exist yet (T2-DC). */
    private String add(String parentId, String description, boolean current, String role,
                       GoalKind kind, List<String> criteria, Map<String, Set<String>> undefinedSymbols) {
        String id = "goal-" + UUID.randomUUID();
        goalCommands.addSubGoal(id, description, current, parentId, role, kind);
        if (criteria != null && !criteria.isEmpty()) goalCommands.setAcceptanceCriteria(id, criteria);
        Set<String> undefined = undefinedSymbols != null ? undefinedSymbols.get(description) : null;
        if (undefined != null && !undefined.isEmpty()) goalCommands.setUndefinedSymbols(id, undefined);
        return id;
    }

    private void admit() {
        try {
            goalCommands.publishGoalDefinitions();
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
        for (GoalView g : goals.getAllGoals()) {
            String d = g.getDescription();
            if (d != null && !d.isBlank() && (g.getStatus() == GoalStatus.ACTIVE || g.getStatus() == GoalStatus.COMPLETED)) {
                retired.remove(d.strip());
            }
        }
        GoalView root = goals.getRootGoal();
        String rootText = root == null || root.getDescription() == null ? null : root.getDescription().strip();
        List<String> known = similarity.snapshotKnownDescriptions().stream()
                .filter(d -> d == null || !retired.contains(d.strip()))
                .filter(d -> d == null || rootText == null || !d.strip().equals(rootText))
                .collect(Collectors.toCollection(ArrayList::new));
        goals.getAllGoals().stream()
                .filter(g -> g.getStatus() == GoalStatus.GIVEN_UP && g.getMergeCount() > 0)
                .map(GoalView::getDescription)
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
    private String countReproposalOfGivenUpMatch(String candidate, String cycleName, List<String> reactivated) {
        if (candidate == null || candidate.isBlank()) return null;
        List<GoalView> givenUp = goals.getAllGoals().stream().filter(g -> g.getStatus() == GoalStatus.GIVEN_UP).toList();
        if (givenUp.isEmpty()) return null;
        GoalView match = similarity.findGivenUpMatch(candidate, givenUp);
        if (match == null) return null;

        if (goals.getGoalMetadataInt(match, GoalWorkingState.REACTIVATIONS) >= MAX_REACTIVATIONS) {
            log.warn("T1-EI: reactivation cap reached for goalId={} — IRREDUCIBLE_GAP", match.getId());
            goalCommands.clearReproposals(match.getId());
            return match.getId();
        }
        int votes = goalCommands.countReproposal(match.getId(), cycleName);
        log.info("T1-EI: reproposal +1 for goalId={} (total={}, candidate='{}')", match.getId(), votes, candidate);
        if (votes < REPROPOSALS_BEFORE_REACTIVATION) return match.getId();

        log.info("T1-EI: reproposal count reached for goalId={} — reactivating", match.getId());
        boolean flipped = !goalCommands.reactivateGoal(match.getId()).isEmpty();
        goalCommands.clearReproposals(match.getId());
        if (flipped) {
            goals.incrementGoalMetadataInt(match.getId(), GoalWorkingState.REACTIVATIONS);
            reactivated.add(match.getId());
        }
        return match.getId();
    }
}
