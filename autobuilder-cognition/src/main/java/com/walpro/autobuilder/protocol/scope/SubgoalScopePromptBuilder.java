package com.walpro.autobuilder.protocol.scope;

import com.walpro.autobuilder.capability.api.ScopeReviewCapability;

import java.util.List;

public final class SubgoalScopePromptBuilder {

    private SubgoalScopePromptBuilder() {}

    /**
     * Scope is judged on names and paths: whole files added nothing but volume, about 9,000 tokens a call, and overflowed
     * the model's window on large changes.
     */
    public static String buildUserPrompt(ScopeReviewCapability.Request request) {
        String currentSubGoalId = safe(request.goal().id());
        String currentSubGoalDesc = safe(request.goal().text());
        String remainingBlock = formatGoals(request.open());
        String completedBlock = formatGoals(request.closed());
        String diffSummary = formatChange(request.change());
        String diffBlock = request.change().declarations();

        return """
--- CURRENT SUBGOAL ---
Id: %s
Text: %s

--- REMAINING SUBGOALS ---
%s

--- COMPLETED SUBGOALS ---
%s

--- DIFF SUMMARY ---
%s

--- STRUCTURAL DIFF (changed declarations) ---
%s

--- TASK ---
Classify whether the DIFF is in-scope for the CURRENT SUBGOAL.
If OUT_OF_SCOPE and a remaining subgoal matches better, set BestMatchingSubGoalId to that id; otherwise (none).
""".formatted(currentSubGoalId, currentSubGoalDesc, remainingBlock, completedBlock, diffSummary, diffBlock);
    }

    private static String formatChange(ScopeReviewCapability.Change change) {
        return """
NO_OP: %s
ChangedFilesCount: %d
DeletedPathsCount: %d
ChangedFiles: %s
DeletedPaths: %s
StructuralSummary: %s
""".formatted(change.files().isEmpty() && change.deleted().isEmpty(), change.files().size(), change.deleted().size(),
                change.files().isEmpty() ? "(none)" : String.join(", ", change.files().keySet()),
                change.deleted().isEmpty() ? "(none)" : String.join(", ", change.deleted()), safe(change.summary())).trim();
    }

    private static String formatGoals(List<ScopeReviewCapability.Goal> goals) {
        StringBuilder sb = new StringBuilder();
        for (var goal : goals) {
            if (safe(goal.id()).isBlank() && safe(goal.text()).isBlank()) continue;
            sb.append("- ").append(safe(goal.id())).append(": ").append(safe(goal.text())).append("\n");
        }
        String s = sb.toString().trim();
        return s.isBlank() ? "(none)" : s;
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
