package com.walpro.autobuilder.agent.analysis;

import com.walpro.autobuilder.agent.analysis.model.AnalysisOutcome;
import com.walpro.autobuilder.core.engine.ExecutionAgent;
import com.walpro.autobuilder.core.grounding.SymbolGroundingService;
import com.walpro.autobuilder.core.lifecycle.BasicSignals;
import com.walpro.autobuilder.core.lifecycle.ChannelRequest;
import com.walpro.autobuilder.core.lifecycle.CycleContextData;
import com.walpro.autobuilder.core.lifecycle.SignalType;
import com.walpro.autobuilder.goal.GoalEntity;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.goal.SubgoalAdoption;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Diagnoses the current subgoal and proposes executable follow-up subgoals. Takes part in the cycle unless
 * {@code autobuilder.analysis.enabled=false}; the engine runs every {@link ExecutionAgent} bean there is.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "autobuilder.analysis.enabled", havingValue = "true", matchIfMissing = true)
@RequiredArgsConstructor
public class AnalysisAgent implements ExecutionAgent {

    private final AnalysisLLMAdapter adapter;
    private final GoalPlannerService goalPlannerService;
    private final SubgoalAdoption subgoalAdoption;
    private final SymbolGroundingService groundingService;

    @Override
    public CycleContextData execute(CycleContextData context) {
        log.info("Executing agent (role={})", role());

        AnalysisOutcome prev = context.analysisOutcome();
        String prevGoal = context.analysisScopeGoalId();
        String prevSub  = context.analysisScopeSubGoalId();

        AnalysisOutcome rawOutcome = adapter.analyze(context);
        // T2-DC: rewrite hallucinated paths/symbols before they propagate into goal injection.
        Grounded grounded = applyGrounding(rawOutcome);
        AnalysisOutcome outcome = grounded.outcome();
        persistAnalysisClassifiedKind(context, outcome);
        proposeExecutableSubGoals(context, outcome, grounded.undefinedPerDescription());

        CycleContextData result = context
                .withLastAnalysisOutcome(prev)
                .withLastAnalysisScopeGoalId(prevGoal)
                .withLastAnalysisScopeSubGoalId(prevSub)
                .withAnalysisOutcome(outcome)
                .withAnalysisScopeGoalId(context.currentGoalId())
                .withAnalysisScopeSubGoalId(context.currentSubGoalId());

        if (outcome != null && outcome.possiblyComplete()) {
            log.warn("AnalysisAgent: subgoal {} may already be complete — emitting POTENTIALLY_COMPLETE signal.", context.currentSubGoalId());
            result = result.issueRequest(ChannelRequest.of(BasicSignals.POTENTIALLY_COMPLETE, 1.0, "analysis-possibly-complete", ChannelRequest.horizonFromDecay(1.0, 0.0)));
        }

        // T2-DC: emit one MISSING_SYMBOL signal per unique undefined identifier so the planner
        // and downstream agents can react. Source string carries the symbol name.
        for (String sym : grounded.undefinedSymbols()) {
            result = result.issueRequest(ChannelRequest.of(BasicSignals.MISSING_SYMBOL, 1.0, "analysis-grounding:" + sym, ChannelRequest.horizonFromDecay(1.0, 0.25)));
        }

        return result;
    }

    /**
     * T2-DC: result of grounding LLM citations against the on-disk output tree.
     *
     * @param undefinedSymbols       all undefined identifiers across the outcome (signal source)
     * @param undefinedPerDescription per proposed-subgoal-description undefined set, keyed by the
     *                                grounded description (what the proposal carries to adoption)
     */
    private record Grounded(
            AnalysisOutcome outcome,
            Set<String> undefinedSymbols,
            Map<String, Set<String>> undefinedPerDescription) {}

