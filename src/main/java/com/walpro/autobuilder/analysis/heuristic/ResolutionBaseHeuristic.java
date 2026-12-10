package com.walpro.autobuilder.analysis.heuristic;

import com.walpro.autobuilder.run.evaluation.EvaluationOutcome;
import com.walpro.autobuilder.run.evolution.FileMutation;
import com.walpro.autobuilder.run.CycleContextData;
import com.walpro.autobuilder.core.merge.BaseDeclarations;
import com.walpro.autobuilder.platform.FileService;
import com.walpro.autobuilder.goal.GoalPlannerService;
import com.walpro.autobuilder.run.goal.InputEvent;
import com.walpro.autobuilder.model.GoalProgressState;
import com.walpro.autobuilder.model.MutationAcceptanceState;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

import com.walpro.autobuilder.run.analysis.HeuristicOpinion;
/**
 * T1-GX: refuses a merge of a file both projects have that drops what the side its decision named as the base declared.
 *
 * <p>An own resolution of such a conflict records which side's file the merge starts from ({@link InputEvent#base()},
 * chosen with the decision, never read out of its wording), and its work item carries the conflict's id
 * ({@link GoalPlannerService#CONFLICT_ID}). While that work item is the one being worked, a change to that file keeps
 * the base file's declarations ({@link BaseDeclarations}) or is refused, naming what it lost -- so the next attempt
 * knows what to keep. Only that file, only under that work item: every other change to a build file is the loop's own
 * business (attempt 2026-11-25_00-02-30 put such a guard on every adoption of a build file, which would have undone any
 * deliberate change to a project's own coordinates or start class). No model in the check.
 */
@Slf4j
@Component
public class ResolutionBaseHeuristic implements EvaluationHeuristic {

    static final String NAME = "ResolutionBaseHeuristic";
    private static final int MAX_LISTED = 6;

    private final ObjectProvider<GoalPlannerService> goals;
    private final ObjectProvider<FileService> files;

    public ResolutionBaseHeuristic(ObjectProvider<GoalPlannerService> goals, ObjectProvider<FileService> files) {
        this.goals = goals;
        this.files = files;
    }

    @Override
    public HeuristicOpinion evaluate(CycleContextData input, EvaluationOutcome outcome) {
        if (input == null || outcome == null || input.evolutionOutcome() == null) return HeuristicOpinion.none(NAME);
        GoalPlannerService planner = goals.getIfAvailable();
        if (planner == null || input.currentSubGoalId() == null) return HeuristicOpinion.none(NAME);
        String conflictId = planner.getGoalMetadataString(input.currentSubGoalId(), GoalPlannerService.CONFLICT_ID);
        if (conflictId == null || conflictId.isBlank() || planner.purpose() == null) return HeuristicOpinion.none(NAME);
        InputEvent decided = planner.purpose().event(conflictId);
        if (decided == null) return HeuristicOpinion.none(NAME);
        boolean receiving = decided.mergesOnto(InputEvent.FOR_RECEIVING);
        if (!receiving && !decided.mergesOnto(InputEvent.FOR_INPUT)) return HeuristicOpinion.none(NAME);

        String path = decided.subject();
        String candidate = written(input.evolutionOutcome().addedOrChangedFiles(), path);
        if (candidate == null) return HeuristicOpinion.none(NAME);
        String base = receiving ? current(input.previousOutput(), path) : held(decided.heldPath());
        if (base == null) return HeuristicOpinion.none(NAME);

        List<String> lost = BaseDeclarations.lost(path, base, candidate);
        if (lost.isEmpty()) return HeuristicOpinion.none(NAME);
        String listed = String.join("; ", lost.subList(0, Math.min(MAX_LISTED, lost.size())))
                + (lost.size() > MAX_LISTED ? " and " + (lost.size() - MAX_LISTED) + " more" : "");
        String rationale = "The merge of " + path + " was decided to start from "
                + (receiving ? "this project's own file" : "the file that came in") + ", keeping what it declares, and this"
                + " change drops or changes " + lost.size() + " of its declarations: " + listed
                + ". Keep them as they are and add what the other side brings.";
        log.info("{}: {}", NAME, rationale);
        return HeuristicOpinion.ofDefectWithScore(NAME, 0.9, MutationAcceptanceState.REJECTED,
                GoalProgressState.STAGNATING, rationale, Math.max(0.0, outcome.score() - 0.10));
    }

    /** A structural measurement of the candidate against a recorded decision: never silenced as a grind. */
    @Override
    public boolean measured() {
        return true;
    }

    private static String written(List<FileMutation> changed, String path) {
        if (changed == null) return null;
        for (FileMutation m : changed) {
            if (m != null && m.path() != null && same(m.path(), path)) return m.content();
        }
        return null;
    }

    private static String current(Map<String, String> output, String path) {
        if (output == null) return null;
        for (Map.Entry<String, String> e : output.entrySet()) {
            if (same(e.getKey(), path)) return e.getValue();
        }
        return null;
    }

    private String held(String heldPath) {
        FileService fs = files.getIfAvailable();
        if (fs == null || heldPath == null) return null;
        try {
            return fs.exists(heldPath) ? fs.readFile(heldPath) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean same(String a, String b) {
        return strip(a).equals(strip(b));
    }

    private static String strip(String p) {
        String s = p.replace('\\', '/');
        while (s.startsWith("./")) s = s.substring(2);
        return s.startsWith("output/") ? s.substring("output/".length()) : s;
    }
}
