package com.walpro.autobuilder.graph.diagnostic;

import com.walpro.autobuilder.graph.HistoryRead;
import com.walpro.autobuilder.graph.HistorySpan;
import com.walpro.autobuilder.graph.HistoryUse;
import lombok.RequiredArgsConstructor;
import org.springframework.data.neo4j.core.Neo4jClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@Transactional("transactionManager")
@RequiredArgsConstructor
public class DiagnosticScanService {

    private static final int MAX_LIMIT = 30;

    private final Neo4jClient neo4j;

    @HistoryRead(span = HistorySpan.KEY_OWNER, use = HistoryUse.ADVISORY,
            note = "Diagnostic patterns over one attempt's actions, returned by the graph query endpoint.")
    public DiagnosticScanResult scan(String goalId, String subGoalId, String attemptId, int limit) {
        if (attemptId == null || attemptId.isBlank()) return DiagnosticScanResult.empty();

        String scopeGoalId = (subGoalId != null && !subGoalId.isBlank()) ? subGoalId : goalId;
        int lim = Math.max(1, Math.min(limit, MAX_LIMIT));

        List<DiagnosticMatch> matches = new ArrayList<>();


        // T1-GW: the former A0 (debug timestamps shown to the model as a finding) and A1 ("Evaluation missing after
        // evolution") are gone. A1 re-derived from the graph what the engine already guarantees from the cycle's own
        // state -- RuleBasedDeliberationProposer keeps a candidate whose fingerprint is not yet evaluated in EVALUATE
        // (or falls back to REPLAN) -- and the graph does not record the outcomes that settle a candidate without an
        // evaluation action: an evolution answering #NoDiff (empty diff, T5-J) and a repeat refused by T2-EY. Measured
        // 2026-11-25 over the whole graph: every alarm A1 still raised after its in-cycle fix (1,774) came from such a
        // settled or soon-judged candidate; none was a candidate left unjudged.

        // A2) Multiple evaluations without a proposed change (thrash / loop symptom)
        // T1-HI: an evolution that answered #NoDiff (status NO_DIFF) ran but proposed nothing, so it does not count as a
        // change here -- and the finding says so, with how many such answers there were, rather than claiming no
        // evolution ran. Before, a #NoDiff counted as a change, and A2 could not fire where the loop only answered
        // #NoDiff: over the whole graph (2026-11-26) A2 had never fired; without them it fires at 31 evaluations on 11
        // subgoals.
        {
            var row = neo4j.query("""
                MATCH (ev:Action {type:'evaluation'})
                WHERE ev.attemptId = $attemptId
                   OR ($scopeGoalId IS NOT NULL AND $scopeGoalId <> '' AND ev.targetsGoalId = $scopeGoalId)
                WITH count(ev) AS evalCount, max(ev.timestamp) AS lastEvalTs
                OPTIONAL MATCH (evo:Action {type:'evolution'})
                WHERE evo.attemptId = $attemptId
                   OR ($scopeGoalId IS NOT NULL AND $scopeGoalId <> '' AND evo.targetsGoalId = $scopeGoalId)
                WITH evalCount, lastEvalTs,
                     sum(CASE WHEN evo IS NOT NULL AND coalesce(evo.status, '') <> 'NO_DIFF' THEN 1 ELSE 0 END) AS changeCount,
                     sum(CASE WHEN evo.status = 'NO_DIFF' THEN 1 ELSE 0 END) AS noChangeCount
                WHERE evalCount >= 3 AND changeCount = 0
                RETURN
                  'evalCount=' + toString(evalCount)
                    + ', evolutionAnswersWithNoChange=' + toString(noChangeCount)
                    + ', lastEval=' + toString(lastEvalTs) AS observation,
                  CASE WHEN evalCount >= 6 THEN 1.0 ELSE 0.7 END AS rawScore
                LIMIT 1
                """)
                    .bindAll(Map.of("attemptId", attemptId, "scopeGoalId", scopeGoalId))
                    .fetch()
                    .one()
                    .orElse(null);

            if (row != null) {
                String observation = Objects.toString(row.get("observation"), "(missing observation)");
                double raw = toDouble(row.get("rawScore"), 0.7);

                matches.add(new DiagnosticMatch(
                        "diag_eval_thrashing_no_change",
                        "Repeated evaluation without a proposed change",
                        "MEDIUM",
                        clamp01(raw),
                        observation,
                        Map.of("attemptId", attemptId)
                ));
            }
        }

        // A3) Planner cascade in same scope (symptom: too many planner actions for scopeGoalId)
        // Uses targetsGoalId because your Action registrar sets it; falls back to attempt-only if scope is null.
        {
            var row = neo4j.query("""
                MATCH (p:Action {type:'planner'})
                WHERE p.attemptId = $attemptId
                   OR ($scopeGoalId IS NOT NULL AND $scopeGoalId <> '' AND p.targetsGoalId = $scopeGoalId)
                WITH count(p) AS n, max(p.timestamp) AS lastTs
                WHERE n >= 4
                RETURN
                  'plannerActions=' + toString(n) + ', last=' + toString(lastTs) AS observation,
                  CASE WHEN n >= 8 THEN 1.0 ELSE 0.6 END AS rawScore
                LIMIT 1
                """)
                    .bindAll(Map.of(
                            "attemptId", attemptId,
                            "scopeGoalId", scopeGoalId
                    ))
                    .fetch()
                    .one()
                    .orElse(null);

            if (row != null) {
                String observation = Objects.toString(row.get("observation"), "(missing observation)");
                double raw = toDouble(row.get("rawScore"), 0.6);

                matches.add(new DiagnosticMatch(
                        "diag_planner_cascade",
                        "Planner cascade in scope",
                        "MEDIUM",
                        clamp01(raw),
                        observation,
                        Map.of(
                                "attemptId", attemptId,
                                "scopeGoalId", scopeGoalId == null ? "" : scopeGoalId
                        )
                ));
            }
        }

        // A4) Rejection loop: many evals, most are REJECTED — common stagnation pattern
        {
            var row = neo4j.query("""
                MATCH (ev:Action {type:'evaluation'})
                WHERE ev.attemptId = $attemptId
                   OR ($scopeGoalId IS NOT NULL AND $scopeGoalId <> '' AND ev.targetsGoalId = $scopeGoalId)
                WITH count(ev) AS total,
                     sum(CASE WHEN ev.status = 'REJECTED' THEN 1 ELSE 0 END) AS rejected,
                     max(ev.timestamp) AS lastEvalTs
                WHERE total >= 3 AND rejected * 1.0 / total >= 0.60
                RETURN
                  'total=' + toString(total) + ', rejected=' + toString(rejected)
                    + ', rate=' + toString(round(rejected * 100.0 / total)) + '%'
                    + ', lastEval=' + toString(lastEvalTs) AS observation,
                  CASE WHEN rejected * 1.0 / total >= 0.85 THEN 1.0
                       WHEN rejected * 1.0 / total >= 0.70 THEN 0.85
                       ELSE 0.70 END AS rawScore
                LIMIT 1
                """)
                    .bindAll(Map.of("attemptId", attemptId, "scopeGoalId", scopeGoalId))
                    .fetch()
                    .one()
                    .orElse(null);

            if (row != null) {
                String observation = Objects.toString(row.get("observation"), "(missing observation)");
                double raw = toDouble(row.get("rawScore"), 0.70);

                matches.add(new DiagnosticMatch(
                        "diag_rejection_loop",
                        "Persistent rejection loop",
                        "HIGH",
                        clamp01(raw),
                        observation,
                        Map.of("attemptId", attemptId, "scopeGoalId", scopeGoalId == null ? "" : scopeGoalId)
                ));
            }
        }

        matches.sort(Comparator.comparingDouble(DiagnosticMatch::score).reversed());
        if (matches.size() > lim) matches = matches.subList(0, lim);

        return new DiagnosticScanResult(matches);
    }

    private static double toDouble(Object v, double fallback) {
        if (v == null) return fallback;
        if (v instanceof Number n) return n.doubleValue();
        try { return Double.parseDouble(v.toString()); } catch (Exception ignored) { return fallback; }
    }

    private static double clamp01(double d) {
        if (d < 0.0) return 0.0;
        if (d > 1.0) return 1.0;
        return d;
    }
}