    private Grounded applyGrounding(AnalysisOutcome in) {
        if (in == null) return new Grounded(null, Set.of(), Map.of());
        Set<String> undefinedAll = new LinkedHashSet<>();
        Map<String, Set<String>> undefinedPerDesc = new LinkedHashMap<>();

        List<AnalysisOutcome.Finding> groundedFindings = new ArrayList<>(in.findings().size());
        for (AnalysisOutcome.Finding f : in.findings()) {
            String observation = groundingService.groundSymbolReferences(f.observation(), undefinedAll);
            String path = (f.path() == null || "(n/a)".equals(f.path()))
                    ? f.path()
                    : groundingService.groundPath(f.path());
            groundedFindings.add(new AnalysisOutcome.Finding(f.severity(), f.type(), observation, path));
        }

        var grounded = SymbolGroundingService.groundProposedGoals(
                groundingService, in.proposedExecutableSubGoals(), in.goalCriteria());
        List<String> proposed = grounded.goals();
        Map<String, List<String>> rewrittenCriteria = grounded.criteria();
        undefinedAll.addAll(grounded.undefined());
        undefinedPerDesc.putAll(grounded.undefinedPerDescription());

        // No grounding needed — pass the original outcome through unchanged. Preserves object
        // identity for healthy LLM output (no hallucinated symbols, no rewriting).
        if (undefinedAll.isEmpty()) {
            return new Grounded(in, Set.of(), Map.of());
        }

        AnalysisOutcome rewritten = new AnalysisOutcome(
                groundedFindings,
                in.hypotheses(),
                proposed,
                rewrittenCriteria.isEmpty() ? null : rewrittenCriteria,
                in.message(),
                in.goalKind(),
                in.possiblyComplete(),
                in.injectionThrottle());
        return new Grounded(rewritten, undefinedAll, undefinedPerDesc);
    }

    @Override
    public String name() {
        return "analysis";
    }

    @Override
    public String role() {
        return "analysis";
    }

    @Override
    public Set<SignalType> getSupportedSignals() {
        return BasicSignals.ANALYSIS_SIGNALS;
    }

    @Override
    public double priority(CycleContextData context) {
        return 1.5; // between planner and evaluation by default
    }

    /** The analysis proposes; {@link SubgoalAdoption} decides what is adopted and writes it. */
    private void proposeExecutableSubGoals(CycleContextData ctx, AnalysisOutcome outcome,
                                           Map<String, Set<String>> undefinedPerDescription) {
        if (outcome == null || outcome.proposedExecutableSubGoals() == null || outcome.proposedExecutableSubGoals().isEmpty()) {
            return;
        }
        // T2-BW: LLM-directed de-escalation — the analysis withholds its proposals this cycle
        if (outcome.injectionThrottle()) {
            log.info("AnalysisAgent: #InjectionThrottle active — skipping all injection this cycle");
            return;
        }
        subgoalAdoption.adoptFromAnalysis(new SubgoalAdoption.AnalysisProposal(ctx.currentSubGoalId(),
                outcome.proposedExecutableSubGoals(), outcome.goalCriteria(), undefinedPerDescription, ctx.cycleName()));
    }

    private void persistAnalysisClassifiedKind(CycleContextData ctx, AnalysisOutcome outcome) {
        if (outcome == null || outcome.goalKind() == null || outcome.goalKind().isBlank()) return;

        String subGoalId = ctx.currentSubGoalId();
        if (subGoalId == null || subGoalId.isBlank()) return;

        GoalEntity sg = goalPlannerService.getGoalById(subGoalId);
        if (sg == null) return;

        String kind = outcome.goalKind().trim().toUpperCase();
        if (!kind.equals("COGNITIVE") && !kind.equals("EXECUTABLE") && !kind.equals("HYBRID")) {
            log.warn("AnalysisAgent returned unrecognised GoalKind '{}' for subgoal {}, ignoring", outcome.goalKind(), subGoalId);
            return;
        }

        sg.getMetadata().put("analysisClassifiedKind", kind);
        goalPlannerService.saveGoalMetadata(sg);
        log.info("AnalysisAgent classified subgoal {} as {}", subGoalId, kind);
    }

}